package eu.kanade.tachiyomi.data.download

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.Source
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import java.io.IOException

class DownloadManagerDeletionTest {
    private val manga = Manga.create().copy(id = 1, source = 10, title = "Manga")
    private val source = mockk<Source>()
    private val sources = mockk<SourceManager> { coEvery { getOrStub(manga.source) } returns source }
    private val provider = mockk<DownloadProvider>()
    private val cache = mockk<DownloadCache>(relaxed = true)
    private val downloader = mockk<Downloader>(relaxed = true)
    private val manager = DownloadManager(
        mockk(), provider, cache, mockk(), mockk(), mockk(), sources, mockk(), downloader, mockk(),
    )

    @Test
    fun `awaited deletion waits for active writers before touching disk`() = runBlocking {
        val stopped = CompletableDeferred<Unit>()
        val writerFinished = CompletableDeferred<Unit>()
        coEvery { downloader.removeFromQueueAndAwait(manga) } coAnswers {
            stopped.complete(Unit)
            writerFinished.await()
        }
        val directory = mockk<UniFile> { every { delete() } returns true }
        coEvery { provider.findMangaDir(manga.title, source) } returns directory
        coEvery { provider.findSourceDir(source) } returns null
        val deletion = async { manager.deleteMangaAndAwait(manga) }
        withTimeout(5_000) { stopped.await() }
        assertFalse(deletion.isCompleted)
        verify(exactly = 0) { directory.delete() }
        writerFinished.complete(Unit)
        withTimeout(5_000) { deletion.await() }
        verify(exactly = 1) { directory.delete() }
        coVerify(exactly = 1) { cache.removeManga(manga) }
    }

    @Test
    fun `failed recursive delete throws and rebuilds rather than claiming cache removal`() {
        val directory = mockk<UniFile> { every { delete() } returns false }
        coEvery { provider.findMangaDir(manga.title, source) } returns directory

        assertThrows(IOException::class.java) { runBlocking { manager.deleteMangaAndAwait(manga) } }

        verify(exactly = 1) { directory.delete() }
        verify(exactly = 1) { cache.invalidateCache() }
        coVerify(exactly = 0) { cache.removeManga(any()) }
        coVerify(exactly = 1) { downloader.removeFromQueueAndAwait(manga) }
    }

    @Test
    fun `empty source delete failure is propagated after manga cache is updated`() {
        val directory = mockk<UniFile> { every { delete() } returns true }
        val sourceDirectory = mockk<UniFile> {
            every { listFiles() } returns emptyArray()
            every { delete() } returns false
        }
        coEvery { provider.findMangaDir(manga.title, source) } returns directory
        coEvery { provider.findSourceDir(source) } returns sourceDirectory

        assertThrows(IOException::class.java) { runBlocking { manager.deleteMangaAndAwait(manga) } }

        coVerify(exactly = 1) { cache.removeManga(manga) }
        coVerify(exactly = 0) { cache.removeSource(any()) }
    }

    @Test
    fun `already missing directory still clears stale manga cache`() = runBlocking {
        coEvery { provider.findMangaDir(manga.title, source) } returns null
        coEvery { provider.findSourceDir(source) } returns null
        manager.deleteMangaAndAwait(manga)
        coVerify(exactly = 1) { cache.removeManga(manga) }
    }
}
