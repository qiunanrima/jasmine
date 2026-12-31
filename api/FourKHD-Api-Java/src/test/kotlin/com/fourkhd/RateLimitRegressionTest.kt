package com.fourkhd

import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Controlled in-memory/loopback responses only. Never generates public rate-limit traffic. */
object RateLimitRegressionTest {
    fun run() {
        checkOriginalImageRouting()
        checkApi429AndCooldown()
        checkFallback429()
        checkRetryAfterParsing()
        checkImagesShareCooldownAndCancellation()
        checkRedirectMetadata()
        println("4KHD controlled 429 checks passed: no fallback/replay, observable origin/header, shared cooldown, cancellable queue")
    }

    private fun checkOriginalImageRouting() {
        val url = "https://i0.wp.com/pic.4khd.com/album/a%20b.webp?w=1300"
        val request = Request.Builder().url(url).build()
        val routed = fourKhdImageRequest(request)
        check(routed.url.toString() == "https://pic.4khd.com/album/a%20b.webp")
        check(routed.header("Referer") == "https://www.4khd.com/")
        check(request.url.toString() == url)
        for (other in listOf(url + "&sig=abc", url.replace("pic.4khd.com", "pic.4khd.com.evil"),
            url.replace("i0.wp.com", "example.test"), url.replace("https:", "http:"))) {
            val untouched = Request.Builder().url(other).build()
            check(fourKhdImageRequest(untouched) === untouched)
        }
        for (header in listOf("Cookie", "Authorization")) {
            val privateRequest = request.newBuilder().header(header, "private").build()
            check(fourKhdImageRequest(privateRequest) === privateRequest)
        }
    }

