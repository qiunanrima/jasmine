package eu.kanade.tachiyomi.source.builtin.picacg

import com.picaapi.PicaClient
import com.picaapi.PicaSession
import com.picaapi.PicaConfig
import com.picaapi.PicaException
import com.picaapi.PicaTokenStore
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Exercises the actual App session coordinator with synthetic loopback responses. */
class PicacgSessionTest {
    private class Store : PicaTokenStore {
        @Volatile var value: String? = null
        var beforeSave: (String?) -> Unit = {}
        override fun loadToken() = value
        override fun saveToken(token: String?) {
            beforeSave(token)
            value = token
        }
    }

    private class Server : AutoCloseable {
        private val workers = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val handler = AtomicReference<(HttpExchange) -> String>({ """{"data":{"token":"new-token"}}""" })
        var status: (HttpExchange) -> Int = { 200 }
        val url get() = "http://127.0.0.1:${server.address.port}/"
        init {
            server.executor = workers
            server.createContext("/") { exchange ->
                try {
                    val bytes = handler.get()(exchange).toByteArray()
                    exchange.sendResponseHeaders(status(exchange), bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                } finally {
                    exchange.close()
                }
            }
            server.start()
        }
        override fun close() {
            server.stop(0)
            workers.shutdownNow()
        }
    }

    private fun CountDownLatch.awaitChecked() = check(await(5, TimeUnit.SECONDS)) { "Timed out" }
    private fun <T> CompletableFuture<T>.result(): T = get(5, TimeUnit.SECONDS)

    @Test fun `concurrent automatic logins share one sign in and both succeed`() {
        Server().use { server ->
            val entered = CountDownLatch(1)
            val joined = CountDownLatch(1)
            val release = CountDownLatch(1)
            val requests = AtomicInteger()
            val clientReads = AtomicInteger()
            val credentialsReads = AtomicInteger()
            val saves = AtomicInteger()
            server.handler.set {
                requests.incrementAndGet()
                entered.countDown()
                release.awaitChecked()
                """{"data":{"token":"shared-token"}}"""
            }
            val client = PicaClient(PicaConfig(baseUrl = server.url))
            val store = Store().apply { beforeSave = { saves.incrementAndGet() } }
            val session = PicaSession({
                if (clientReads.incrementAndGet() == 2) joined.countDown()
                client
            }, store)
            fun ensure() = CompletableFuture.supplyAsync {
                runCatching {
                    session.ensureLoggedIn {
                        credentialsReads.incrementAndGet()
                        "saved" to "synthetic"
                    }
                }
            }
            val first = ensure()
            val second = try {
                entered.awaitChecked()
                ensure().also { joined.awaitChecked() }
            } finally {
                release.countDown()
            }
            first.result().getOrThrow()
            second.result().getOrThrow()
            check(requests.get() == 1 && credentialsReads.get() == 1 && saves.get() == 1)
            check(client.authorization == "shared-token" && store.value == "shared-token")
        }
    }

    @Test fun `failed shared automatic login releases the flight for a later retry`() {
        Server().use { server ->
            val entered = CountDownLatch(1)
            val joined = CountDownLatch(1)
            val release = CountDownLatch(1)
            val requests = AtomicInteger()
            val clientReads = AtomicInteger()
            server.handler.set {
                requests.incrementAndGet()
                entered.countDown()
                release.awaitChecked()
                """{"data":{}}"""
            }
            val client = PicaClient(PicaConfig(baseUrl = server.url))
            val store = Store()
            val session = PicaSession({
                if (clientReads.incrementAndGet() == 2) joined.countDown()
                client
            }, store)
            fun ensure() = CompletableFuture.supplyAsync {
                runCatching { session.ensureLoggedIn { "saved" to "synthetic" } }
            }
            val first = ensure()
            val second = try {
                entered.awaitChecked()
                ensure().also { joined.awaitChecked() }
            } finally {
                release.countDown()
            }
            val failure = first.result().exceptionOrNull()
            check(failure != null && second.result().exceptionOrNull() === failure)
            check(requests.get() == 1 && client.authorization == null && store.value == null)
            server.handler.set {
                requests.incrementAndGet()
                """{"data":{"token":"retry-token"}}"""
            }
            session.ensureLoggedIn { "saved" to "synthetic" }
            check(requests.get() == 2 && client.authorization == "retry-token" && store.value == "retry-token")
        }
    }

