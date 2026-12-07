package eu.kanade.tachiyomi.data.download

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga

class DownloadReadProtectionTest {
    private val manga = Manga.create().copy(id = 10)
    private val chapter = Chapter.create().copy(id = 20, mangaId = manga.id, read = true)
    private val categories = mockk<GetCategories>()
    private val preferences = mockk<DownloadPreferences> {
        every { removeExcludeCategories.get() } returns setOf("3")
        every { removeBookmarkedChapters.get() } returns false
    }
    private val pending = mockk<DownloadPendingDeleter>(relaxed = true)
    private val manager = DownloadManager(
        mockk(), mockk(), mockk(), categories, mockk(), mockk(), mockk(), preferences, mockk(), pending,
    )

    @Test
    fun `read copies are protected in excluded categories`() = runTest {
        coEvery { categories.await(manga.id) } returns listOf(Category(3, "Keep", 0, 0))

        manager.enqueueChaptersToDelete(listOf(chapter), manga)

        coVerify { pending.addChapters(emptyList(), manga) }
    }

    @Test
    fun `bookmarks remain protected outside excluded categories`() = runTest {
        coEvery { categories.await(manga.id) } returns emptyList()
        val bookmarked = chapter.copy(id = 21, bookmark = true)

        manager.enqueueChaptersToDelete(listOf(chapter, bookmarked), manga)

        coVerify { pending.addChapters(listOf(chapter), manga) }
    }

    @Test
    fun `uncategorized exclusion protects read chapters`() = runTest {
        every { preferences.removeExcludeCategories.get() } returns setOf("0")
        coEvery { categories.await(manga.id) } returns emptyList()

        manager.enqueueChaptersToDelete(listOf(chapter), manga)

        coVerify { pending.addChapters(emptyList(), manga) }
    }
}
