package tachiyomi.domain.history.interactor

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga

class GetNextChaptersTest {
    private val getChapters = mockk<GetChaptersByMangaId>()
    private val getManga = mockk<GetManga>()
    private val interactor = GetNextChapters(getChapters, getManga, mockk())

    @Test
    fun `filtered current chapter does not discard the only remaining candidate`() = runTest {
        val remaining = Chapter.create().copy(id = 2, sourceOrder = 0)
        coEvery { getManga.await(1) } returns Manga.create().copy(id = 1)
        coEvery { getChapters.await(1, false) } returns listOf(remaining)
        coEvery { getChapters.await(1, true) } returns listOf(remaining)

        assertEquals(listOf(remaining), interactor.await(1, fromChapterId = 99, onlyUnread = false))
    }

    @Test
    fun `read current chapter is skipped while unfinished current chapter is retained`() = runTest {
        val first = Chapter.create().copy(id = 1, sourceOrder = 1)
        val second = Chapter.create().copy(id = 2, sourceOrder = 0)
        coEvery { getManga.await(1) } returns Manga.create().copy(id = 1)
        coEvery { getChapters.await(1, false) } returns listOf(first, second)
        coEvery { getChapters.await(1, true) } returns listOf(first, second)
        assertEquals(listOf(first, second), interactor.await(1, fromChapterId = 1, onlyUnread = false))

        coEvery { getChapters.await(1, true) } returns listOf(first.copy(read = true), second)
        coEvery { getChapters.await(1, false) } returns listOf(first.copy(read = true), second)
        assertEquals(listOf(second), interactor.await(1, fromChapterId = 1, onlyUnread = false))
    }

    @Test
    fun `excluded current chapter retains its position after earlier visible chapters`() = runTest {
        val earlier = Chapter.create().copy(id = 1, sourceOrder = 2, read = true)
        val current = Chapter.create().copy(id = 2, sourceOrder = 1, read = true, scanlators = listOf("Hidden"))
        val later = Chapter.create().copy(id = 3, sourceOrder = 0)
        coEvery { getManga.await(1) } returns Manga.create().copy(id = 1)
        coEvery { getChapters.await(1, false) } returns listOf(earlier, current, later)
        coEvery { getChapters.await(1, true) } returns listOf(earlier, later)

        assertEquals(listOf(later), interactor.await(1, fromChapterId = current.id, onlyUnread = false))
    }

    @Test
    fun `unread filtering does not move the cursor back to an earlier unfinished chapter`() = runTest {
        val earlier = Chapter.create().copy(id = 1, sourceOrder = 2)
        val current = Chapter.create().copy(id = 2, sourceOrder = 1, read = true)
        val later = Chapter.create().copy(id = 3, sourceOrder = 0)
        coEvery { getManga.await(1) } returns Manga.create().copy(id = 1)
        coEvery { getChapters.await(1, false) } returns listOf(earlier, current, later)
        coEvery { getChapters.await(1, true) } returns listOf(earlier, current, later)

        assertEquals(listOf(later), interactor.await(1, fromChapterId = current.id))
    }

    @Test
    fun `excluded final chapter has no next candidate`() = runTest {
        val earlier = Chapter.create().copy(id = 1, sourceOrder = 1)
        val current = Chapter.create().copy(id = 2, sourceOrder = 0)
        coEvery { getManga.await(1) } returns Manga.create().copy(id = 1)
        coEvery { getChapters.await(1, false) } returns listOf(earlier, current)
        coEvery { getChapters.await(1, true) } returns listOf(earlier)

        assertEquals(emptyList<Chapter>(), interactor.await(1, fromChapterId = current.id, onlyUnread = false))
    }
}