    @Test fun `logout and manual login invalidate every waiter of an old automatic login`() {
        for (replaceWithManual in listOf(false, true)) {
            Server().use { server ->
                val entered = CountDownLatch(1)
                val joined = CountDownLatch(1)
                val release = CountDownLatch(1)
                val requests = AtomicInteger()
                val clientReads = AtomicInteger()
                server.handler.set {
                    requests.incrementAndGet()
                    if (it.requestBody.reader().readText().contains("automatic-password")) {
                        entered.countDown()
                        release.awaitChecked()
                        """{"data":{"token":"stale-token"}}"""
                    } else {
                        """{"data":{"token":"manual-token"}}"""
                    }
                }
                val client = PicaClient(PicaConfig(baseUrl = server.url))
                val savedTokens = mutableListOf<String?>()
                val store = Store().apply { beforeSave = { savedTokens.add(it) } }
                val session = PicaSession({
                    if (clientReads.incrementAndGet() == 2) joined.countDown()
                    client
                }, store)
                var password: String? = "automatic-password"
                fun ensure() = CompletableFuture.supplyAsync {
                    runCatching { session.ensureLoggedIn { "saved" to password!! } }
                }
                val first = ensure()
                val second = try {
                    entered.awaitChecked()
                    ensure().also {
                        joined.awaitChecked()
                        CompletableFuture.runAsync {
                            if (replaceWithManual) {
                                session.login("manual", "manual-password") { password = "manual-password" }
                            } else {
                                session.logout { password = null }
                            }
                        }.result()
                        // A joined caller is released even while the old HTTP response remains blocked.
                        check(it.result().exceptionOrNull() is IllegalStateException)
                        check(client.authorization == if (replaceWithManual) "manual-token" else null)
                    }
                } finally {
                    release.countDown()
                }
                check(first.result().exceptionOrNull() is IllegalStateException)
                check(second.result().exceptionOrNull() is IllegalStateException)
                check(requests.get() == if (replaceWithManual) 2 else 1)
                check(savedTokens == if (replaceWithManual) listOf("manual-token") else listOf(null))
                check(store.value == client.authorization)
                check(password == if (replaceWithManual) "manual-password" else null)
            }
        }
    }

    @Test fun `automatic caller joins a pending manual login without superseding it`() {
        Server().use { server ->
            val entered = CountDownLatch(1)
            val joined = CountDownLatch(1)
            val release = CountDownLatch(1)
            val requests = AtomicInteger()
            val clientReads = AtomicInteger()
            server.handler.set {
                requests.incrementAndGet()
                check(it.requestBody.reader().readText().contains("manual-password"))
                entered.countDown()
                release.awaitChecked()
                """{"data":{"token":"manual-token"}}"""
            }
            val client = PicaClient(PicaConfig(baseUrl = server.url))
            val store = Store()
            val session = PicaSession({
                if (clientReads.incrementAndGet() == 2) joined.countDown()
                client
            }, store)
            var saved = false
            val manual = CompletableFuture.runAsync { session.login("manual", "manual-password") { saved = true } }
            val automatic = try {
                entered.awaitChecked()
                CompletableFuture.runAsync {
                    session.ensureLoggedIn { error("Saved credentials must not replace a pending manual login") }
                }.also { joined.awaitChecked() }
            } finally {
                release.countDown()
            }
            manual.result()
            automatic.result()
            check(requests.get() == 1 && saved)
            check(client.authorization == "manual-token" && store.value == "manual-token")
        }
    }

    @Test fun `late manual and automatic logins cannot restore token or password after logout`() {
        for (automatic in listOf(false, true)) {
            Server().use { server ->
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                server.handler.set {
                    entered.countDown()
                    release.awaitChecked()
                    """{"data":{"token":"stale-token"}}"""
                }
                val client = PicaClient(PicaConfig(baseUrl = server.url))
                val store = Store()
                val session = PicaSession({ client }, store)
                var password: String? = "old-password"
                val login = CompletableFuture.supplyAsync {
                    runCatching {
                        if (automatic) {
                            session.ensureLoggedIn { "old" to password!! }
                        } else {
                            session.login("old", "old-password") { password = "resurrected" }
                        }
                    }
                }
                try {
                    entered.awaitChecked()
                    session.logout { password = null }
                } finally {
                    release.countDown()
                }
                check(login.result().exceptionOrNull() is IllegalStateException)
                check(client.authorization == null && store.value == null && password == null)
                assertThrows(IllegalStateException::class.java) { session.ensureLoggedIn { null } }
                check(client.authorization == null && store.value == null)
            }
        }
    }

