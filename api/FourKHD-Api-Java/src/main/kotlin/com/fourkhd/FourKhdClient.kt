package com.fourkhd

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.logging.HttpLoggingInterceptor
import org.jsoup.Jsoup

class FourKhdClient(
    @Volatile var config: FourKhdConfig = FourKhdConfig(),
    baseClient: OkHttpClient? = null,
) {
    private val baseHttpClient = baseClient

    @Volatile
    private var httpClient: OkHttpClient = buildClient(config, baseClient)

    val rawHttpClient: OkHttpClient get() = httpClient

    fun updateConfig(newConfig: FourKhdConfig) {
        config = newConfig
        httpClient = buildClient(newConfig, baseHttpClient)
    }

    fun getPosts(
        page: Int = 1,
        orderBy: String = "date",
        search: String? = null,
        slug: String? = null,
    ): FourKhdResult<FourKhdPage<FourKhdPost>> {
        val safePage = page.coerceAtLeast(1)
        val url = apiUrl("/wp/v2/posts").newBuilder()
            .addQueryParameter("page", safePage.toString())
            .addQueryParameter("per_page", "20")
            .addQueryParameter("_embed", "1")
            .addQueryParameter("orderby", orderBy)
        search?.takeIf { it.isNotBlank() }?.let { url.addQueryParameter("search", it) }
        slug?.takeIf { it.isNotBlank() }?.let { url.addQueryParameter("slug", it) }
        return execute(url.build(), legacyApiUrl("/wp/v2/posts", url.build())).map { response ->
            val element = JsonParser.parseString(response.body)
            check(element.isJsonArray) { "4KHD posts response must be an array" }
            val posts = element.asJsonArray.map { entry ->
                parsePost(entry.asJsonObject)
                    ?: throw IllegalStateException("4KHD response did not contain a post")
            }
            FourKhdPage(posts, safePage, response.totalPages.coerceAtLeast(safePage))
        }
    }

    fun getPost(id: Int): FourKhdResult<FourKhdPost> =
        execute(apiUrl("/wp/v2/posts/$id"), legacyApiUrl("/wp/v2/posts/$id")).map {
            parsePost(JsonParser.parseString(it.body).asJsonObject)
                ?: throw IllegalStateException("4KHD response did not contain a post")
        }

    fun getPostBySlug(slug: String): FourKhdResult<FourKhdPost?> =
        getPosts(page = 1, slug = slug).map { it.items.firstOrNull() }

    fun getPostImages(slug: String): FourKhdResult<List<String>> =
        getPostBySlug(slug).map { post -> post?.let(::extractImageUrls).orEmpty() }

    private fun parsePost(json: JsonObject): FourKhdPost? {
        val id = json.get("id")?.asInt ?: return null
        val title = json.getAsJsonObject("title")?.get("rendered")?.asString.orEmpty()
        val content = json.getAsJsonObject("content")?.get("rendered")?.asString.orEmpty()
        val link = json.get("link")?.asString.orEmpty()
        val slug = json.get("slug")?.asString ?: runCatching {
            link.toHttpUrl().encodedPath.trim('/').substringAfterLast('/').substringBefore(".html")
        }.getOrDefault("")
        val date = json.get("date")?.asString.orEmpty()
        val thumbnail = json.get("jetpack_featured_media_url")?.takeUnless { it.isJsonNull }?.asString
            ?: json.getAsJsonObject("_embedded")?.getAsJsonArray("wp:featuredmedia")
                ?.firstOrNull()?.asJsonObject?.get("source_url")?.asString
        val categories = json.getAsJsonObject("_embedded")?.getAsJsonArray("wp:term")
            ?.flatMap { it.asJsonArray.mapNotNull { term -> term.asJsonObject.get("name")?.asString } }
            .orEmpty()
        return FourKhdPost(
            id,
            slug,
            link,
            date,
            Jsoup.parse(title).text(),
            content,
            thumbnail?.let(::normalizeImageUrl),
            categories,
        )
    }

    private fun extractImageUrls(post: FourKhdPost): List<String> {
        val document = Jsoup.parseBodyFragment(post.contentHtml, config.normalizedBaseUrl())
        val root = document.selectFirst(".entry-content.wp-block-post-content, .entry-content") ?: document.body()
        val candidates = root.select("img[data-src], img[data-lazy-src], img[src]")
            .mapNotNull { element -> sequenceOf("abs:data-src", "abs:data-lazy-src", "abs:src").map { element.attr(it).trim() }.firstOrNull(::isImageUrl) }
        val links = if (candidates.isEmpty()) root.select("a[href]").map { it.attr("abs:href").trim() }.filter(::isImageUrl) else emptyList()
        return (candidates + links)
            .map(::normalizeImageUrl)
            .filter(String::isNotBlank)
            .distinct()
    }

    private fun normalizeImageUrl(url: String): String {
        val parsed = url.replace("\\/", "/").replace("&amp;", "&").toHttpUrl()
        return parsed.toString()
    }

    private fun isImageUrl(url: String): Boolean = Regex("\\.(?:jpe?g|png|webp|gif|avif)(?:$|\\?)", RegexOption.IGNORE_CASE).containsMatchIn(url)

    private fun apiUrl(route: String): HttpUrl = config.normalizedBaseUrl().toHttpUrl().newBuilder()
        .addPathSegment("wp-json")
        .addPathSegments(route.trimStart('/'))
        .build()

    private fun legacyApiUrl(route: String, canonicalUrl: HttpUrl? = null): HttpUrl {
        val base = config.normalizedBaseUrl().toHttpUrl().newBuilder()
            .addPathSegment("index.php")
        canonicalUrl?.let { base.encodedQuery(it.encodedQuery) }
        base.setQueryParameter("rest_route", route)
        return base.build()
    }

    private data class RawResponse(val body: String, val totalPages: Int)

    private fun execute(url: HttpUrl, fallbackUrl: HttpUrl? = null): FourKhdResult<RawResponse> {
        val first = executeOnce(url)
        if (fallbackUrl != null && first is FourKhdResult.Failure) {
            val fallback = executeOnce(fallbackUrl)
            if (fallback is FourKhdResult.Success) return fallback
        }
        return first
    }

    private fun executeOnce(url: HttpUrl): FourKhdResult<RawResponse> = try {
        httpClient.newCall(
            Request.Builder().url(url).header("User-Agent", config.userAgent).header("Accept", "application/json").build(),
        ).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                FourKhdResult.Failure(response.code, "HTTP ${response.code}", body)
            } else if (!isJson(body)) {
                FourKhdResult.Failure(response.code, "4KHD returned a non-JSON response", body)
            } else if (JsonParser.parseString(body).let { it.isJsonObject && it.asJsonObject.has("code") && it.asJsonObject.has("message") }) {
                FourKhdResult.Failure(response.code, "4KHD returned an API error", body)
            } else {
                FourKhdResult.Success(RawResponse(body, response.header("X-WP-TotalPages")?.toIntOrNull() ?: 1), response.code)
            }
        }
    } catch (error: Throwable) {
        FourKhdResult.Failure(null, error.message, cause = error)
    }

    private fun isJson(body: String): Boolean = runCatching { JsonParser.parseString(body) }.isSuccess

    private fun buildClient(cfg: FourKhdConfig, base: OkHttpClient?): OkHttpClient = (base?.newBuilder() ?: OkHttpClient.Builder())
        .connectTimeout(cfg.connectTimeout)
        .readTimeout(cfg.readTimeout)
        .writeTimeout(cfg.writeTimeout)
        .apply { if (cfg.enableLogging) addInterceptor(HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC }) }
        .build()
}
