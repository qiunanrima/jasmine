package eu.kanade.tachiyomi.data.download

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.storage.DiskUtil
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import java.io.IOException

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DownloaderLifecycleTest {
    private lateinit var downloader: Downloader
    private val preferences = mockk<DownloadPreferences>(relaxed = true)

    // Kotlin's default-argument bridge reads this dependency before invoking the mocked method.
    private val libraryPreferences = mockk<LibraryPreferences>(relaxed = true)
    private val provider = spyk(DownloadProvider(mockk(), mockk(), libraryPreferences))
    private val source = mockk<HttpSource>()
    private val manga = Manga.create().copy(id = 1, source = 10)
    private val chapter = Chapter.create().copy(id = 2, mangaId = 1)

    @BeforeEach
    fun setUp() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val store = mockk<DownloadStore>(relaxed = true)
        coEvery { store.restore() } returns emptyList()
        downloader = Downloader(
            CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default),
            mockk(), provider, mockk(), mockk(), mockk(), preferences, mockk(), mockk(), mockk(),
            store, mockk(relaxed = true),
        )
        every { preferences.parallelSourceLimit.changes() } returns flow { kotlinx.coroutines.awaitCancellation() }
        downloader.updateQueue { listOf(Download(source, manga, chapter)) }
    }

    @AfterEach
    fun tearDown() {
        (downloader.field("scope") as CoroutineScope).cancel()
        Dispatchers.resetMain()
        unmockkObject(DiskUtil)
    }

    @Test
    fun `replacement owner survives old observer cleanup and late network warning`() = runBlocking {
        // Exercise the actual downloader lifecycle; suspend scheduling downloads while testing ownership.
        val old = downloader.startForWorker()!!
        val running = downloader.field("downloaderJob") as Job
        val observing = CompletableDeferred<Unit>()
        val releaseCleanup = CompletableDeferred<Unit>()
        val cleaningUp = CompletableDeferred<Unit>()
        val observer = async {
            try {
                awaitDownloadCompletion(
                    flow {
                        observing.complete(Unit)
                        try {
                            kotlinx.coroutines.awaitCancellation()
                        } finally {
                            cleaningUp.complete(Unit)
                            withContext(NonCancellable) { releaseCleanup.await() }
                        }
                    },
                ) { downloader.isRunning(old) }
            } finally {
                downloader.stop(old)
            }
        }
        observing.await()
        observer.cancel()
        cleaningUp.await()
        val replacement = downloader.startForWorker()!!
        downloader.stop(old, "late network loss")
        assertTrue(downloader.isRunning(replacement))
        releaseCleanup.complete(Unit)
        withTimeout(5_000) { observer.join() }
        assertTrue(downloader.isRunning(replacement))
        downloader.stop(replacement)
        assertFalse(running.isActive)
    }

    @Test
    fun `cancelled worker cannot acquire ownership`() = runBlocking {
        val owner = downloader.startForWorker()!!
        assertTrue(downloader.startForWorker { false } == null)
        assertTrue(downloader.isRunning(owner))
        downloader.stop(owner)
    }

    @Test
    fun `awaited manga deletion joins real cancelled chapter writer before deleting files`() = runBlocking {
        mockkObject(DiskUtil)
        every { DiskUtil.getAvailableStorageSpace(any<UniFile>()) } returns Long.MAX_VALUE
        every { preferences.parallelPageLimit.get() } returns 1
        every { preferences.parallelSourceLimit.changes() } returns flowOf(1)
        val directory = mockk<UniFile>(relaxed = true) {
            every { createDirectory(any()) } returns mockk(relaxed = true)
            every { delete() } returns true
        }
        coEvery { provider.getMangaDir(manga.title, source) } returns Result.success(directory)
        every { libraryPreferences.disallowNonAsciiFilenames.get() } returns false
        every { libraryPreferences.enableChapterNameHash.get() } returns false
        every { provider.getChapterDirName(any(), any(), any(), any(), any()) } returns "chapter"
        every { directory.findFile(any()) } returns null
        coEvery { provider.findMangaDir(manga.title, source) } returns directory
        coEvery { provider.findSourceDir(source) } returns null
        val entered = CompletableDeferred<Unit>()
        val cleaningUp = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { source.getPageList(any()) } coAnswers {
            entered.complete(Unit)
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                cleaningUp.complete(Unit)
                withContext(NonCancellable) { release.await() }
            }
        }
        val sources = mockk<SourceManager> { coEvery { getOrStub(manga.source) } returns source }
        val manager = DownloadManager(
            mockk(), provider, mockk(relaxed = true), mockk(), mockk(), mockk(), sources,
            preferences, downloader, mockk(),
        )
        assertTrue(downloader.startForWorker() != null)
        withTimeout(5_000) { entered.await() }
        val deletion = async { manager.deleteMangaAndAwait(manga) }
        try {
            withTimeout(5_000) { cleaningUp.await() }
            assertFalse(deletion.isCompleted)
            verify(exactly = 0) { directory.delete() }
            downloader.updateQueue { listOf(Download(source, manga, chapter)) }
            assertTrue(downloader.queueState.value.isEmpty())
        } finally {
            release.complete(Unit)
        }
        withTimeout(5_000) { deletion.await() }
        verify(exactly = 1) { directory.delete() }
        assertTrue(downloader.queueState.value.isEmpty())
        assertFalse(downloader.isRunning)
        downloader.updateQueue { listOf(Download(source, manga, chapter)) }
        assertTrue(downloader.queueState.value.isNotEmpty())
    }

    @Test
    fun `archive listing failure never creates archive or deletes images`() {
        val mangaDir = mockk<UniFile>()
        val images = mockk<UniFile> { every { listFiles() } returns null }
        assertThrows(IOException::class.java) { downloader.archiveChapter(mangaDir, "chapter", images, 1) }
        verify(exactly = 0) { mangaDir.createFile(any()) }
        verify(exactly = 0) { images.delete() }
    }

    @Test
    fun `archive incomplete input is rejected before writing`() {
        val mangaDir = mockk<UniFile>()
        val page = mockk<UniFile> {
            every { name } returns "001.jpg"
            every { isFile } returns true
            every { length() } returns 10
        }
        val images = mockk<UniFile> { every { listFiles() } returns arrayOf(page) }
        assertThrows(IOException::class.java) { downloader.archiveChapter(mangaDir, "chapter", images, 2) }
        verify(exactly = 0) { mangaDir.createFile(any()) }
        verify(exactly = 0) { images.delete() }
    }

    @Test
    fun `archive write and rename failures preserve actual input directory`() {
        val archive = mockk<UniFile> { every { renameTo("chapter.cbz") } returns false }
        val mangaDir = mockk<UniFile> { every { createFile("chapter.cbz_tmp") } returns archive }
        val page = mockk<UniFile> {
            every { name } returns "001.jpg"
            every { isFile } returns true
            every { length() } returns 10
        }
        val images = mockk<UniFile> { every { listFiles() } returns arrayOf(page) }
        assertThrows(IOException::class.java) {
            downloader.archiveChapter(mangaDir, "chapter", images, 1) { _, _ -> throw IOException("write") }
        }
        var written = false
        assertThrows(IOException::class.java) {
            downloader.archiveChapter(mangaDir, "chapter", images, 1) { _, files ->
                assertNotNull(files.single())
                written = true
            }
        }
        assertTrue(written)
        verify(exactly = 0) { images.delete() }
    }

    private fun Downloader.field(name: String): Any? =
        Downloader::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)
}
