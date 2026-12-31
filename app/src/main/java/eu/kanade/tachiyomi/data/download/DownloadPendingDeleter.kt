package eu.kanade.tachiyomi.data.download

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga

/**
 * Class used to keep a list of chapters for future deletion.
 *
 * @param context the application context.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadPendingDeleter(
    context: Context,
    private val json: Json,
    private val chapterRepository: ChapterRepository,
) {

    /**
     * Preferences used to store the list of chapters to delete.
     */
    private val preferences by lazy { context.getSharedPreferences("chapters_to_delete", Context.MODE_PRIVATE) }

    /**
     * Last added chapter, used to avoid decoding from the preference too often.
     */
    private var lastAddedEntry: Entry? = null
    private val drainMutex = Mutex()

    /**
     * Adds a list of chapters for future deletion.
     *
     * @param chapters the chapters to be deleted.
     * @param manga the manga of the chapters.
     */
    @Synchronized
    fun addChapters(chapters: List<Chapter>, manga: Manga) {
        val lastEntry = lastAddedEntry

        val newEntry = if (lastEntry != null && lastEntry.manga.id == manga.id) {
            // Append new chapters
            val newChapters = lastEntry.chapters.addUniqueById(chapters)

            // If no chapters were added, do nothing
            if (newChapters.size == lastEntry.chapters.size) return

            // Last entry matches the manga, reuse it to avoid decoding json from preferences
            lastEntry.copy(chapters = newChapters)
        } else {
            val existingEntry = preferences.getString(manga.id.toString(), null)
            if (existingEntry != null) {
                // Existing entry found on preferences, decode json and add the new chapter
                val savedEntry = json.decodeFromString<Entry>(existingEntry)

                // Append new chapters
                val newChapters = savedEntry.chapters.addUniqueById(chapters)

                // If no chapters were added, do nothing
                if (newChapters.size == savedEntry.chapters.size) return

                savedEntry.copy(chapters = newChapters)
            } else {
                // No entry has been found yet, create a new one
                Entry(chapters.map { it.toEntry() }, manga.toEntry())
            }
        }

        // Save current state
        val json = json.encodeToString(newEntry)
        preferences.edit {
            putString(newEntry.manga.id.toString(), json)
        }
        lastAddedEntry = newEntry
    }

    /**
     * Returns the list of chapters to be deleted grouped by its manga.
     *
     * Refresh chapter state before deletion so bookmark and read protections use current values.
     */
    suspend fun getPendingChapters(): Map<Manga, List<Chapter>> = drainMutex.withLock {
        val entries = snapshotEntries()
        try {
            val resolved = entries.associate { (chapters, manga) ->
                manga.toModel() to chapters.mapNotNull { entry ->
                    chapterRepository.getChapterById(entry.id)?.takeIf { it.mangaId == manga.id }
                }
            }
            currentCoroutineContext().ensureActive()
            acknowledgeEntries(entries)
            resolved
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Leave the persisted snapshot available for the next reader exit.
            logcat(LogPriority.ERROR, e)
            emptyMap()
        }
    }

    @Synchronized
    private fun snapshotEntries(): List<Entry> = decodeAll()

    @Synchronized
    private fun acknowledgeEntries(entries: List<Entry>) {
        val acknowledged = entries.associate { it.manga.id to it.chapters.map(ChapterEntry::id).toSet() }
        val remaining = decodeAll().mapNotNull { entry ->
            val ids = acknowledged[entry.manga.id].orEmpty()
            entry.copy(chapters = entry.chapters.filterNot { it.id in ids }).takeIf { it.chapters.isNotEmpty() }
        }
        preferences.edit {
            clear()
            remaining.forEach { putString(it.manga.id.toString(), json.encodeToString(it)) }
        }
        lastAddedEntry = null
    }

    /**
     * Decodes all the chapters from preferences.
     */
    private fun decodeAll(): List<Entry> {
        return preferences.all.values.mapNotNull { rawEntry ->
            try {
                (rawEntry as? String)?.let { json.decodeFromString<Entry>(it) }
            } catch (e: Exception) {
                null
            }
        }
    }

    /**
     * Returns a copy of chapter entries ensuring no duplicates by chapter id.
     */
    private fun List<ChapterEntry>.addUniqueById(chapters: List<Chapter>): List<ChapterEntry> {
        val newList = toMutableList()
        for (chapter in chapters) {
            if (none { it.id == chapter.id }) {
                newList.add(chapter.toEntry())
            }
        }
        return newList
    }

    /**
     * Returns a manga entry from a manga model.
     */
    private fun Manga.toEntry() = MangaEntry(id, url, title, source)

    /**
     * Returns a chapter entry from a chapter model.
     */
    private fun Chapter.toEntry() = ChapterEntry(id, url, name, scanlator)

    /**
     * Returns a manga model from a manga entry.
     */
    private fun MangaEntry.toModel() = Manga.create().copy(
        url = url,
        title = title,
        source = source,
        id = id,
    )

    /**
     * Class used to save an entry of chapters with their manga into preferences.
     */
    @Serializable
    private data class Entry(
        val chapters: List<ChapterEntry>,
        val manga: MangaEntry,
    )

    /**
     * Class used to save an entry for a chapter into preferences.
     */
    @Serializable
    private data class ChapterEntry(
        val id: Long,
        val url: String,
        val name: String,
        val scanlator: String? = null,
    )

    /**
     * Class used to save an entry for a manga into preferences.
     */
    @Serializable
    private data class MangaEntry(
        val id: Long,
        val url: String,
        val title: String,
        val source: Long,
    )
}
