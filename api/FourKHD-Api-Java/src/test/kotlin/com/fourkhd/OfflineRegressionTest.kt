package com.fourkhd

import okhttp3.Interceptor
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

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
}
