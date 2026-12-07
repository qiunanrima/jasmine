package eu.kanade.domain.track.interactor

import android.content.Context
import dev.zacsweers.metro.Inject
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.domain.track.service.DelayedTrackingUpdateJob
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import logcat.LogPriority
import tachiyomi.core.common.util.lang.withNonCancellableContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack

@Inject
class TrackChapter(
    private val getTracks: GetTracks,
    private val trackerManager: TrackerManager,
    private val insertTrack: InsertTrack,
    private val delayedTrackingStore: DelayedTrackingStore,
) {

    suspend fun await(
        context: Context,
        mangaId: Long,
        chapterNumber: Double,
        setupJobOnFailure: Boolean = true,
        queuedItem: DelayedTrackingStore.DelayedTrackingItem? = null,
    ) {
        withNonCancellableContext {
            val tracks = getTracks.await(mangaId)
            if (tracks.isEmpty()) return@withNonCancellableContext

            tracks.mapNotNull { track ->
                if (queuedItem != null && !queuedItem.matches(track)) return@mapNotNull null
                val service = trackerManager.get(track.trackerId)
                if (chapterNumber <= track.lastChapterRead) {
                    delayedTrackingStore.remove(track, track.lastChapterRead)
                    return@mapNotNull null
                }
                if (service == null || !service.isLoggedIn) {
                    return@mapNotNull null
                }

                async {
                    runCatching {
                        try {
                            val refreshedTrack = service.refresh(track.toDbTrack())
                                .toDomainTrack(idRequired = true)!!
                            var updatedTrack = refreshedTrack.copy(
                                lastChapterRead = maxOf(refreshedTrack.lastChapterRead, chapterNumber),
                            )
                            if (updatedTrack.lastChapterRead > refreshedTrack.lastChapterRead) {
                                updatedTrack =
                                    service.update(updatedTrack.toDbTrack(), true).toDomainTrack(updatedTrack)
                            }
                            if (insertTrack.awaitIfTargetUnchanged(track, updatedTrack)) {
                                delayedTrackingStore.remove(track, updatedTrack.lastChapterRead)
                            }
                        } catch (e: Exception) {
                            delayedTrackingStore.add(track, chapterNumber)
                            if (setupJobOnFailure) {
                                DelayedTrackingUpdateJob.setupTask(context)
                            }
                            throw e
                        }
                    }
                }
            }
                .awaitAll()
                .mapNotNull { it.exceptionOrNull() }
                .forEach { logcat(LogPriority.WARN, it) }
        }
    }
}
