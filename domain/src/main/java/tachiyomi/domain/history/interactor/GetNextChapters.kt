package tachiyomi.domain.history.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.interactor.GetManga
import kotlin.math.max

@Inject
class GetNextChapters(
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getManga: GetManga,
    private val historyRepository: HistoryRepository,
) {

    suspend fun await(onlyUnread: Boolean = true): List<Chapter> {
        val history = historyRepository.getLastHistory() ?: return emptyList()
        return await(history.mangaId, history.chapterId, onlyUnread)
    }

    suspend fun await(mangaId: Long, onlyUnread: Boolean = true): List<Chapter> {
        val manga = getManga.await(mangaId) ?: return emptyList()
        val chapters = getChaptersByMangaId.await(mangaId, applyScanlatorFilter = true)
            .sortedWith(getChapterSort(manga, sortDescending = false))

        return if (onlyUnread) {
            chapters.filterNot { it.read }
        } else {
            chapters
        }
    }

    suspend fun await(
        mangaId: Long,
        fromChapterId: Long,
        onlyUnread: Boolean = true,
    ): List<Chapter> {
        val manga = getManga.await(mangaId) ?: return emptyList()
        // Locate the cursor before either scanlator or read-state filtering can hide it.
        val chapters = getChaptersByMangaId.await(mangaId, applyScanlatorFilter = false)
            .sortedWith(getChapterSort(manga, sortDescending = false))
        val visibleIds = getChaptersByMangaId.await(mangaId, applyScanlatorFilter = true)
            .mapTo(mutableSetOf()) { it.id }
        val currChapterIndex = chapters.indexOfFirst { it.id == fromChapterId }
        return chapters.subList(max(0, currChapterIndex), chapters.size).filter { chapter ->
            chapter.id in visibleIds &&
                (!onlyUnread || !chapter.read) &&
                (chapter.id != fromChapterId || !chapter.read)
        }
    }
}
