package com.fourkhd

import okhttp3.Interceptor
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Standalone offline checks: compile with main sources and invoke main(). */
object OfflineRegressionTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val seen = mutableListOf<String>()
        var body = "[]"
        var failCanonical = false
        val interceptor = Interceptor { chain ->
            val url = chain.request().url
            seen += url.toString()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (failCanonical && url.encodedPath.contains("wp-json")) 404 else 200)
                .message("synthetic").body(body.toResponseBody()).build()
        }
        val injected = OkHttpClient.Builder().addInterceptor(interceptor).build()
        val client = FourKhdClient(FourKhdConfig(baseUrl = "https://example.test/blog"), injected)
        client.updateConfig(client.config.copy(userAgent = "offline-test"))
        check(client.rawHttpClient.interceptors.contains(interceptor))
        check(client.getPosts().getOrThrow().items.isEmpty())

        failCanonical = true
        seen.clear()
        check(client.getPosts(page = 2, search = "a&b").isSuccess)
        check(seen.size == 2)
        val fallback = seen.last().toHttpUrl()
        check(fallback.encodedPath == "/blog/index.php")
        check(fallback.queryParameter("rest_route") == "/wp/v2/posts")
        check(fallback.queryParameter("page") == "2")
        check(fallback.queryParameter("search") == "a&b")
        failCanonical = false

        val original = "https://i0.wp.com/pic.4khd.com/image.webp?page=1"
        val second = "https://i0.wp.com/pic.4khd.com/image.webp?page=2"
        body = """[{"id":1,"slug":"test","jetpack_featured_media_url":"$original","content":{"rendered":"<img src='$original'><img src='$second'><img src='$original'>"}}]"""
        check(client.getPostImages("test").getOrThrow() == listOf(original, second))
        check(client.getPosts().getOrThrow().items.single().thumbnailUrl == original)

        // User-reported address: the nested pic.4khd.com is part of the wp.com path.
        val reported = "https://i0.wp.com/pic.4khd.com/-_6X35aTS-lQ/axUsTiHMwLl/AAAAAAAFItw/07Z9o4EhbxkGo_2EYfPowEfk66fGi0Z7ACNcBGAsYHQ/w1300-rw/ko-onikata-4khd.com-001.webp?w=1300"
        val parsedReported = reported.toHttpUrl()
        check(parsedReported.host == "i0.wp.com")
        check(parsedReported.encodedPath.startsWith("/pic.4khd.com/-_6X35aTS-lQ/"))
        check(parsedReported.encodedQuery == "w=1300" && parsedReported.toString() == reported)
        for (markup in listOf(
            "<img src='$reported'>",
            "<img data-src='$reported' src='placeholder.gif'>",
            "<img data-lazy-src='$reported' src='placeholder.gif'>",
            "<a href='$reported'>image</a>",
        )) {
            body = """[{"id":1,"slug":"test","link":"https://mirror.test/blog/test.html","jetpack_featured_media_url":"$reported","content":{"rendered":"$markup"}}]"""
            check(client.getPostImages("test").getOrThrow() == listOf(reported))
            check(client.getPosts().getOrThrow().items.single().thumbnailUrl == reported)
        }
        println("4KHD exact reported URL preserved through HttpUrl, image attributes, links and thumbnail parsing")

        for (featured in listOf("null", "\"\"", "\"  \"")) {
            body = """[{"id":1,"jetpack_featured_media_url":$featured,"_embedded":{"wp:featuredmedia":[{"source_url":"$original"}]}}]"""
            check(client.getPosts().getOrThrow().items.single().thumbnailUrl == original)
        }
        body = """[{"id":1,"jetpack_featured_media_url":"","_embedded":{"wp:featuredmedia":[{"source_url":" "}]}},{"id":2,"jetpack_featured_media_url":null}]"""
        check(client.getPosts().getOrThrow().items.all { it.thumbnailUrl == null })

        body = """[{"id":1,"slug":"test","link":"https://mirror.test/blog/content/gallery.html?token=a%26b","content":{"rendered":"<img src='images/a.jpg?x=1&amp;y=2'><img src='/root/b.webp'><img src='//cdn.test/c.png'>"}}]"""
        check(client.getPostImages("test").getOrThrow() == listOf(
            "https://mirror.test/blog/content/images/a.jpg?x=1&y=2",
            "https://mirror.test/root/b.webp",
            "https://cdn.test/c.png",
        ))

        val previousConfig = client.config
        val previousHttp = client.rawHttpClient
        check(runCatching { client.updateConfig(previousConfig.copy(baseUrl = "https://other.test", readTimeout = Duration.ofSeconds(-1))) }.isFailure)
        check(client.config == previousConfig && client.rawHttpClient === previousHttp)
        check(runCatching { client.config = previousConfig.copy(connectTimeout = Duration.ofSeconds(-1)) }.isFailure)
        check(client.config == previousConfig && client.rawHttpClient === previousHttp)
        checkAtomicRequestSnapshot()
        RateLimitRegressionTest.run()

        body = """{"code":"blocked","message":"synthetic error"}"""
        val error = client.getPosts()
        check(error is FourKhdResult.Failure && error.httpCode == 200 && error.rawBody == body)
        check(client.getPost(1) is FourKhdResult.Failure)
        for (invalid in listOf("{}", "null", "[{}]", "[null]")) {
            body = invalid
            check(client.getPosts() is FourKhdResult.Failure)
        }
        body = "[]"
        check(client.getPosts().getOrThrow().items.isEmpty())
        println("4KHD offline regression checks passed")
    }

    private fun checkAtomicRequestSnapshot() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = mutableListOf<okhttp3.Request>()
        val oldConfig = FourKhdConfig(baseUrl = "https://old.test/blog", userAgent = "old-agent")
        val oldTimeout = Duration.ofSeconds(7)
        val newConfig = oldConfig.copy(baseUrl = "https://new.test/new", userAgent = "new-agent", readTimeout = oldTimeout)
        val intercepted = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            synchronized(requests) { requests += request }
            if (requests.size == 1) {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            val canonical = request.url.encodedPath.contains("wp-json")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (canonical) 404 else 200).message("synthetic")
                .body("[]".toResponseBody()).build()
        }.build()
        val client = FourKhdClient(oldConfig, intercepted)
        var result: FourKhdResult<*>? = null
        val worker = thread { result = client.getPosts() }
        check(started.await(5, TimeUnit.SECONDS))
        try {
            client.updateConfig(newConfig)
            check(client.config == newConfig)
            check(client.rawHttpClient.readTimeoutMillis == oldTimeout.toMillis().toInt())
        } finally {
            release.countDown()
        }
        worker.join(5000)
        check(!worker.isAlive && result is FourKhdResult.Success)
        check(requests.size == 2 && requests.all { it.url.host == "old.test" && it.header("User-Agent") == "old-agent" })
        check(client.getPosts().isSuccess)
        check(requests.drop(2).all { it.url.host == "new.test" && it.header("User-Agent") == "new-agent" })
    }
}
