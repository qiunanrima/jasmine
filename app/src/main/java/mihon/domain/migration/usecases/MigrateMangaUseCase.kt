package mihon.domain.migration.usecases

import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.repository.TrackRepository
import kotlin.time.Clock

@Inject
class MigrateMangaUseCase(
    private val sourcePreferences: SourcePreferences,
    private val trackerManager: TrackerManager,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val updateManga: UpdateManga,
    private val chapterRepository: ChapterRepository,
    private val getCategories: GetCategories,
    private val mangaRepository: MangaRepository,
    private val trackRepository: TrackRepository,
    private val coverCache: CoverCache,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
) {
    suspend operator fun invoke(
        current: Manga,
        target: Manga,
        replace: Boolean,
        session: MigrationSession = MigrationSession(),
    ): Result<Unit> = session.mutex.withLock {
        try {
            when (val stage = session.state.value) {
                is MigrationSession.State.CleanupPending -> return@withLock cleanup(session, stage.manga)
                MigrationSession.State.Complete -> return@withLock Result.success(Unit)
                MigrationSession.State.NotStarted -> Unit
            }
            require(current.id != target.id) { "Migration target must differ from the original manga" }
            val targetSource = checkNotNull(sourceManager.get(target.source)) { "Migration source is unavailable" }
            val flags = sourcePreferences.migrationFlags.get()
            updateMangaFromRemote(target, fetchChapters = true).getOrThrow()
            currentCoroutineContext().ensureActive()

            // Update chapters read, bookmark and dateFetch
            if (MigrationFlag.CHAPTER in flags) {
                val prevMangaChapters = chapterRepository.getChapterByMangaId(current.id)
                val mangaChapters = chapterRepository.getChapterByMangaId(target.id)

                val maxChapterRead = prevMangaChapters
                    .filter { it.read }
                    .maxOfOrNull { it.chapterNumber }

                val fetchDateUpdates = mutableListOf<ChapterUpdate>()
                val progressUpdates = mangaChapters.mapNotNull { chapter ->
                    if (!chapter.isRecognizedNumber) return@mapNotNull null
                    val previous = prevMangaChapters
                        .find { it.isRecognizedNumber && it.chapterNumber == chapter.chapterNumber }
                    if (previous != null && previous.dateFetch != chapter.dateFetch) {
                        fetchDateUpdates += ChapterUpdate(id = chapter.id, dateFetch = previous.dateFetch)
                    }
                    val markRead = maxChapterRead != null && chapter.chapterNumber <= maxChapterRead
                    if (previous?.bookmark != true && !markRead) return@mapNotNull null

                    // Positive flags merge with current database state. Never write a target
                    // snapshot's page, memo, version or false flags over a concurrent reader edit.
                    ChapterUpdate(
                        id = chapter.id,
                        bookmark = true.takeIf { previous?.bookmark == true },
                        read = true.takeIf { markRead },
                    )
                }
                // Progress is combined with the latest target inside the repository transaction.
                chapterRepository.mergeProgress(progressUpdates)
                if (fetchDateUpdates.isNotEmpty()) chapterRepository.updateAll(fetchDateUpdates)
            }

            // Update categories
            if (MigrationFlag.CATEGORY in flags) {
                val categoryIds = getCategories.await(current.id).map { it.id }
                mangaRepository.setMangaCategories(target.id, categoryIds)
            }

            // Update track
            trackRepository.getTracksByMangaId(current.id).mapNotNull { track ->
                val updatedTrack = track.copy(mangaId = target.id)

                // Tracker identity survives a missing/StubSource; source matching does not.
                val service = trackerManager.get(track.trackerId) as? EnhancedTracker

                if (service != null) {
                    if (service.accept(targetSource)) {
                        service.migrateTrack(updatedTrack, target, targetSource)
                    } else {
                        null
                    }
                } else {
                    updatedTrack
                }
            }
                .takeIf { it.isNotEmpty() }
                ?.let { trackRepository.insertAll(it) }

            // Update custom cover (recheck if custom cover exists)
            if (MigrationFlag.CUSTOM_COVER in flags && current.hasCustomCover(coverCache)) {
                coverCache.getCustomCoverFile(current.id).inputStream().use {
                    coverCache.setCustomCoverToCache(target, it)
                }
            }

            val currentMangaUpdate = MangaUpdate(
                id = current.id,
                favorite = false,
                dateAdded = 0,
            )
                .takeIf { replace }
            val targetMangaUpdate = MangaUpdate(
                id = target.id,
                favorite = true,
                chapterFlags = current.chapterFlags,
                viewerFlags = current.viewerFlags,
                dateAdded = if (replace) current.dateAdded else Clock.System.now().toEpochMilliseconds(),
                notes = if (MigrationFlag.NOTES in flags) current.notes else null,
            )

            // Commit both library entries together, after all target data is prepared.
            currentCoroutineContext().ensureActive()
            // Record the commit before cancellation can return control to the UI. A retry of this
            // session must never migrate chapter progress or switch favorites a second time.
            withContext(NonCancellable) {
                check(updateManga.awaitAll(listOfNotNull(targetMangaUpdate, currentMangaUpdate))) {
                    "Failed to commit manga migration"
                }
                session.setState(
                    if (MigrationFlag.REMOVE_DOWNLOAD in flags) {
                        MigrationSession.State.CleanupPending(current)
                    } else {
                        MigrationSession.State.Complete
                    },
                )
            }

            currentCoroutineContext().ensureActive()
            if (session.state.value is MigrationSession.State.CleanupPending) {
                return@withLock cleanup(session, current)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(e)
        }
    }

    private suspend fun cleanup(session: MigrationSession, manga: Manga): Result<Unit> {
        return try {
            downloadManager.deleteMangaAndAwait(manga)
            session.setState(MigrationSession.State.Complete)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(MigrationCleanupException(e))
        }
    }
}

/** Owned by one UI task for one original manga. This state does not survive process death. */
class MigrationSession {
    internal val mutex = Mutex()
    private val mutableState = MutableStateFlow<State>(State.NotStarted)
    val state = mutableState.asStateFlow()

    internal fun setState(state: State) {
        mutableState.value = state
    }

    sealed interface State {
        data object NotStarted : State
        data class CleanupPending(val manga: Manga) : State
        data object Complete : State
    }
}

class MigrationCleanupException(cause: Exception) : Exception(
    "Migration completed, but original downloads could not be removed. Retry to remove downloads only.",
    cause,
)
