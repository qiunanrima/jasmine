package eu.kanade.tachiyomi.source.builtin.picacg

import com.picaapi.PicaClient
import com.picaapi.PicaException
import com.picaapi.PicaTokenStore
import com.picacomic.fregata.objects.requests.SignInBody
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** Shares a commit boundary for App credentials, persisted tokens and account changes. */
internal class PicacgSession(
    private val client: () -> PicaClient,
    private val tokenStore: PicaTokenStore,
) {
    private val lock = Any()
    private var generation = 0L
    private var pendingLogin: LoginFlight? = null
    private var pinned: Snapshot? = null
    private var tokenRevision = 0L

    private data class LoginAttempt(
        val generation: Long,
        val client: PicaClient,
        val account: String,
        val password: String,
        val renewal: Boolean = false,
    )

    private class LoginFlight(val attempt: LoginAttempt) {
        val completion = CompletableFuture<Unit>()
    }

    fun login(account: String, password: String, saveCredentials: () -> Unit) {
        val flight = synchronized(lock) {
            invalidatePendingLogin()
            LoginFlight(LoginAttempt(++generation, client(), account, password)).also { pendingLogin = it }
        }
        completeLogin(flight, saveCredentials)
    }

    private fun completeLogin(flight: LoginFlight, saveCredentials: () -> Unit = {}) {
        try {
            val attempt = flight.attempt
            // signIn does not publish a token. Neither network I/O nor waiting holds the lifecycle lock.
            val result = attempt.client.signIn(SignInBody(attempt.account, attempt.password))
            synchronized(lock) {
                check(attempt.generation == generation && pendingLogin === flight) { "PicACG 登录会话已变更，请重试" }
                val token = result.getOrThrow().token
                tokenStore.saveToken(token)
                if (!attempt.renewal) generation++
                tokenRevision++
                pinned = null
                attempt.client.updateAuthorization(token)
                saveCredentials()
                pendingLogin = null
                flight.completion.complete(Unit)
            }
        } catch (error: Throwable) {
            synchronized(lock) {
                if (pendingLogin === flight) pendingLogin = null
                flight.completion.completeExceptionally(error)
            }
        }
        awaitLogin(flight)
    }

    private fun awaitLogin(flight: LoginFlight) {
        try {
            flight.completion.get()
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        }
    }

    // Called only under lock; invalidate waiters immediately, without waiting for the old response.
    private fun invalidatePendingLogin() {
        pendingLogin?.completion?.completeExceptionally(IllegalStateException("PicACG 登录会话已变更，请重试"))
        pendingLogin = null
    }

    fun logout(clearCredentials: () -> Unit) = synchronized(lock) {
        generation++
        invalidatePendingLogin()
        pinned = null
        tokenStore.saveToken(null)
        client().updateAuthorization(null)
        clearCredentials()
    }

    fun ensureLoggedIn(credentials: () -> Pair<String, String>?) {
        val (flight, owner) = synchronized(lock) {
            val current = client()
            // A manual login also occupies this slot, so automatic callers cannot supersede it.
            pendingLogin?.let { return@synchronized it to false }
            if (!current.authorization.isNullOrBlank()) return
            val token = tokenStore.loadToken()
            if (!token.isNullOrBlank()) {
                current.updateAuthorization(token)
                return
            }
            val (account, password) = credentials()
                ?: throw IllegalStateException("PicACG 需要登录才能浏览。请点击屏幕下方或右上角的【登录账号】。")
            LoginFlight(LoginAttempt(++generation, current, account, password)).also { pendingLogin = it } to true
        }
        if (owner) completeLogin(flight) else awaitLogin(flight)
    }

    class Snapshot internal constructor(
        val client: PicaClient,
        internal val generation: Long,
        internal val revision: Long,
    )

    fun snapshot(): Snapshot = synchronized(lock) {
        val current = client()
        val token = current.authorization
        check(!token.isNullOrBlank()) { "PicACG 需要登录" }
        // Pin the token as well as checking the generation: an account switch after
        // the check must still never send a toggle authenticated as the new user.
        val config = current.config.copy(authorization = token)
        pinned?.takeIf { it.generation == generation && it.client.config == config }
            ?: Snapshot(PicaClient(config), generation, tokenRevision).also { pinned = it }
    }

    fun checkCurrent(snapshot: Snapshot) = synchronized(lock) {
        check(snapshot.generation == generation) { "PicACG 账号已变更，请重试" }
    }

    // A refresh changes the token revision, never the account generation. A delayed 401 can
    // reuse a peer's new token but must never run its operation under a different account.
    private fun renew(rejected: Snapshot, credentials: () -> Pair<String, String>?): Snapshot {
        val (flight, owner) = synchronized(lock) {
            checkCurrent(rejected)
            if (tokenRevision != rejected.revision) return snapshot()
            pendingLogin?.let { return@synchronized it to false }
            val current = client()
            check(current.config.baseUrl == rejected.client.config.baseUrl) { "PicACG 站点已变更，请重试" }
            val (account, password) = credentials() ?: run {
                logout {}
                error("PicACG 登录已过期，请重新登录")
            }
            LoginFlight(LoginAttempt(generation, current, account, password, renewal = true))
                .also { pendingLogin = it } to true
        }
        if (owner) completeLogin(flight) else awaitLogin(flight)
        return synchronized(lock) {
            checkCurrent(rejected)
            snapshot()
        }
    }

    fun <T> authenticated(
        credentials: () -> Pair<String, String>?,
        expected: Snapshot? = null,
        request: (PicaClient) -> T,
    ): T {
        if (expected == null) ensureLoggedIn(credentials)
        val initial = synchronized(lock) {
            expected?.let(::checkCurrent)
            snapshot()
        }
        val now = System.currentTimeMillis() / 1000 + initial.client.serverTimeOffsetSeconds
        val renewed = expiresSoon(initial.client.authorization, now) && credentials() != null
        val active = if (renewed) renew(initial, credentials) else initial
        val result = try {
            request(active.client)
        } catch (error: PicaException) {
            if (renewed || !error.isUnauthorized()) throw error
            request(renew(active, credentials).client)
        }
        checkCurrent(initial)
        return result
    }

    private fun PicaException.isUnauthorized(): Boolean {
        if (httpCode == 401) return true
        if (httpCode !in 200..299) return false
        // A gateway may wrap the real 401 in HTTP 200 and set a separate business error code.
        return errorCode == "401" || errorCode == "1005" ||
            runCatching {
                Json.parseToJsonElement(rawBody.orEmpty()).jsonObject["code"]?.jsonPrimitive?.content == "401"
            }
                .getOrDefault(false)
    }

    // The JWT timestamp is only a scheduling hint. Opaque tokens rely on server rejection.
    private fun expiresSoon(token: String?, now: Long): Boolean {
        val parts = token?.split('.', limit = 4) ?: return false
        if (parts.size != 3) return false
        val expiry = runCatching {
            val payload = Base64.getUrlDecoder().decode(parts[1]).decodeToString()
            Json.parseToJsonElement(payload).jsonObject["exp"]?.jsonPrimitive?.longOrNull
        }.getOrNull() ?: return false
        return expiry <= now + 60
    }
}
