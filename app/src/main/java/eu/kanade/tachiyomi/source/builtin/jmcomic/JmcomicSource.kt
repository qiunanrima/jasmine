package eu.kanade.tachiyomi.source.builtin.jmcomic

import android.content.Context
import androidx.core.content.edit
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.builtin.base.AlignedComment
import eu.kanade.tachiyomi.source.builtin.base.AlignedCommentPage
import eu.kanade.tachiyomi.source.builtin.base.AlignedPageResult
import eu.kanade.tachiyomi.source.builtin.base.BaseAlignedMangaSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import io.github.jukomu.jmcomic.android.support.AndroidImageProcessor
import io.github.jukomu.jmcomic.api.enums.Category
import io.github.jukomu.jmcomic.api.enums.ClientType
import io.github.jukomu.jmcomic.api.enums.OrderBy
import io.github.jukomu.jmcomic.api.model.JmImage
import io.github.jukomu.jmcomic.api.model.JmSearchPage
import io.github.jukomu.jmcomic.api.model.SearchQuery
import io.github.jukomu.jmcomic.core.client.JmComicClient
import io.github.jukomu.jmcomic.core.config.JmConfiguration
import io.github.jukomu.jmcomic.core.crypto.JmImageTool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mihon.core.metro.AppCoroutineScope
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.InetSocketAddress
import java.net.Proxy

