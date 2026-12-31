package eu.kanade.tachiyomi.data.library

import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.source.builtin.base.BaseAlignedMangaSource
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.source.service.SourceManager

@Inject
class LibraryFavoritesSync(
    private val sourceManager: SourceManager,
    private val getCategories: GetCategories,
    private val createCategoryWithName: CreateCategoryWithName,
    private val setMangaCategories: SetMangaCategories,
    private val networkToLocalManga: NetworkToLocalManga,
    private val updateManga: UpdateManga,
    private val getLibraryManga: GetLibraryManga,
) {
    private val syncMutex = Mutex()

    /**
     * 获取或创建指定名称的分类。
     */
    suspend fun getOrCreateCategory(name: String): Category? {
        val cleanName = name.trim().ifBlank { "本地" }
        val existing = getCategories.await().firstOrNull { it.name.equals(cleanName, ignoreCase = true) }
        if (existing != null) return existing

        val _ = createCategoryWithName.await(cleanName)
        return getCategories.await().firstOrNull { it.name.equals(cleanName, ignoreCase = true) }
    }

    /**
     * 将书架中未归类或仅在默认分类下的漫画，按照其对应的 API/图源名称自动归类。
     */
    suspend fun categorizeUncategorizedManga() = withContext(Dispatchers.IO) {
        val allLibrary = getLibraryManga.await()

        for (item in allLibrary) {
            val manga = item.manga
            if (item.categories.isEmpty() || item.categories.all { it == 0L }) {
                val source = sourceManager.get(manga.source)
                val sourceName = source?.name?.trim()?.ifBlank { "本地" } ?: "本地"
                val category = getOrCreateCategory(sourceName)
                if (category != null) {
                    setMangaCategories.await(manga.id, listOf(category.id))
                }
            }
        }
    }

    /**
     * 每次打开收藏页时调用：加载各登录账号的远程收藏漫画，加入本地书架，并自动按 API 名分类。
     */
    suspend fun syncRemoteFavorites(): Unit = withContext(Dispatchers.IO) {
        // 1. 先确保本地现有漫画都归入对应 API 分类
        categorizeUncategorizedManga()

        // 2. 遍历已对齐且支持收藏并已登录的图源
        val sources = sourceManager.getOnlineSources()
        for (source in sources) {
            if (source is BaseAlignedMangaSource && source.supportsFavorites && source.isUserLoggedIn) {
                try {
                    val category = getOrCreateCategory(source.name)
                    var page = 1
                    var hasNext = true
                    val maxPages = 5 // 打开书架时默认预加载前 5 页收藏
                    while (hasNext && page <= maxPages) {
                        val result = source.fetchFavoriteComics(page)
                        for (sManga in result.mangas) {
                            try {
                                val domainManga = sManga.toDomainManga(source.id)
                                val localManga = networkToLocalManga(domainManga)
                                // Existing favorites keep their date added and user-assigned categories.
                                if (!localManga.favorite) {
                                    check(updateManga.awaitUpdateFavorite(localManga.id, true)) {
                                        "Failed to save local favorite"
                                    }
                                    if (category != null) {
                                        setMangaCategories.await(localManga.id, listOf(category.id))
                                    }
                                }
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                logcat(LogPriority.WARN, e) {
                                    "Failed to sync remote favorite to library: ${sManga.title}"
                                }
                            }
                        }
                        hasNext = result.hasNextPage
                        page++
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    logcat(LogPriority.ERROR, e) { "Failed to fetch remote favorites for ${source.name}" }
                }
            }
        }
    }

    /**
     * 一键全量双向同步：
     * 先完整读取远程收藏，仅上传远程缺失项，再将远程漫画保存到本地书架。
     * 无法取得完整快照时不上传，避免覆盖远程已有收藏的分类及备注。
     */
    suspend fun syncAll(sourceId: Long? = null): SyncResult = syncMutex.withLock {
        withContext(Dispatchers.IO) { syncAllInternal(sourceId) }
    }

    private suspend fun syncAllInternal(sourceId: Long?): SyncResult {
        var uploadedCount = 0
        var downloadedCount = 0
        val failures = mutableListOf<SyncFailure>()

        val sources = if (sourceId != null) {
            listOfNotNull(sourceManager.get(sourceId))
        } else {
            sourceManager.getOnlineSources()
        }

        val libraryManga = getLibraryManga.await()

        for (source in sources) {
            if (source is BaseAlignedMangaSource && source.supportsFavorites && source.isUserLoggedIn) {
                val remote = linkedMapOf<String, SManga>()
                var snapshotComplete = false
                var page = 1
                while (true) {
                    try {
                        val result = source.fetchFavoriteComics(page)
                        val previousSize = remote.size
                        for (manga in result.mangas) {
                            val key = source.extractComicId(manga.url)
                            check(key.isNotBlank()) { "Invalid remote favorite identity" }
                            remote[key] = manga
                        }
                        if (!result.hasNextPage) {
                            snapshotComplete = true
                            break
                        }
                        check(remote.size > previousSize) { "Favorites pagination made no progress at page $page" }
                        page++
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        failures += SyncFailure(source.name, "读取收藏第 $page 页", e.message.orEmpty())
                        logcat(LogPriority.ERROR, e) { "Error fetching remote favorites page $page" }
                        break
                    }
                }
                if (!snapshotComplete) continue

                val category = try {
                    checkNotNull(getOrCreateCategory(source.name)) { "Failed to create source category" }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    failures += SyncFailure(source.name, "创建本地分类", e.message.orEmpty())
                    continue
                }

                val localOfSource = libraryManga.filter { it.manga.source == source.id }
                    .distinctBy { source.extractComicId(it.manga.url) }
                for (item in localOfSource) {
                    try {
                        val key = source.extractComicId(item.manga.url)
                        check(key.isNotBlank()) { "Invalid local favorite identity" }
                        if (key in remote) continue
                        source.addFavoriteComic(item.manga.url).getOrThrow()
                        uploadedCount++
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        failures += SyncFailure(source.name, "上传 ${item.manga.title}", e.message.orEmpty())
                        logcat(LogPriority.WARN, e) { "Failed to push favorite to remote: ${item.manga.title}" }
                    }
                }

                for (sManga in remote.values) {
                    try {
                        val localManga = networkToLocalManga(sManga.toDomainManga(source.id))
                        if (!localManga.favorite) {
                            check(updateManga.awaitUpdateFavorite(localManga.id, true)) {
                                "Failed to save local favorite"
                            }
                            downloadedCount++
                            setMangaCategories.await(localManga.id, listOf(category.id))
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        failures += SyncFailure(source.name, "下载 ${sManga.title}", e.message.orEmpty())
                        logcat(LogPriority.WARN, e) { "Failed to pull remote favorite: ${sManga.title}" }
                    }
                }
            }
        }

        try {
            categorizeUncategorizedManga()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            failures += SyncFailure("本地书架", "整理分类", e.message.orEmpty())
        }
        return SyncResult(uploaded = uploadedCount, downloaded = downloadedCount, failures = failures)
    }

    data class SyncFailure(val source: String, val operation: String, val message: String)

    data class SyncResult(val uploaded: Int, val downloaded: Int, val failures: List<SyncFailure> = emptyList())
}