    @Test fun `newer login wins both token and App credentials`() {
        Server().use { server ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            server.handler.set {
                if (it.requestBody.reader().readText().contains("old-password")) {
                    entered.countDown()
                    release.awaitChecked()
                    """{"data":{"token":"old-token"}}"""
                } else {
                    """{"data":{"token":"new-token"}}"""
                }
            }
            val client = PicaClient(PicaConfig(baseUrl = server.url))
            val store = Store()
            val session = PicaSession({ client }, store)
            var savedAccount: String? = null
            val old = CompletableFuture.supplyAsync {
                runCatching {
                    session.login("old", "old-password") {
                        savedAccount =
                            "old"
                    }
                }
            }
            try {
                entered.awaitChecked()
                session.login("new", "new-password") { savedAccount = "new" }
            } finally {
                release.countDown()
            }
            check(old.result().isFailure)
            check(client.authorization == "new-token" && store.value == "new-token" && savedAccount == "new")
        }
    }

    @Test fun `logout clears an already committing login after token persistence finishes`() {
        Server().use { server ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val logoutStarted = CountDownLatch(1)
            val client = PicaClient(PicaConfig(baseUrl = server.url))
            val store = Store().apply {
                beforeSave = {
                    if (it != null) {
                        entered.countDown()
                        release.awaitChecked()
                    }
                }
            }
            val session = PicaSession({ client }, store)
            var password: String? = null
            val login = CompletableFuture.runAsync { session.login("new", "password") { password = "password" } }
            entered.awaitChecked()
            val logout = CompletableFuture.runAsync {
                logoutStarted.countDown()
                session.logout { password = null }
            }
            try {
                logoutStarted.awaitChecked()
            } finally {
                release.countDown()
            }
            login.result()
            logout.result()
            check(client.authorization == null && store.value == null && password == null)
        }
    }

    @Test fun `favorite session aborts after account switch and pins old token across check send race`() {
        Server().use { server ->
            val client = PicaClient(PicaConfig(baseUrl = server.url, authorization = "account-A"))
            val store = Store().apply { value = "account-A" }
            val session = PicaSession({ client }, store)
            val snapshot = session.snapshot()
            val authorizations = mutableListOf<String>()
            server.handler.set {
                authorizations.add(it.requestHeaders.getFirst("authorization"))
                if (it.requestURI.path.endsWith("favourite")) {
                    """{"data":{"action":"favourite"}}"""
                } else {
                    """{"data":{"comic":{"isFavourite":false}}}"""
                }
            }
            check(!snapshot.client.getComicDetail("comic").getOrThrow().comic.isFavourite)
            session.checkCurrent(snapshot)
            session.logout {}
            server.handler.set { """{"data":{"token":"account-B"}}""" }
            session.login("B", "synthetic") {}
            assertThrows(IllegalStateException::class.java) { session.checkCurrent(snapshot) }
            server.handler.set {
                authorizations.add(it.requestHeaders.getFirst("authorization"))
                """{"data":{"action":"favourite"}}"""
            }
            // Model a switch immediately after the final generation check.
            snapshot.client.favouriteComic("comic").getOrThrow()
            check(authorizations == listOf("account-A", "account-A"))
            check(client.authorization == "account-B" && store.value == "account-B")
        }
    }

    @Test fun `persisted token restoration shares the logout commit boundary`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val client = PicaClient()
        val store = object : PicaTokenStore {
            var token: String? = "stored"
            override fun loadToken(): String? {
                val captured = token
                entered.countDown()
                release.awaitChecked()
                return captured
            }
            override fun saveToken(token: String?) {
                this.token = token
            }
        }
        val session = PicaSession({ client }, store)
        val restore = CompletableFuture.runAsync { session.ensureLoggedIn { null } }
        entered.awaitChecked()
        val logout = CompletableFuture.runAsync { session.logout {} }
        release.countDown()
        restore.result()
        logout.result()
        check(client.authorization == null && store.token == null)
    }

    @Test fun `login completion invalidates favorites started while authentication was in flight`() {
        Server().use { server ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            server.handler.set {
                entered.countDown()
                release.awaitChecked()
                """{"data":{"token":"account-B"}}"""
            }
            val client = PicaClient(PicaConfig(baseUrl = server.url, authorization = "account-A"))
            val session = PicaSession({ client }, Store())
            val login = CompletableFuture.runAsync { session.login("B", "synthetic") {} }
            val snapshot = try {
                entered.awaitChecked()
                session.snapshot()
            } finally {
                release.countDown()
            }
            login.result()
            assertThrows(IllegalStateException::class.java) { session.checkCurrent(snapshot) }
            check(snapshot.client.authorization == "account-A" && client.authorization == "account-B")
        }
    }

