package mihon.feature.migration.dialog

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.migration.usecases.MigrationCleanupException
import mihon.domain.migration.usecases.MigrationSession
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.manga.model.Manga
import java.io.File
import java.io.IOException

class MigrateDialogViewModelTest {
    private val preferences = mockk<SourcePreferences>(relaxed = true)
    private val covers = mockk<CoverCache>()
    private val downloads = mockk<DownloadManager>(relaxed = true)
    private val migrate = mockk<MigrateMangaUseCase>()
    private val current = Manga.create().copy(id = 1, source = 10)
    private val target = Manga.create().copy(id = 2, source = 20)
    private lateinit var viewModel: MigrateDialogViewModel

    @TempDir
    lateinit var tempDir: File

    @BeforeEach
    fun setUp() {
        every { covers.getCustomCoverFile(current.id) } returns File(tempDir, "missing-cover")
        every { preferences.migrationFlags.get() } returns emptySet()
        viewModel = MigrateDialogViewModel(preferences, covers, downloads, migrate)
        viewModel.init(current, target)
    }

    @Test
    fun `failure keeps dialog open with error and allows successful retry`() = runBlocking {
        val failure = IOException("commit failed")
        coEvery { migrate(current, target, true, any()) } returns Result.failure(failure)

        assertFalse(viewModel.migrateManga(true))
        assertFalse(viewModel.state.value.isMigrating)
        assertFalse(viewModel.state.value.isMigrated)
        assertSame(failure, viewModel.state.value.error)

        coEvery { migrate(current, target, true, any()) } returns Result.success(Unit)
        assertTrue(viewModel.migrateManga(true))
        assertTrue(viewModel.state.value.isMigrated)
        assertFalse(viewModel.state.value.isMigrating)
        assertNull(viewModel.state.value.error)
    }

    @Test
    fun `cancellation resets loading without marking migration complete`() = runBlocking {
        coEvery { migrate(current, target, false, any()) } throws CancellationException("cancel")
        var cancelled = false
        try {
            viewModel.migrateManga(false)
        } catch (_: CancellationException) {
            cancelled = true
        }

        assertTrue(cancelled)
        assertFalse(viewModel.state.value.isMigrating)
        assertFalse(viewModel.state.value.isMigrated)
    }

    @Test
    fun `concurrent dialog calls acquire a single migration slot`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { migrate(current, target, true, any()) } coAnswers {
            started.complete(Unit)
            release.await()
            Result.success(Unit)
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { viewModel.migrateManga(true) }
        started.await()
        try {
            assertFalse(viewModel.migrateManga(false))
            coVerify(exactly = 1) { migrate(current, target, any(), any()) }
        } finally {
            release.complete(Unit)
        }
        assertTrue(first.await())
    }

    @Test
    fun `cleanup failure retains the same session across dialog init and retry`() = runBlocking {
        var firstSession: MigrationSession? = null
        coEvery { migrate(current, target, true, any()) } coAnswers {
            firstSession = arg<MigrationSession>(3).also {
                it.setState(MigrationSession.State.CleanupPending(current))
            }
            Result.failure(MigrationCleanupException(IOException("delete failed")))
        }
        assertFalse(viewModel.migrateManga(true))
        assertTrue(viewModel.state.value.cleanupPending)
        viewModel.init(current, target)
        assertTrue(viewModel.state.value.cleanupPending)

        coEvery { migrate(current, target, false, any()) } coAnswers {
            assertSame(firstSession, arg<MigrationSession>(3))
            arg<MigrationSession>(3).setState(MigrationSession.State.Complete)
            Result.success(Unit)
        }
        assertTrue(viewModel.migrateManga(false))
        assertFalse(viewModel.state.value.cleanupPending)
    }
}
