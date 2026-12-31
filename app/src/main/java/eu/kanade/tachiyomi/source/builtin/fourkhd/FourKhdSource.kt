package eu.kanade.tachiyomi.source.builtin.fourkhd

import android.content.Context
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceScreen
import com.fourkhd.FourKhdClient
import com.fourkhd.FourKhdConfig
import com.fourkhd.FourKhdConstants
import com.fourkhd.FourKhdPost
import com.fourkhd.FourKhdRateLimitInterceptor
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.MangaUrlIdentitySource
import eu.kanade.tachiyomi.source.builtin.base.AlignedPageResult
import eu.kanade.tachiyomi.source.builtin.base.BaseAlignedMangaSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Built-in source adapter for 4KHD's WordPress REST API. */
@Inject
@SingleIn(AppScope::class)
class FourKhdSource(
    private val context: Context,
) : BaseAlignedMangaSource(), MangaUrlIdentitySource {

    override val name: String = "4KHD"
    override val lang: String = "all"

    override val baseUrl: String
        get() = getSourcePreferences().getString(PREF_KEY_BASE_URL, FourKhdConstants.DEFAULT_BASE_URL)
            ?: FourKhdConstants.DEFAULT_BASE_URL

    @Volatile
    private var clientInstance: FourKhdClient? = null

    // Preserve the cooldown across client/settings rebuilds and share it with image requests.
    private val rateLimitInterceptor = FourKhdRateLimitInterceptor()

    private fun getClient(): FourKhdClient {
        clientInstance?.let { return it }
        synchronized(this) {
            clientInstance?.let { return it }
            val client = FourKhdClient(
                FourKhdConfig(baseUrl = baseUrl),
                network.client,
                rateLimitInterceptor,
            )
            clientInstance = client
            return client
        }
    }

    override val client: OkHttpClient
        get() = getClient().rawHttpClient

    override suspend fun fetchPopularComics(page: Int): AlignedPageResult = withContext(Dispatchers.IO) {
        parsePage(runInterruptible { getClient().getPosts(page = page, orderBy = "modified").getOrThrow() })
    }

    override suspend fun fetchLatestComics(page: Int): AlignedPageResult = withContext(Dispatchers.IO) {
        parsePage(runInterruptible { getClient().getPosts(page = page, orderBy = "date").getOrThrow() })
    }

    override suspend fun fetchSearchComics(
        page: Int,
        query: String,
        filters: FilterList,
    ): AlignedPageResult = withContext(Dispatchers.IO) {
        parsePage(
            runInterruptible {
                getClient().getPosts(
                    page = page,
                    orderBy = "date",
                    search = query.takeIf { it.isNotBlank() },
                ).getOrThrow()
            },
        )
    }

    private suspend fun postBySlug(slug: String): FourKhdPost = runInterruptible(Dispatchers.IO) {
        getClient().getPostBySlug(slug).getOrThrow() ?: error("4KHD post not found: $slug")
    }

    override suspend fun fetchMangaDetails(comicId: String): SManga = postBySlug(comicId).toManga()

    override suspend fun fetchChapterList(comicId: String): List<SChapter> = listOf(postBySlug(comicId).toChapter())

    private fun FourKhdPost.toChapter(): SChapter = SChapter.create().apply {
        url = rememberPermalink(this@toChapter)
        name = "Gallery"
        chapter_number = 1f
        date_upload = parseDate(date)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = withContext(Dispatchers.IO) {
        if (!fetchDetails && !fetchChapters) return@withContext SMangaUpdate(manga, chapters)
        // Details and the single gallery chapter come from the very same WordPress response.
        val post = postBySlug(extractComicId(manga.url))
        val details = if (fetchDetails) {
            post.toManga().apply {
                url = manga.url
                initialized = true
            }
        } else {
            manga
        }
        val updated = if (fetchChapters) {
            val chapter = post.toChapter()
            chapters.singleOrNull()?.let { existing ->
                if (canonicalMangaUrl(existing.url) == canonicalMangaUrl(chapter.url)) chapter.url = existing.url
            }
            listOf(chapter)
        } else {
            chapters
        }
        SMangaUpdate(details, updated)
    }

    override suspend fun fetchComicPages(chapter: SChapter): List<Page> = withContext(Dispatchers.IO) {
        val slug = extractComicId(chapter.url)
        runInterruptible { getClient().getPostImages(slug).getOrThrow() }.mapIndexed { index, imageUrl ->
            Page(index, url = imageUrl, imageUrl = imageUrl)
        }
    }

    override fun extractComicId(url: String): String = fourKhdSlug(url)

    override fun canonicalMangaUrl(url: String): String? = canonicalFourKhdUrl(url)

    override fun getMangaUrl(manga: SManga): String = permalinkFor(manga.url)

    override fun getChapterUrl(chapter: SChapter): String = permalinkFor(chapter.url)

    override fun getFilterList(): FilterList = FilterList()

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val baseUrlPreference = EditTextPreference(screen.context).apply {
            key = PREF_KEY_BASE_URL
            title = "站点 / API 基础地址"
            dialogTitle = "输入 4KHD 站点地址"
            setDefaultValue(FourKhdConstants.DEFAULT_BASE_URL)
            summary = "%s"
            setOnPreferenceChangeListener { _, newValue ->
                val value = newValue.toString().trim().trimEnd('/')
                if (value.isBlank()) return@setOnPreferenceChangeListener false
                clientInstance = null
                true
            }
        }
        screen.addPreference(baseUrlPreference)
    }

    private fun parsePage(page: com.fourkhd.FourKhdPage<FourKhdPost>): AlignedPageResult =
        AlignedPageResult(page.items.map { it.toManga() }, page.hasNextPage)

    private fun FourKhdPost.toManga(): SManga = SManga.create().apply {
        title = this@toManga.title
        thumbnail_url = thumbnailUrl.orEmpty()
        description = Jsoup.parse(contentHtml).text().takeIf { it.isNotBlank() }
        genre = categories.joinToString(", ").takeIf { it.isNotBlank() }
        status = SManga.COMPLETED
        url = rememberPermalink(this@toManga)
    }

    private fun rememberPermalink(post: FourKhdPost): String {
        val link = post.link.toHttpUrl().toString()
        getSourcePreferences().edit().putString(permalinkKey(post.slug), link).apply()
        return link
    }

    private fun permalinkKey(slug: String): String = "permalink:${baseUrl.trimEnd('/')}:$slug"

    private fun permalinkFor(identity: String): String {
        getSourcePreferences().getString(permalinkKey(extractComicId(identity)), null)?.let { return it }
        if (identity.startsWith("https://") || identity.startsWith("http://")) return identity.toHttpUrl().toString()
        // Restored/old entries may not have a known permalink yet. Let WordPress resolve its slug.
        return baseUrl.toHttpUrl().newBuilder()
            .addPathSegment("")
            .addQueryParameter("name", extractComicId(identity))
            .build().toString()
    }

    private fun parseDate(value: String): Long = runCatching {
        Instant.parse(value).toEpochMilli()
    }.recoverCatching {
        LocalDateTime.parse(value).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.getOrDefault(0L)

    companion object {
        // Increment when page parsing changes. Only FourKHD page tables are invalidated.
        const val PAGE_LIST_CACHE_VERSION = 2
        private const val PREF_KEY_BASE_URL = "pref_fourkhd_base_url"
    }
}
