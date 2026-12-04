package mihon.feature.migration.list

import androidx.annotation.FloatRange
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import logcat.LogPriority
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.migration.usecases.MigrationSession
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.feature.migration.list.models.MigratingManga
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import mihon.feature.migration.list.search.SmartSourceSearchEngine
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import java.util.concurrent.ConcurrentHashMap

@AssistedInject
class MigrationListViewModel(
    @Assisted mangaIds: Collection<Long>,
    @Assisted extraSearchQuery: String?,
    private val preferences: SourcePreferences,
    private val sourceManager: SourceManager,
    private val getManga: GetManga,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val migrateManga: MigrateMangaUseCase,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
) : ViewModel() {

    val state: StateFlow<MigrationListViewModel.State>
        field = MutableStateFlow<MigrationListViewModel.State>(State())

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(mangaIds: Collection<Long>, extraSearchQuery: String?): MigrationListViewModel
    }

    private val smartSearchEngine = SmartSourceSearchEngine(extraSearchQuery)

    val items
        inline get() = state.value.items

    private val hideUnmatched = preferences.migrationHideUnmatched.get()
    private val hideWithoutUpdates = preferences.migrationHideWithoutUpdates.get()

    private val navigateBackChannel = Channel<Unit>()
    val navigateBackEvent = navigateBackChannel.receiveAsFlow()

    private var migrateJob: Job? = null
    private val migrateJobLock = Any()
    private val migrationSessions = ConcurrentHashMap<Long, MigrationSession>()
    private val searchRequests = ConcurrentHashMap<Long, SearchRequest>()

    private class SearchRequest(var job: Job? = null)

    private val migrationErrorChannel = Channel<Throwable>(Channel.BUFFERED)
    val migrationErrorEvent = migrationErrorChannel.receiveAsFlow()

    init {
        viewModelScope.launchIO {
            val manga = mangaIds
                .map {
                    async {
                        val manga = getManga.await(it) ?: return@async null
                        val chapterInfo = getChapterInfo(it)
                        MigratingManga(
                            manga = manga,
                            chapterCount = chapterInfo.chapterCount,
                            latestChapter = chapterInfo.latestChapter,
                            source = sourceManager.getOrStub(manga.source).getNameForMangaInfo(),
                            parentContext = viewModelScope.coroutineContext,
                        )
                    }
                }
                .awaitAll()
                .filterNotNull()
            state.update { it.copy(items = manga) }
            runMigrations(manga)
        }
    }

    private suspend fun getChapterInfo(id: Long) = getChaptersByMangaId.await(id).let { chapters ->
        ChapterInfo(
            latestChapter = chapters.maxOfOrNull { it.chapterNumber },
            chapterCount = chapters.size,
        )
    }

    private suspend fun Manga.toSuccessSearchResult(): SearchResult.Success {
        val chapterInfo = getChapterInfo(id)
        val source = sourceManager.getOrStub(source).getNameForMangaInfo()
        return SearchResult.Success(
            manga = this,
            chapterCount = chapterInfo.chapterCount,
            latestChapter = chapterInfo.latestChapter,
            source = source,
        )
    }

    private suspend fun runMigrations(mangas: List<MigratingManga>) {
        val prioritizeByChapters = preferences.migrationPrioritizeByChapters.get()
        val deepSearchMode = preferences.migrationDeepSearchMode.get()

        val sources = preferences.migrationSources.get()
            .mapNotNull { sourceManager.get(it) }

        for (manga in mangas) {
            if (!currentCoroutineContext().isActive) break
            if (manga.manga.id !in state.value.mangaIds) continue
            if (manga.searchResult.value != SearchResult.Searching) continue
            if (!manga.migrationScope.isActive) continue

            val request = synchronized(manga) {
                if (searchRequests.containsKey(manga.manga.id)) return@synchronized null
                SearchRequest().also { searchRequests[manga.manga.id] = it }
            } ?: continue

            val result = try {
                val searchJob = manga.migrationScope.async(start = CoroutineStart.LAZY) {
                    if (prioritizeByChapters) {
                        val sourceSemaphore = Semaphore(5)
                        sources.map { source ->
                            async innerAsync@{
                                sourceSemaphore.withPermit {
                                    val result = searchSource(manga.manga, source, deepSearchMode)
                                    if (result == null || result.second.chapterCount == 0) return@innerAsync null
                                    result
                                }
                            }
                        }
                            .mapNotNull { it.await() }
                            .maxByOrNull { it.second.latestChapter ?: 0.0 }
                    } else {
                        sources.forEach { source ->
                            val result = searchSource(manga.manga, source, deepSearchMode)
                            if (result != null) return@async result
                        }
                        null
                    }
                }
                synchronized(manga) {
                    if (searchRequests[manga.manga.id] === request) {
                        request.job = searchJob
                    } else {
                        searchJob.cancel()
                    }
                }
                searchJob.await()
            } catch (_: CancellationException) {
                continue
            }

            if (result != null && result.first.thumbnailUrl == null) {
                try {
                    updateMangaFromRemote(result.first, fetchDetails = true, manualFetch = true).getOrThrow().manga
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }

            val searchResult = try {
                result?.first?.toSuccessSearchResult() ?: SearchResult.NotFound
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e)
                SearchResult.NotFound
            }
            synchronized(manga) {
                if (searchRequests[manga.manga.id] !== request) return@synchronized
                manga.searchResult.value = searchResult
                if ((result == null && hideUnmatched) ||
                    (
                        result != null && hideWithoutUpdates &&
                            (result.second.latestChapter ?: 0.0) <= (manga.latestChapter ?: 0.0)
                        )
                ) {
                    removeManga(manga)
                }
            }

            updateMigrationProgress()
        }
    }

    private suspend fun searchSource(
        manga: Manga,
        source: Source,
        deepSearchMode: Boolean,
    ): Pair<Manga, ChapterInfo>? {
        return try {
            val searchResult = if (deepSearchMode) {
                smartSearchEngine.deepSearch(source, manga.title)
            } else {
                smartSearchEngine.regularSearch(source, manga.title)
            }

            if (searchResult == null || (searchResult.url == manga.url && source.id == manga.source)) return null

            val localManga = networkToLocalManga(searchResult)
            try {
                updateMangaFromRemote(localManga, fetchChapters = true).getOrThrow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            }
            localManga to getChapterInfo(localManga.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun updateMigrationProgress() {
        state.update { state ->
            state.copy(
                finishedCount = items.count { it.searchResult.value != SearchResult.Searching },
                migrationComplete = migrationComplete(),
            )
        }
        if (items.isEmpty()) {
            navigateBack()
        }
    }

    private fun migrationComplete() = items.all { it.searchResult.value != SearchResult.Searching } &&
        items.any { it.searchResult.value is SearchResult.Success }

    fun useMangaForMigration(current: Long, target: Long, onMissingChapters: () -> Unit) {
        // The target has already been committed; changing the match must not imply a new migration.
        if (migrationSessions[current]?.state?.value is MigrationSession.State.CleanupPending) return
        val migratingManga = items.find { it.manga.id == current } ?: return
        val request = synchronized(migratingManga) {
            searchRequests.remove(current)?.job?.cancel()
            SearchRequest().also {
                searchRequests[current] = it
                migratingManga.searchResult.value = SearchResult.Searching
            }
        }
        val job = migratingManga.migrationScope.async(start = CoroutineStart.LAZY) {
            val manga = getManga.await(target) ?: error("Migration target is unavailable")
            val source = checkNotNull(sourceManager.get(manga.source))
            updateMangaFromRemote(source = source, manga = manga, fetchChapters = true)
                .getOrThrow().manga.toSuccessSearchResult()
        }
        synchronized(migratingManga) {
            if (searchRequests[current] === request) request.job = job else job.cancel()
        }
        viewModelScope.launchIO {
            updateMigrationProgress()
            val result = try {
                job.await()
            } catch (e: CancellationException) {
                return@launchIO
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e)
                null
            }
            val accepted = synchronized(migratingManga) {
                if (searchRequests[current] !== request || current !in state.value.mangaIds) {
                    false
                } else {
                    migratingManga.searchResult.value = result ?: SearchResult.NotFound
                    true
                }
            }
            if (!accepted) return@launchIO
            if (result == null) {
                withUIContext { onMissingChapters() }
            }
            updateMigrationProgress()
        }
    }

    fun migrateMangas() {
        migrateMangas(replace = true)
    }

    fun copyMangas() {
        migrateMangas(replace = false)
    }

    private fun migrateMangas(replace: Boolean) {
        synchronized(migrateJobLock) {
            if (migrateJob != null) return
            val job = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                state.update { it.copy(dialog = Dialog.Progress(0f)) }
                val items = items
                items.forEachIndexed { index, manga ->
                    try {
                        ensureActive()
                        val target = manga.searchResult.value.let {
                            if (it is SearchResult.Success) {
                                it.manga
                            } else {
                                null
                            }
                        }
                        if (target != null) {
                            migrateItem(manga, target, replace)
                            removeManga(manga)
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        logcat(LogPriority.WARN, throwable = e)
                        migrationErrorChannel.send(e)
                    }
                    state.update {
                        it.copy(dialog = Dialog.Progress(((index + 1).toFloat() / items.size).coerceAtMost(1f)))
                    }
                }

                updateMigrationProgress()
            }
            migrateJob = job
            job.invokeOnCompletion {
                synchronized(migrateJobLock) {
                    if (migrateJob === job) {
                        migrateJob = null
                        state.update { it.copy(dialog = null) }
                    }
                }
            }
            job.start()
        }
    }

    fun cancelMigrate() {
        synchronized(migrateJobLock) { migrateJob?.cancel() }
    }

    private suspend fun navigateBack() {
        navigateBackChannel.send(Unit)
    }

    fun migrateNow(mangaId: Long, replace: Boolean) {
        viewModelScope.launchIO {
            val manga = items.find { it.manga.id == mangaId } ?: return@launchIO
            val target = (manga.searchResult.value as? SearchResult.Success)?.manga ?: return@launchIO
            try {
                migrateItem(manga, target, replace)
                removeManga(mangaId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e)
                migrationErrorChannel.send(e)
            }
        }
    }

    private suspend fun migrateItem(item: MigratingManga, target: Manga, replace: Boolean) {
        val session = migrationSessions.computeIfAbsent(item.manga.id) { MigrationSession() }
        try {
            migrateManga(current = item.manga, target = target, replace = replace, session = session).getOrThrow()
        } finally {
            state.update {
                val pending = session.state.value is MigrationSession.State.CleanupPending
                it.copy(
                    cleanupPendingIds = if (pending) {
                        it.cleanupPendingIds + item.manga.id
                    } else {
                        it.cleanupPendingIds - item.manga.id
                    },
                )
            }
        }
    }

    fun removeManga(mangaId: Long) {
        viewModelScope.launchIO {
            val item = items.find { it.manga.id == mangaId } ?: return@launchIO
            removeManga(item)
            item.migrationScope.cancel()
            updateMigrationProgress()
        }
    }

    private fun removeManga(item: MigratingManga) {
        synchronized(item) {
            // Invalidate responses even when a source ignores cancellation.
            searchRequests[item.manga.id] = SearchRequest()
            item.migrationScope.cancel()
            state.update { it.copy(items = it.items - item) }
        }
    }

    override fun onCleared() {
        items.forEach {
            it.migrationScope.cancel()
        }
    }

    fun showMigrateDialog(copy: Boolean) {
        state.update { state ->
            state.copy(
                dialog = Dialog.Migrate(
                    copy = copy,
                    totalCount = items.size,
                    skippedCount = items.count { it.searchResult.value == SearchResult.NotFound },
                ),
            )
        }
    }

    fun showExitDialog() {
        state.update {
            it.copy(dialog = Dialog.Exit)
        }
    }

    fun dismissDialog() {
        state.update { it.copy(dialog = null) }
    }

    data class ChapterInfo(
        val latestChapter: Double?,
        val chapterCount: Int,
    )

    sealed interface Dialog {
        data class Migrate(val copy: Boolean, val totalCount: Int, val skippedCount: Int) : Dialog
        data class Progress(@FloatRange(0.0, 1.0) val progress: Float) : Dialog
        data object Exit : Dialog
    }

    data class State(
        val items: List<MigratingManga> = listOf(),
        val finishedCount: Int = 0,
        val migrationComplete: Boolean = false,
        val dialog: Dialog? = null,
        val cleanupPendingIds: Set<Long> = emptySet(),
    ) {
        val mangaIds: List<Long> = items.map { it.manga.id }
    }
}