    @Test fun `HTTP and business 401 refresh once persist and retry with new authorization`() {
        for (status in listOf(401, 200)) {
            Server().use { server ->
                val seen = mutableListOf<String>()
                server.status = { if (it.requestHeaders.getFirst("authorization") == "old") status else 200 }
                server.handler.set {
                    val token = it.requestHeaders.getFirst("authorization")
                    seen += token ?: "login"
                    when (token) {
                        "old" -> """{"code":401,"error":"expired"}"""
                        "fresh" -> """{"data":{"categories":[]}}"""
                        else -> {
                            check(it.requestURI.path == "/auth/sign-in")
                            """{"data":{"token":"fresh"}}"""
                        }
                    }
                }
                val client = PicaClient(PicaConfig(baseUrl = server.url))
                val store = Store().apply { value = "old" }
                val session = PicaSession({ client }, store)
                session.authenticated({ "user" to "password" }) { it.getCategories().getOrThrow() }
                check(seen == listOf("old", "login", "fresh"))
                check(store.value == "fresh" && client.authorization == "fresh")
            }
        }
    }

    @Test fun `concurrent expired requests share renewal and a late rejection reuses the result`() {
        Server().use { server ->
            val client = PicaClient(PicaConfig(baseUrl = server.url, authorization = "old"))
            val session = PicaSession({ client }, Store())
            val pending = CountDownLatch(2)
            val releaseLate = CountDownLatch(1)
            val logins = AtomicInteger()
            server.handler.set {
                logins.incrementAndGet()
                """{"data":{"token":"fresh"}}"""
            }
            fun fetch(late: Boolean) = CompletableFuture.supplyAsync {
                session.authenticated({ "user" to "pass" }) {
                    if (it.authorization == "old") {
                        pending.countDown()
                        pending.awaitChecked()
                        if (late) releaseLate.awaitChecked()
                        throw PicaException(401, null, null, null, null)
                    }
                    it.authorization
                }
            }
            val late = fetch(true)
            try {
                check(fetch(false).result() == "fresh")
            } finally {
                releaseLate.countDown()
            }
            check(late.result() == "fresh" && logins.get() == 1)
        }
    }

    @Test fun `JWT expiry renews before first request and repeated denial cannot loop`() {
        Server().use { server ->
            val client = PicaClient(PicaConfig(baseUrl = server.url, authorization = "a.eyJleHAiOjF9.b"))
            val session = PicaSession({ client }, Store())
            val logins = AtomicInteger()
            server.handler.set {
                logins.incrementAndGet()
                """{"data":{"token":"fresh"}}"""
            }
            var calls = 0
            assertThrows(PicaException::class.java) {
                session.authenticated({ "user" to "pass" }) {
                    calls++
                    check(it.authorization == "fresh")
                    throw PicaException(401, null, null, null, null)
                }
            }
            check(calls == 1 && logins.get() == 1)
        }
    }

    @Test fun `denial after logout or account switch never replays as another account`() {
        Server().use { server ->
            val client = PicaClient(PicaConfig(baseUrl = server.url, authorization = "old"))
            val session = PicaSession({ client }, Store())
            val old = session.snapshot()
            var calls = 0
            assertThrows(IllegalStateException::class.java) {
                session.authenticated({ error("must not read replacement credentials") }, old) {
                    calls++
                    session.logout {}
                    session.login("other", "pass") {}
                    throw PicaException(401, null, null, null, null)
                }
            }
            check(calls == 1 && client.authorization == "new-token")
        }
    }

    @Test fun `unrelated failures do not replay and missing credentials clear rejected token`() {
        val client = PicaClient(PicaConfig(authorization = "old"))
        val store = Store().apply { value = "old" }
        val session = PicaSession({ client }, store)
        var calls = 0
        for (status in listOf(null, 403, 429, 500)) {
            assertThrows(PicaException::class.java) {
                session.authenticated({ error("must not sign in") }) {
                    calls++
                    throw PicaException(status, null, null, null, null)
                }
            }
        }
        check(calls == 4 && store.value == "old")
        assertThrows(IllegalStateException::class.java) {
            session.authenticated({ null }) { throw PicaException(401, null, null, null, null) }
        }
        check(store.value == null && client.authorization == null)
    }
}
