package tachiyomi.domain.chapter.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate

interface ChapterRepository {

    suspend fun addAll(chapters: List<Chapter>): List<Chapter>

    suspend fun update(chapterUpdate: ChapterUpdate)

    suspend fun updateAll(chapterUpdates: List<ChapterUpdate>)

    /**
     * Atomically merges migration progress into the latest stored chapters: read/bookmark use OR,
     * page uses max. Ignores other input fields and missing IDs, and only updates changed fields.
     * Failures roll back the entire batch.
     */
    suspend fun mergeProgress(chapterUpdates: List<ChapterUpdate>)

    /**
     * Applies a source refresh atomically, transferring current state from removed chapters with
     * the same manga and recognized chapter number. Failures leave the previous chapters intact.
     * Replacement editions combine read/bookmark flags and memo keys, keep maximum progress/version,
     * and retain the earliest fetch date. Unknown numbers never identify a replacement or duplicate.
     * History uses the latest read date and summed duration, transferred once per removed chapter.
     * Rechecks URLs in the transaction and returns only rows actually inserted by this refresh.
     */
    suspend fun syncChapters(
        chaptersToAdd: List<Chapter>,
        chapterIdsToDelete: List<Long>,
        chapterUpdates: List<ChapterUpdate>,
        markDuplicateAsRead: Boolean = false,
    ): List<Chapter>

    suspend fun removeChaptersWithIds(chapterIds: List<Long>)

    suspend fun getChapterByMangaId(mangaId: Long, applyScanlatorFilter: Boolean = false): List<Chapter>

    suspend fun getScanlatorsByMangaId(mangaId: Long): List<String>

    fun getScanlatorsByMangaIdAsFlow(mangaId: Long): Flow<List<String>>

    suspend fun getBookmarkedChaptersByMangaId(mangaId: Long): List<Chapter>

    suspend fun getChapterById(id: Long): Chapter?

    suspend fun getChapterByMangaIdAsFlow(mangaId: Long, applyScanlatorFilter: Boolean = false): Flow<List<Chapter>>

    suspend fun getChapterByUrlAndMangaId(url: String, mangaId: Long): Chapter?
}
