package tachiyomi.data.chapter

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import logcat.LogPriority
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ChapterRepositoryImpl(
    private val database: Database,
) : ChapterRepository {

    override suspend fun addAll(chapters: List<Chapter>): List<Chapter> {
        return try {
            database.transactionWithResult {
                insertChapters(chapters)
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyList()
        }
    }

    private suspend fun insertChapters(chapters: List<Chapter>): List<Chapter> = chapters.map { chapter ->
        val chapterId = database.chaptersQueries.insertReturningId(
            chapter.mangaId,
            chapter.url,
            chapter.name,
            chapter.scanlator,
            chapter.read,
            chapter.bookmark,
            chapter.lastPageRead,
            chapter.chapterNumber,
            chapter.sourceOrder,
            chapter.dateFetch,
            chapter.dateUpload,
            chapter.version,
            chapter.memo,
        ).awaitAsOne()
        chapter.copy(id = chapterId)
    }

    override suspend fun syncChapters(
        chaptersToAdd: List<Chapter>,
        chapterIdsToDelete: List<Long>,
        chapterUpdates: List<ChapterUpdate>,
        markDuplicateAsRead: Boolean,
    ): List<Chapter> = database.transactionWithResult {
        // Read state after acquiring the transaction, rather than using the source fetch's snapshot.
        val currentChapters = chaptersToAdd.map { it.mangaId }.distinct()
            .flatMap { getChapterByMangaId(it, applyScanlatorFilter = false) }
        val deletedIds = chapterIdsToDelete.toHashSet()
        val replacements = currentChapters
            .filter { it.id in deletedIds && it.isRecognizedNumber }
            .groupBy { it.mangaId to it.chapterNumber }
        val readNumbers = currentChapters
            .filter { it.read && it.isRecognizedNumber }
            .mapTo(mutableSetOf()) { it.mangaId to it.chapterNumber }
        val mergedChapters = chaptersToAdd.map { chapter ->
            if (!chapter.isRecognizedNumber) return@map chapter
            val key = chapter.mangaId to chapter.chapterNumber
            val previous = replacements[key]
            if (previous.isNullOrEmpty()) {
                return@map if (markDuplicateAsRead && key in readNumbers) chapter.copy(read = true) else chapter
            }

            val memo = chapter.memo.toMutableMap()
            // Preserve all old memo keys; the most recently modified chapter wins conflicts.
            previous.sortedWith(compareBy<Chapter> { it.lastModifiedAt }.thenBy { it.id })
                .forEach { memo.putAll(it.memo) }
            chapter.copy(
                read = previous.any { it.read },
                bookmark = previous.any { it.bookmark },
                lastPageRead = previous.maxOf { it.lastPageRead },
                version = maxOf(chapter.version, previous.maxOf { it.version }),
                memo = JsonObject(memo),
                dateFetch = previous.minOf { it.dateFetch },
            )
        }
        if (chapterIdsToDelete.isNotEmpty()) {
            database.chaptersQueries.removeChaptersWithIds(chapterIdsToDelete)
        }
        val added = insertChapters(mergedChapters)
        partialUpdate(*chapterUpdates.toTypedArray())
        added
    }

    override suspend fun update(chapterUpdate: ChapterUpdate) {
        partialUpdate(chapterUpdate)
    }

    override suspend fun updateAll(chapterUpdates: List<ChapterUpdate>) {
        partialUpdate(*chapterUpdates.toTypedArray())
    }

    private suspend fun partialUpdate(vararg chapterUpdates: ChapterUpdate) {
        database.transaction {
            chapterUpdates.forEach { chapterUpdate ->
                database.chaptersQueries.update(
                    mangaId = chapterUpdate.mangaId,
                    url = chapterUpdate.url,
                    name = chapterUpdate.name,
                    scanlator = chapterUpdate.scanlator,
                    clearScanlator = chapterUpdate.clearScanlator,
                    read = chapterUpdate.read,
                    bookmark = chapterUpdate.bookmark,
                    lastPageRead = chapterUpdate.lastPageRead,
                    chapterNumber = chapterUpdate.chapterNumber,
                    sourceOrder = chapterUpdate.sourceOrder,
                    dateFetch = chapterUpdate.dateFetch,
                    dateUpload = chapterUpdate.dateUpload,
                    chapterId = chapterUpdate.id,
                    version = chapterUpdate.version,
                    isSyncing = 0,
                    memo = chapterUpdate.memo,
                )
            }
        }
    }

    override suspend fun removeChaptersWithIds(chapterIds: List<Long>) {
        try {
            database.chaptersQueries.removeChaptersWithIds(chapterIds)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }

    override suspend fun getChapterByMangaId(mangaId: Long, applyScanlatorFilter: Boolean): List<Chapter> {
        return database.chaptersQueries
            .getChaptersByMangaId(mangaId, applyScanlatorFilter.toLong(), ::mapChapter)
            .awaitAsList()
    }

    override suspend fun getScanlatorsByMangaId(mangaId: Long): List<String> {
        return database.chaptersQueries
            .getScanlatorsByMangaId(mangaId) { it.orEmpty() }
            .awaitAsList()
    }

    override fun getScanlatorsByMangaIdAsFlow(mangaId: Long): Flow<List<String>> {
        return database.chaptersQueries
            .getScanlatorsByMangaId(mangaId) { it.orEmpty() }
            .subscribeToList()
    }

    override suspend fun getBookmarkedChaptersByMangaId(mangaId: Long): List<Chapter> {
        return database.chaptersQueries
            .getBookmarkedChaptersByMangaId(mangaId, ::mapChapter)
            .awaitAsList()
    }

    override suspend fun getChapterById(id: Long): Chapter? {
        return database.chaptersQueries
            .getChapterById(id, ::mapChapter)
            .awaitAsOneOrNull()
    }

    override suspend fun getChapterByMangaIdAsFlow(mangaId: Long, applyScanlatorFilter: Boolean): Flow<List<Chapter>> {
        return database.chaptersQueries
            .getChaptersByMangaId(mangaId, applyScanlatorFilter.toLong(), ::mapChapter)
            .subscribeToList()
    }

    override suspend fun getChapterByUrlAndMangaId(url: String, mangaId: Long): Chapter? {
        return database.chaptersQueries
            .getChapterByUrlAndMangaId(url, mangaId, ::mapChapter)
            .awaitAsOneOrNull()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun mapChapter(
        id: Long,
        mangaId: Long,
        url: String,
        name: String,
        scanlator: String?,
        read: Boolean,
        bookmark: Boolean,
        lastPageRead: Long,
        chapterNumber: Double,
        sourceOrder: Long,
        dateFetch: Long,
        dateUpload: Long,
        lastModifiedAt: Long,
        version: Long,
        isSyncing: Long,
        memo: JsonObject,
    ): Chapter = Chapter(
        id = id,
        mangaId = mangaId,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead,
        dateFetch = dateFetch,
        sourceOrder = sourceOrder,
        url = url,
        name = name,
        dateUpload = dateUpload,
        chapterNumber = chapterNumber,
        scanlator = scanlator,
        lastModifiedAt = lastModifiedAt,
        version = version,
        memo = memo,
    )
}
