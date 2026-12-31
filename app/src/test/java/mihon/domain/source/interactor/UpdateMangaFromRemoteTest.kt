package mihon.domain.source.interactor

import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager

class UpdateMangaFromRemoteTest {
    private val sources = mockk<SourceManager>()
    private val chapters = mockk<ChapterRepository>()
    private val mangas = mockk<MangaRepository>()
    private val sync = mockk<SyncChaptersWithSource>()
    private val covers = mockk<CoverCache>()
    private val preferences = mockk<LibraryPreferences>()
    private val downloads = mockk<DownloadManager>()
    private val source = mockk<Source>()
    private val manga = Manga.create().copy(id = 1, source = 20, title = "Original")
    private val update = UpdateMangaFromRemote(sources, chapters, mangas, sync, covers, preferences, downloads)

    @Test
    fun `real remote interactor propagates false metadata write before syncing chapters`() = runBlocking {
        coEvery { chapters.getChapterByMangaId(manga.id, false) } returns emptyList()
        coEvery { source.getMangaUpdate(any(), any(), any(), any()) } returns SMangaUpdate(
            SManga.create().apply { title = "Remote" },
            emptyList(),
        )
        every { source.language } returns "en"
        coEvery { mangas.updateRemote(any()) } returns false

        assertTrue(update(source, manga, updateChapters = true).isFailure)
        coVerify(exactly = 1) { val _ = mangas.updateRemote(any()) }
        coVerify(exactly = 0) { val _ = sync.await(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { val _ = mangas.getMangaById(any()) }
    }

    @Test
    fun `remote interactor does not wrap cancellation in a failure result`() = runBlocking {
        coEvery { chapters.getChapterByMangaId(manga.id, false) } throws CancellationException("cancel")
        var cancelled = false
        try {
            val _ = update(source, manga, updateChapters = true)
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }
}
