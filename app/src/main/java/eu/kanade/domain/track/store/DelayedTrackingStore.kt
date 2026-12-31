package eu.kanade.domain.track.store

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.model.TrackDate

@Inject
@SingleIn(AppScope::class)
class DelayedTrackingStore(context: Context) {

    /**
     * Preference file where queued tracking updates are stored.
     */
    private val preferences by lazy { context.getSharedPreferences("tracking_queue", Context.MODE_PRIVATE) }

    @Synchronized
    fun add(track: Track, lastChapterRead: Double, readDate: TrackDate? = null) {
        val previous = getItems().find { it.trackId == track.id && it.matches(track) }
        if (previous == null || lastChapterRead > previous.lastChapterRead) {
            logcat(LogPriority.DEBUG) { "Queuing track item: ${track.id}, last chapter read: $lastChapterRead" }
            val item = DelayedTrackingItem(
                track.id,
                track.mangaId,
                track.trackerId,
                track.remoteId,
                track.libraryId,
                track.remoteUrl,
                lastChapterRead,
                firstReadDate = previous?.firstReadDate ?: readDate,
                lastReadDate = readDate,
            )
            preferences.edit {
                putString(item.preferenceKey(), Json.encodeToString(item))
            }
        }
    }

    @Synchronized
    fun remove(item: DelayedTrackingItem) {
        if (item !in getItems()) return
        preferences.edit {
            remove(item.preferenceKey())
        }
    }

    @Synchronized
    fun remove(track: Track, lastChapterRead: Double) {
        getItems().find {
            it.matches(track) && it.lastChapterRead <= lastChapterRead
        }?.let(::remove)
    }

    @Synchronized
    fun getItems(): List<DelayedTrackingItem> {
        return preferences.all.mapNotNull { (key, value) ->
            // Legacy float entries have no remote identity and cannot safely be replayed after rebinding.
            val item = (value as? String)?.let {
                runCatching { Json.decodeFromString<DelayedTrackingItem>(it) }.getOrNull()
            }
            if (item == null) preferences.edit { remove(key) }
            item
        }
    }

    @Serializable
    data class DelayedTrackingItem(
        val trackId: Long,
        val mangaId: Long,
        val trackerId: Long,
        val remoteId: Long,
        val libraryId: Long?,
        val remoteUrl: String,
        val lastChapterRead: Double,
        val firstReadDate: TrackDate? = null,
        val lastReadDate: TrackDate? = null,
    ) {
        fun preferenceKey(): String = "$trackId:$mangaId:$trackerId:$remoteId:$libraryId:$remoteUrl"

        fun matches(track: Track): Boolean = trackId == track.id && mangaId == track.mangaId &&
            trackerId == track.trackerId && remoteId == track.remoteId && libraryId == track.libraryId &&
            remoteUrl == track.remoteUrl
    }
}