@Inject
@SingleIn(AppScope::class)
class JmcomicSource(
    private val context: Context,
    @AppCoroutineScope private val scope: CoroutineScope,
) : BaseAlignedMangaSource() {

    override val name: String = "JMComic"
    override val baseUrl: String
        get() = with(getSourcePreferences()) {
            val node = jmNode(getString(PREF_KEY_CLIENT_TYPE, null), getString(PREF_KEY_BASE_URL, null))
            if (node.type == ClientType.HTML && node.host != null) "https://${node.host}" else "https://18comic.vip"
        }

    private val imageProcessor by lazy { AndroidImageProcessor() }

    @Volatile
    private var cachedJmClient: JmComicClient? = null

    @Volatile
    private var authenticatedAccount: String? = null

    @Volatile
    private var authenticatedClient: JmComicClient? = null

    private val loginMutex = Mutex()
    private var clientGeneration = 0L

    private data class LoginAttempt(val client: JmComicClient, val generation: Long)

    private fun loginAttempt() = synchronized(this) { LoginAttempt(getClient(), clientGeneration) }

    private fun isCurrent(attempt: LoginAttempt) =
        clientGeneration == attempt.generation && cachedJmClient === attempt.client

    private fun getClient(): JmComicClient {
        cachedJmClient?.let { return it }
        synchronized(this) {
            cachedJmClient?.let { return it }
            val prefs = getSourcePreferences()
            val node = jmNode(prefs.getString(PREF_KEY_CLIENT_TYPE, null), prefs.getString(PREF_KEY_BASE_URL, null))
            val builder = JmConfiguration.builder()
                .clientType(node.type)
                .retryTimes(2)
                .initRetryTimes(1)
                .domainProbeTimeoutMs(2500)

            node.host?.let { host ->
                if (node.type == ClientType.API) builder.apiDomains(listOf(host)) else builder.htmlDomains(listOf(host))
            }

            val proxyHost = prefs.getString(PREF_KEY_PROXY_HOST, null)
            val proxyPort = prefs.getString(PREF_KEY_PROXY_PORT, null)?.toIntOrNull() ?: 0
            if (!proxyHost.isNullOrBlank() && proxyPort in 1..65535) {
                builder.proxy(proxyHost.trim(), proxyPort)
            }

            return try {
                val client = JmComicClient.create(builder.build())
                cachedJmClient = client
                client
            } catch (e: Throwable) {
                throw IllegalStateException(
                    "JMComic 初始化失败，请检查图源设置中的节点和代理。",
                    e,
                )
            }
        }
    }

    override val requiresLogin: Boolean = false

    override val isUserLoggedIn: Boolean
        get() = !savedAccount.isNullOrBlank()

    override val savedAccount: String?
        get() = getSourcePreferences().getString(PREF_KEY_USERNAME, null)

    override suspend fun login(account: String, password: String): Result<Unit> {
        val generation = synchronized(this) { clientGeneration }
        return withContext(Dispatchers.IO) {
            loginMutex.withLock {
                runCatching {
                    val attempt = synchronized(this@JmcomicSource) {
                        check(clientGeneration == generation) { "JMComic 设置或会话已改变，请重试登录" }
                        loginAttempt()
                    }
                    attempt.client.login(account.trim(), password.trim()).getOrThrow()
                    synchronized(this@JmcomicSource) {
                        check(isCurrent(attempt)) { "JMComic 设置或会话已改变，请重试登录" }
                        authenticatedAccount = account.trim()
                        authenticatedClient = attempt.client
                        getSourcePreferences().edit {
                            putString(PREF_KEY_USERNAME, account.trim())
                            putString(PREF_KEY_PASSWORD, password.trim())
                        }
                    }
                }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    @Synchronized
    override fun logout() {
        invalidateClient()
        getSourcePreferences().edit {
            remove(PREF_KEY_USERNAME)
            remove(PREF_KEY_PASSWORD)
        }
    }

    private data class ImageClient(val host: String, val port: Int, val client: OkHttpClient)

    @Volatile
    private var cachedImageClient: ImageClient? = null

    override val client: OkHttpClient
        get() {
            val prefs = getSourcePreferences()
            val host = prefs.getString(PREF_KEY_PROXY_HOST, null).orEmpty().trim()
            val port = prefs.getString(PREF_KEY_PROXY_PORT, null)?.toIntOrNull() ?: 0
            cachedImageClient?.takeIf { it.host == host && it.port == port }?.let { return it.client }
            return synchronized(this) {
                cachedImageClient?.takeIf { it.host == host && it.port == port }?.let { return it.client }
                buildImageClient(host, port).also { cachedImageClient = ImageClient(host, port, it) }
            }
        }

    private fun buildImageClient(proxyHost: String, proxyPort: Int): OkHttpClient =
        network.client.newBuilder()
            .apply {
                jmImageProxy(proxyHost, proxyPort)?.let { proxy(it) }
            }
            .addInterceptor { chain ->
                val request = chain.request()
                val response = chain.proceed(request)
                val url = request.url.toString()
                if (url.contains("scrambleId=") && response.isSuccessful) {
                    val fragment = url.substringAfter('#', "")
                    val params = fragment.split('&').associate {
                        val parts = it.split('=', limit = 2)
                        parts[0] to parts.getOrElse(1) { "" }
                    }
                    val scrambleIdStr = params["scrambleId"] ?: ""
                    val photoIdStr = params["photoId"] ?: ""
                    val filename = params["filename"] ?: ""
                    if (jmIsGif(filename, response.header("Content-Type"))) return@addInterceptor response
                    val scrambleId = scrambleIdStr.toLongOrNull() ?: 0L
                    val photoId = photoIdStr.toLongOrNull() ?: 0L
                    val filenameWithoutSuffix = filename.substringBeforeLast('.')
                    val numSegments = JmImageTool.calculateNumSegments(scrambleId, photoId, filenameWithoutSuffix)
                    if (numSegments > 0) {
                        val body = response.body
                        val rawBytes = body.bytes()
                        // Some CDNs omit the extension/MIME type. Keep animated
                        // GIF data intact even in that case.
                        if (jmIsGif(filename, response.header("Content-Type"), rawBytes)) {
                            return@addInterceptor response.newBuilder()
                                .body(rawBytes.toResponseBody(body.contentType()))
                                .build()
                        }
                        val dummyImage = JmImage(photoIdStr, scrambleIdStr, filename, url.substringBefore('#'), "", 0)
                        val decrypted = imageProcessor.decryptImage(rawBytes, dummyImage)
                        val mediaType = (response.header("Content-Type") ?: "image/jpeg").toMediaType()
                        return@addInterceptor response.newBuilder()
                            .body(decrypted.toResponseBody(mediaType))
                            .build()
                    }
                }
                response
            }
            .build()

    override suspend fun fetchPopularComics(page: Int): AlignedPageResult {
        ensureLoggedIn()
        return fetchComicsPage(page) { sPage ->
            val query = SearchQuery.builder()
                .orderBy(OrderBy.MOST_LIKED)
                .page(sPage)
                .build()
            getClient().getCategories(query).getOrThrow()
        }
    }

    override suspend fun fetchLatestComics(page: Int): AlignedPageResult {
        ensureLoggedIn()
        return fetchComicsPage(page) { sPage ->
            getClient().getLatest(sPage).getOrThrow()
        }
    }

    override val supportsFavorites: Boolean get() = isUserLoggedIn

    override suspend fun fetchFavoriteComics(page: Int): AlignedPageResult {
        ensureLoggedIn()
        val favoritePage = getClient().getFavouriteComics(page).getOrThrow()
        val list = favoritePage.content() ?: emptyList()
        val mangas = list.map { albumMeta ->
            SManga.create().apply {
                this.url = "/album/${albumMeta.id()}"
                this.title = albumMeta.title().orEmpty()
                this.author = albumMeta.authors()?.joinToString(", ").orEmpty()
                this.thumbnail_url = albumMeta.image()
            }
        }
        val hasNext = favoritePage.currentPage() < favoritePage.totalPages()
        return AlignedPageResult(mangas, hasNext)
    }

    private val favoriteMutex = Mutex()

    override suspend fun addFavoriteComic(comicId: String): Result<Unit> = setFavorite(comicId, true)

    override suspend fun removeFavoriteComic(comicId: String): Result<Unit> = setFavorite(comicId, false)

    private suspend fun setFavorite(comicId: String, desired: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanId = extractComicId(comicId)
        favoriteMutex.withLock {
            runCatching {
                ensureLoggedIn()
                val client = getClient()
                ensureFavoriteState(
                    desired = desired,
                    currentState = { client.getComicDetail(cleanId).getOrThrow().isFavorite() },
                    toggle = { client.favouriteComic(cleanId).getOrThrow() },
                )
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    override val supportsComments: Boolean = true
    override val canPostComment: Boolean get() = isUserLoggedIn

    override suspend fun fetchComments(comicId: String, page: Int): AlignedCommentPage = withContext(Dispatchers.IO) {
        val cleanId = extractComicId(comicId)
        val query = io.github.jukomu.jmcomic.api.model.ForumQuery.album(cleanId)
            .mode(io.github.jukomu.jmcomic.api.enums.ForumMode.ALL)
            .page(page)
            .build()
        val client = getClient()
        val commentList = client.getComments(query).getOrThrow()
        val list: List<io.github.jukomu.jmcomic.api.model.JmComment> = commentList.list() ?: emptyList()
        val isApi = client.rawClient.clientType == ClientType.API
        // HTML reports only this page's count. Probe one further page while nonempty.
        val hasNext = jmHasNextCommentPage(isApi, page, commentList.total(), list.size)
        val totalComments = if (isApi) commentList.total() else 0

        fun mapJmComment(c: io.github.jukomu.jmcomic.api.model.JmComment): AlignedComment {
            val level = c.expinfoData?.level ?: c.expinfo?.filter { it.isDigit() }?.toIntOrNull() ?: 0
            val author = c.nickname.takeIf { !it.isNullOrBlank() }
                ?: c.username.takeIf { !it.isNullOrBlank() }
                ?: "Anonymous"
            val rawReplies = c.replys ?: emptyList()
            val replies = rawReplies.map { reply -> mapJmComment(reply) }

            return AlignedComment(
                id = c.commentId ?: "",
                author = author,
                avatarUrl = c.photo,
                level = level,
                slogan = c.expinfoData?.levelName,
                content = c.content ?: "",
                createdAt = c.postDate,
                likesCount = if (c.likes > 0) c.likes else c.voteUp,
                isLiked = false,
                floor = 0,
                replyCount = replies.size,
                isTop = false,
                replies = replies,
            )
        }

        val mapped = list.map { mapJmComment(it) }
        val totalPages = if (isApi) ((totalComments + 9) / 10).coerceAtLeast(1) else page + if (hasNext) 1 else 0

        AlignedCommentPage(
            comments = mapped,
            currentPage = page,
            totalPages = totalPages.coerceAtLeast(1),
            totalComments = totalComments,
            hasNextPage = hasNext,
        )
    }

    override suspend fun postComment(comicId: String, content: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            ensureLoggedIn()
            val cleanId = extractComicId(comicId)
            getClient().postComment(cleanId, content).getOrThrow()
            Unit
        }
    }

    override suspend fun replyComment(comicId: String, commentId: String, content: String): Result<Unit> = withContext(
        Dispatchers.IO,
    ) {
        runCatching {
            ensureLoggedIn()
            val cleanId = extractComicId(comicId)
            getClient().replyToComment(cleanId, content, commentId).getOrThrow()
            Unit
        }
    }

    override suspend fun fetchSearchComics(page: Int, query: String, filters: FilterList): AlignedPageResult {
        ensureLoggedIn()
        var orderBy = OrderBy.LATEST
        var category = Category.ALL

        for (filter in filters) {
            when (filter) {
                is OrderFilter -> orderBy = filter.toOrderBy()
                is CategoryFilter -> category = filter.toCategory()
                else -> Unit
            }
        }

        val cleanQuery = query.trim()
        return fetchComicsPage(page) { sPage ->
            val queryBuilder = SearchQuery.builder()
                .text(cleanQuery)
                .orderBy(orderBy)
                .category(category)
                .page(sPage)

            val builtQuery = queryBuilder.build()
            if (cleanQuery.isBlank()) {
                getClient().getCategories(builtQuery).getOrThrow()
            } else {
                getClient().searchComics(builtQuery).getOrThrow()
            }
        }
    }

    override suspend fun fetchMangaDetails(comicId: String): SManga {
        ensureLoggedIn()
        val album = getClient().getComicDetail(comicId).getOrThrow()

        return SManga.create().apply {
            this.url = "/album/$comicId"
            this.title = album.title().orEmpty()
            this.author = album.authors()?.joinToString(", ").orEmpty()
            this.description = album.description().orEmpty()

            val genres = mutableListOf<String>()
            album.category()?.title()?.takeIf { it.isNotBlank() }?.let { genres.add(it) }
            album.tags()?.let { genres.addAll(it) }
            this.genres = genres.distinct()

            this.thumbnail_url = album.image()
            this.status = SManga.UNKNOWN
        }
    }

    /**
     * 获取章节列表。
     * JMComic 细微区别：单行本/单话本子的 photoMetas 可能为空，需自动降级为单话章节。
     */
    override suspend fun fetchChapterList(comicId: String): List<SChapter> {
        ensureLoggedIn()
        val album = getClient().getComicDetail(comicId).getOrThrow()
        val metas = album.photoMetas()

        if (metas.isNullOrEmpty()) {
            return listOf(
                SChapter.create().apply {
                    this.url = "/album/$comicId/photo/$comicId"
                    this.name = "全一话"
                    this.number = "1"
                    this.date_upload = album.addTime()?.toLongOrNull()?.let { it * 1000L } ?: 0L
                },
            )
        }

        return metas.sortedByDescending { it.sortOrder() }.map { meta ->
            SChapter.create().apply {
                this.url = "/album/$comicId/photo/${meta.id()}"
                this.name = meta.title().takeIf { !it.isNullOrBlank() } ?: "第 ${meta.sortOrder()} 话"
                this.number = meta.sortOrder().toString()
                this.date_upload = album.addTime()?.toLongOrNull()?.let { it * 1000L } ?: 0L
            }
        }
    }

    /**
     * 获取单章节的图片列表。
     * JMComic 细微区别：图片存在分块混淆重组算法，需要将 scrambleId/photoId/filename 携带在 URL fragment 中。
     */
    override suspend fun fetchComicPages(chapter: SChapter): List<Page> {
        ensureLoggedIn()
        val photoId = chapter.url.substringAfter("/photo/").substringBefore('?')
        val images = getClient().getComicPages(photoId).getOrThrow()

        return images.map { img ->
            val pageUrl = img.downloadUrl
            val fragment = "scrambleId=${img.scrambleId()}&photoId=${img.photoId()}&filename=${img.filename()}"
            val fullUrl = "$pageUrl#$fragment"
            Page(url = fullUrl, imageUrl = fullUrl)
        }
    }

    override fun getFilterList(): FilterList = FilterList(
        OrderFilter(),
        CategoryFilter(),
    )

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val prefs = getSourcePreferences()
        val oldMode = prefs.getString(PREF_KEY_CLIENT_TYPE, null)
        val oldHost = prefs.getString(PREF_KEY_BASE_URL, null)
        val node = jmNode(oldMode, oldHost)
        if (oldMode == "HTML" || (node.host == null && !oldHost.isNullOrBlank())) {
            prefs.edit {
                putString(PREF_KEY_CLIENT_TYPE, if (node.type == ClientType.HTML) "WEB" else "API")
                putString(PREF_KEY_BASE_URL, node.host.orEmpty())
            }
        }
        val clientTypePref = ListPreference(screen.context).apply {
            key = PREF_KEY_CLIENT_TYPE
            title = "客户端模式"
            entries = arrayOf("App 模式 (API，推荐)", "网页模式 (HTML)")
            entryValues = arrayOf("API", "WEB")
            setDefaultValue("API")
            summary = "%s"
            setOnPreferenceChangeListener { _, _ ->
                invalidateClient()
                true
            }
        }
        val accountPref = EditTextPreference(screen.context).apply {
            key = PREF_KEY_USERNAME
            title = "用户名 / 账号 (可选)"
            summary = "登录后可同步收藏夹与历史记录"
            dialogTitle = "输入账号"
            setOnPreferenceChangeListener { _, _ ->
                invalidateClient()
                true
            }
        }
        val passwordPref = EditTextPreference(screen.context).apply {
            key = PREF_KEY_PASSWORD
            title = "密码 (可选)"
            summary = "用于登录 JMComic"
            dialogTitle = "输入密码"
            setOnPreferenceChangeListener { _, _ ->
                invalidateClient()
                true
            }
        }
        val domainPref = EditTextPreference(screen.context).apply {
            key = PREF_KEY_BASE_URL
            title = "主机节点"
            setDefaultValue("")
            summaryProvider = androidx.preference.Preference.SummaryProvider<EditTextPreference> {
                it.text?.takeIf(String::isNotBlank) ?: "自动获取当前模式的节点"
            }
            dialogTitle = "输入当前模式的节点域名，留空自动选择"
            setOnPreferenceChangeListener { _, value ->
                if (value.toString().isNotBlank() && jmNodeHost(value.toString()) == null) {
                    return@setOnPreferenceChangeListener false
                }
                invalidateClient()
                true
            }
        }
        val proxyHostPref = EditTextPreference(screen.context).apply {
            key = PREF_KEY_PROXY_HOST
            title = "HTTP 代理主机 IP"
            summary = "如果直连无法访问，可配置本地代理（如 127.0.0.1）"
            dialogTitle = "输入代理 IP"
            setOnPreferenceChangeListener { _, _ ->
                invalidateClient()
                true
            }
        }
        val proxyPortPref = EditTextPreference(screen.context).apply {
            key = PREF_KEY_PROXY_PORT
            title = "HTTP 代理端口"
            summary = "代理端口（如 7890）"
            dialogTitle = "输入代理端口"
            setOnPreferenceChangeListener { _, _ ->
                invalidateClient()
                true
            }
        }

        screen.addPreference(clientTypePref)
        screen.addPreference(accountPref)
        screen.addPreference(passwordPref)
        screen.addPreference(domainPref)
        screen.addPreference(proxyHostPref)
        screen.addPreference(proxyPortPref)
    }

    private suspend fun fetchComicsPage(
        page: Int,
        fetcher: suspend (serverPage: Int) -> JmSearchPage,
    ): AlignedPageResult = parseSearchPage(fetcher(page))

    private fun parseSearchPage(searchPage: JmSearchPage?): AlignedPageResult {
        if (searchPage == null || searchPage.content().isNullOrEmpty()) {
            return AlignedPageResult(emptyList(), false)
        }
        val mangas = searchPage.content().map { albumMeta ->
            SManga.create().apply {
                this.url = "/album/${albumMeta.id()}"
                this.title = albumMeta.title().orEmpty()
                this.author = albumMeta.authors()?.joinToString(", ").orEmpty()
                this.thumbnail_url = albumMeta.image()
            }
        }
        // Some library page totals are derived from a fixed upstream page size.
        // Follow server pages until empty so shorter pages cannot hide results.
        return AlignedPageResult(mangas, true)
    }

    @Synchronized
    private fun invalidateClient() {
        val previous = cachedJmClient
        clientGeneration++
        cachedJmClient = null
        authenticatedAccount = null
        authenticatedClient = null
        cachedImageClient = null
        // A discovered node list owns a probe scheduler. Closing it can wait for in-flight calls.
        if (previous != null) {
            scope.launch(Dispatchers.IO) { previous.close() }
        }
    }

    private suspend fun ensureLoggedIn() = loginMutex.withLock {
        val credentials = synchronized(this) {
            val prefs = getSourcePreferences()
            val username = prefs.getString(PREF_KEY_USERNAME, null)
            val password = prefs.getString(PREF_KEY_PASSWORD, null)
            if (username.isNullOrBlank() || password.isNullOrBlank()) return@withLock
            val attempt = loginAttempt()
            val account = username.trim()
            if (authenticatedAccount == account && authenticatedClient === attempt.client) return@withLock
            Triple(attempt, account, password.trim())
        }
        val (attempt, account, password) = credentials
        val result = attempt.client.login(account, password)
        synchronized(this) {
            check(isCurrent(attempt)) { "JMComic 设置或会话已改变，请重试" }
            if (result.isSuccess) {
                authenticatedAccount = account
                authenticatedClient = attempt.client
            }
        }
    }

    private class OrderFilter : Filter.Select<String>("排序方式", ORDER_LABELS, 0) {
        fun toOrderBy(): OrderBy = ORDER_VALUES[state]
    }

    private class CategoryFilter : Filter.Select<String>("分类筛选", CATEGORY_LABELS, 0) {
        fun toCategory(): Category = CATEGORY_VALUES[state]
    }

    override val supportsCategories: Boolean = true

    override suspend fun fetchCategories() = withContext(Dispatchers.IO) {
        ensureLoggedIn()
        val categories = getClient().getCategoriesList().getOrThrow().categories()
        val options = categoryOptions { CategoryFilter() }
        categories.mapNotNull { category ->
            val index = CATEGORY_VALUES.indexOfFirst { it.value == category.slug() || it.value == category.id() }
            options.getOrNull(index - 1)?.copy(
                name =
                category.name().takeUnless { it.isNullOrBlank() } ?: CATEGORY_LABELS[index],
            )
        }.distinctBy { it.name }
    }

    companion object {
        private const val PREF_KEY_CLIENT_TYPE = "pref_jmcomic_client_type"
        private const val PREF_KEY_USERNAME = "pref_jmcomic_username"
        private const val PREF_KEY_PASSWORD = "pref_jmcomic_password"
        private const val PREF_KEY_BASE_URL = "pref_jmcomic_base_url"
        private const val PREF_KEY_PROXY_HOST = "pref_jmcomic_proxy_host"
        private const val PREF_KEY_PROXY_PORT = "pref_jmcomic_proxy_port"

        private val ORDER_LABELS = arrayOf("最新发布", "最多点击", "最多图片", "最多爱心")
        private val ORDER_VALUES = arrayOf(OrderBy.LATEST, OrderBy.MOST_VIEWED, OrderBy.MOST_IMAGES, OrderBy.MOST_LIKED)

        private val CATEGORY_LABELS = arrayOf("全部", "同人", "单本", "短篇", "其他", "韩漫", "美漫", "Cosplay", "3D")
        private val CATEGORY_VALUES = arrayOf(
            Category.ALL, Category.DOUJIN, Category.SINGLE, Category.SHORT,
            Category.OTHER, Category.KOREAN, Category.AMERICAN, Category.COSPLAY, Category.IMAGE_3D,
        )
    }
}

internal fun jmImageProxy(host: String, port: Int): Proxy? =
    if (host.isNotBlank() && port in 1..65535) {
        Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host.trim(), port))
    } else {
        null
    }

internal fun jmIsGif(filename: String, contentType: String?, bytes: ByteArray? = null): Boolean =
    filename.endsWith(".gif", ignoreCase = true) ||
        contentType?.substringBefore(';')?.trim()?.equals("image/gif", ignoreCase = true) == true ||
        (
            bytes != null && bytes.size >= 6 &&
                (
                    bytes.copyOfRange(0, 6).contentEquals("GIF87a".toByteArray()) ||
                        bytes.copyOfRange(0, 6).contentEquals("GIF89a".toByteArray())
                    )
            )

internal data class JmNode(val type: ClientType, val host: String?)

private fun jmNodeHost(value: String): String? {
    val url = jmPublicBaseUrl(value).toHttpUrlOrNull() ?: return null
    return url.host.takeIf {
        url.encodedPath == "/" && url.username.isEmpty() && url.password.isEmpty() && url.query == null &&
            url.fragment == null && url.port == if (url.isHttps) 443 else 80
    }
}

internal fun jmNode(mode: String?, value: String?): JmNode {
    // Opening the old settings screen persisted HTML and an API-only domain, even without user input.
    val host = value?.takeIf(String::isNotBlank)?.let(::jmNodeHost)?.takeUnless { it == "www.cdnaspa.vip" }
    val html = mode == "WEB" || (mode != "API" && host != null)
    return JmNode(if (html) ClientType.HTML else ClientType.API, host)
}

internal fun jmPublicBaseUrl(domain: String): String {
    val trimmed = domain.trim().trimEnd('/')
    return if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) trimmed else "https://$trimmed"
}

internal fun jmHasNextCommentPage(isApi: Boolean, page: Int, total: Int, count: Int): Boolean =
    if (isApi) page.toLong() * 10 < total else count > 0

internal suspend fun ensureFavoriteState(
    desired: Boolean,
    currentState: suspend () -> Boolean,
    toggle: suspend () -> Unit,
) {
    if (currentState() != desired) {
        toggle()
        check(currentState() == desired) { "JMComic favorite state did not update" }
    }
}