    private fun checkApi429AndCooldown() {
        var elapsed = 0L
        val limiter = FourKhdRateLimitInterceptor({ elapsed }, { 0L })
        val requests = mutableListOf<Request>()
        var code = 429
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            response(chain.request(), code, "120")
        }.build()
        val client = FourKhdClient(FourKhdConfig(baseUrl = "https://api.example.test"), transport, limiter)
        val first = client.getPosts() as FourKhdResult.Failure
        check(first.httpCode == 429 && first.retryAfter == "120")
        check(first.requestUrl!!.startsWith("https://api.example.test/wp-json/"))
        check(requests.size == 1) { "429 must not trigger an immediate REST fallback" }
        val failure = runCatching { first.getOrThrow() }.exceptionOrNull() as FourKhdRateLimitException
        check(!failure.fromCooldown && failure.retryAfterMillis == 120_000L)
        elapsed = 119_999L
        client.config = client.config.copy(userAgent = "settings rebuild")
        val blocked = client.getPosts() as FourKhdResult.Failure
        check((blocked.cause as FourKhdRateLimitException).fromCooldown && requests.size == 1)
        check((blocked.cause as FourKhdRateLimitException).retryAfterMillis == 1L)
        val otherClient = FourKhdClient(client.config, transport, limiter)
        check((otherClient.getPosts() as FourKhdResult.Failure).httpCode == 429 && requests.size == 1)
        elapsed = 120_000L
        code = 200
        check(client.getPosts().isSuccess && requests.size == 2)
    }

    private fun checkFallback429() {
        val seen = mutableListOf<String>()
        val client = FourKhdClient(baseClient = OkHttpClient.Builder().addInterceptor { chain ->
            seen += chain.request().url.encodedPath
            response(chain.request(), if (seen.size == 1) 404 else 429, "60")
        }.build())
        val result = client.getPosts() as FourKhdResult.Failure
        check(result.httpCode == 429 && result.retryAfter == "60")
        check(result.requestUrl!!.contains("index.php"))
        check(seen.size == 2 && seen.last().endsWith("index.php"))
        check((client.getPosts() as FourKhdResult.Failure).httpCode == 429 && seen.size == 2)
    }

    private fun checkRetryAfterParsing() {
        val now = Instant.parse("2026-12-08T12:00:00Z").toEpochMilli()
        val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(now + 90_000).atZone(ZoneOffset.UTC))
        check(FourKhdRateLimitInterceptor.retryAfterMillis("120", now) == 120_000L)
        check(FourKhdRateLimitInterceptor.retryAfterMillis(date, now) == 90_000L)
        check(FourKhdRateLimitInterceptor.retryAfterMillis("Tuesday, 08-Dec-26 12:01:30 GMT", now) == 90_000L)
        check(FourKhdRateLimitInterceptor.retryAfterMillis("Tue Dec  8 12:01:30 2026", now) == 90_000L)
        check(FourKhdRateLimitInterceptor.retryAfterMillis("9999999999999999999999999999999", now) == Long.MAX_VALUE)
        for (header in listOf(null, "", "bad", "-1", "0", "1.5", "Tue, 08 Dec 2026 11:00:00 GMT")) {
            check(FourKhdRateLimitInterceptor.retryAfterMillis(header, now) == 30_000L)
        }
    }

    private fun checkImagesShareCooldownAndCancellation() {
        val limiter = FourKhdRateLimitInterceptor({ 0L }, { 0L })
        val sent = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            sent.incrementAndGet()
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            response(chain.request(), if (chain.request().url.host == "pic.4khd.com") 429 else 200, "75")
        }.build()
        val client = FourKhdClient(baseClient = transport, rateLimitInterceptor = limiter)
        val image = client.rawHttpClient.newCall(Request.Builder().url("https://i0.wp.com/pic.4khd.com/test.webp?w=1300").build())
        var first: Throwable? = null
        val worker = thread { first = runCatching { image.execute().close() }.exceptionOrNull() }
        check(entered.await(5, TimeUnit.SECONDS))

        val pending = client.rawHttpClient.newCall(Request.Builder().url("https://i0.wp.com/pic.4khd.com/next.webp").build())
        val queued = CountDownLatch(1)
        var cancelled: Throwable? = null
        val waiter = thread {
            queued.countDown()
            cancelled = runCatching { pending.execute().close() }.exceptionOrNull()
        }
        check(queued.await(5, TimeUnit.SECONDS))
        pending.cancel()
        waiter.join(2000)
        try {
            check(!waiter.isAlive && cancelled is InterruptedIOException && sent.get() == 1)
        } finally {
            release.countDown()
        }
        worker.join(5000)
        val original = first as FourKhdRateLimitException
        check(original.requestUrl == "https://pic.4khd.com/test.webp" && original.retryAfter == "75")
        check(!original.fromCooldown && original.message!!.contains("pic.4khd.com"))
        check(client.getPosts().isSuccess && sent.get() == 2)
        client.config = client.config.copy(userAgent = "rebuild")
        repeat(5) {
            val next = client.rawHttpClient.newCall(pending.request())
            val error = runCatching { next.execute().close() }.exceptionOrNull() as FourKhdRateLimitException
            check(error.requestUrl == original.requestUrl && error.fromCooldown)
        }
        check(sent.get() == 2) { "Only the unrelated catalogue request should pass" }
    }

    private fun checkRedirectMetadata() {
        // Loopback only: exercises real OkHttp redirect/follow-up handling, never a public server.
        val sent = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            sent.incrementAndGet()
            if (exchange.requestURI.path.endsWith("/limited")) {
                exchange.responseHeaders.add("Content-Type", "text/plain")
                exchange.responseHeaders.add("Retry-After", "90")
                exchange.responseHeaders.add("cf-mitigated", "challenge")
                exchange.responseHeaders.add("Server", "cloudflare")
                exchange.sendResponseHeaders(429, -1)
            } else {
                exchange.responseHeaders.add("Location", "/limited")
                exchange.sendResponseHeaders(302, -1)
            }
            exchange.close()
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val challenges = AtomicInteger()
            val baseClient = OkHttpClient.Builder().addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                // Mirrors the inherited challenge interceptor's response decision, without WebView.
                if (response.header("cf-mitigated") == "challenge") challenges.incrementAndGet()
                response
            }.build()
            val client = FourKhdClient(FourKhdConfig(baseUrl = baseUrl), baseClient)
            val result = client.getPosts() as FourKhdResult.Failure
            val error = result.cause as FourKhdRateLimitException
            check(result.httpCode == 429 && error.requestUrl == "$baseUrl/limited")
            check(error.contentType == "text/plain" && error.retryAfter == "90")
            check(error.responseChain.map { it.httpCode } == listOf(302, 429))
            check(error.responseChain.first().requestUrl.startsWith("$baseUrl/wp-json/"))
            check(sent.get() == 2) { "OkHttp must not replay 429 or invoke API fallback" }
            check(challenges.get() == 0) { "A 429 must not enter inherited challenge handling" }
            val blocked = client.getPosts() as FourKhdResult.Failure
            val local = blocked.cause as FourKhdRateLimitException
            check(local.fromCooldown && local.responseChain == error.responseChain && local.contentType == error.contentType)
            check(sent.get() == 2)
        } finally {
            server.stop(0)
        }
    }

    private fun response(request: Request, code: Int, retryAfter: String): Response = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("synthetic")
        .header("Retry-After", retryAfter).body("[]".toResponseBody()).build()
}
