package mihon.domain.migration.usecases

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.komga.Komga
import eu.kanade.tachiyomi.source.Source
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.domain.source.models.RemoteMangaUpdate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.repository.TrackRepository
import java.io.File
import java.io.IOException
import kotlin.time.Instant

class MigrateMangaUseCaseTest {
    private val preferences = mockk<SourcePreferences>(relaxed = true)
    private val trackerManager = mockk<TrackerManager>()
    private val sourceManager = mockk<SourceManager>()
    private val source = mockk<Source>()
    private val downloads = mockk<DownloadManager>(relaxed = true)
    private val updateManga = mockk<UpdateManga>()
    private val chapterRepository = mockk<ChapterRepository>()
    private val categories = mockk<GetCategories>()
    private val mangaRepository = mockk<MangaRepository>()
    private val tracks = mockk<TrackRepository>()
    private val covers = mockk<CoverCache>()
    private val remote = mockk<UpdateMangaFromRemote>()
    private val current = Manga.create().copy(id = 1, source = 10, favoriteAt = Instant.fromEpochMilliseconds(123))
    private val target = Manga.create().copy(id = 2, source = 20)
    private lateinit var migrate: MigrateMangaUseCase

    @TempDir
    lateinit var tempDir: File

    @BeforeEach
    fun setUp() {
        every { preferences.migrationFlags.get() } returns setOf(MigrationFlag.REMOVE_DOWNLOAD)
        coEvery { sourceManager.get(any()) } returns source
        every { trackerManager.trackers } returns emptyList()
        coEvery { remote(target, updateChapters = true) } returns Result.success(RemoteMangaUpdate(target, emptyList()))
        coEvery { tracks.getTracksByMangaId(current.id) } returns emptyList()
        coEvery { updateManga.awaitAll(any()) } returns true
        coEvery { downloads.deleteMangaAndAwait(any()) } returns Unit
        migrate = MigrateMangaUseCase(
            preferences, trackerManager, sourceManager, downloads, updateManga,
            chapterRepository, categories, mangaRepository, tracks, covers, remote,
        )
    }

    @Test
    fun `network failure preserves source library and downloads`() = runBlocking {
        val failure = IOException("offline")
        coEvery { remote(target, updateChapters = true) } returns Result.failure(failure)

        assertSame(failure, migrate(current, target, true).exceptionOrNull())
        assertSourceUntouched()
    }

    @Test
    fun `missing source is a failure`() = runBlocking {
        coEvery { sourceManager.get(target.source) } returns null

        assertTrue(migrate(current, target, true).isFailure)
        assertSourceUntouched()
    }

    @Test
    fun `chapter write failure prevents commit and cleanup`() = runBlocking {
        every { preferences.migrationFlags.get() } returns setOf(MigrationFlag.CHAPTER, MigrationFlag.REMOVE_DOWNLOAD)
        coEvery { chapterRepository.getChapterByMangaId(any(), any()) } returns emptyList()
        coEvery { chapterRepository.mergeProgress(any()) } throws IOException("chapter write")

        assertTrue(migrate(current, target, true).isFailure)
        assertSourceUntouched()
    }

    @Test
    fun `original chapter repository read failure is not an empty successful migration`() = runBlocking {
        every { preferences.migrationFlags.get() } returns setOf(MigrationFlag.CHAPTER, MigrationFlag.REMOVE_DOWNLOAD)
        val failure = IOException("original chapter query")
        coEvery { chapterRepository.getChapterByMangaId(current.id, false) } throws failure

        assertSame(failure, migrate(current, target, true).exceptionOrNull())
        coVerify(exactly = 0) { chapterRepository.updateAll(any()) }
        assertSourceUntouched()
    }

    @Test
    fun `target chapter repository read failure prevents commit`() = runBlocking {
        every { preferences.migrationFlags.get() } returns setOf(MigrationFlag.CHAPTER, MigrationFlag.REMOVE_DOWNLOAD)
        coEvery { chapterRepository.getChapterByMangaId(current.id, false) } returns emptyList()
        val failure = IOException("target chapter query")
        coEvery { chapterRepository.getChapterByMangaId(target.id, false) } throws failure

        assertSame(failure, migrate(current, target, true).exceptionOrNull())
        assertSourceUntouched()
    }

    @Test
    fun `chapter migration writes only positive flags and migrated fetch dates`() = runBlocking {
        every { preferences.migrationFlags.get() } returns setOf(MigrationFlag.CHAPTER)
        val original = Chapter.create().copy(number = "1", read = true, dateFetch = Instant.fromEpochMilliseconds(123))
        val targetChapter = Chapter.create().copy(
            id = 50,
            number = "1",
            bookmark = true,
            lastPageRead = 5,
        )
        coEvery { chapterRepository.getChapterByMangaId(current.id, false) } returns listOf(original)
        coEvery { chapterRepository.getChapterByMangaId(target.id, false) } returns listOf(
            targetChapter,
            Chapter.create().copy(id = 51), // Unknown chapter numbers must never be written back.
            Chapter.create().copy(id = 52, number = "2"),
        )
        coEvery { chapterRepository.mergeProgress(any()) } coAnswers {
            val update = firstArg<List<ChapterUpdate>>().single()
            assertEquals(50L, update.id)
            assertEquals(true, update.read)
            assertEquals(null, update.bookmark)
            assertEquals(null, update.lastPageRead)
            assertEquals(Instant.fromEpochMilliseconds(123), update.dateFetch)
        }

        assertTrue(migrate(current, target, true).isSuccess)
    }

    @Test
    fun `missing original source cannot copy an incompatible enhanced association`() = runBlocking {
        val service = mockk<Komga>()
        val track = track(6)
        coEvery { sourceManager.get(current.source) } returns StubSource(current.source, "en", "Old source")
        every { trackerManager.get(6) } returns service
        every { service.accept(source) } returns false
        coEvery { tracks.getTracksByMangaId(current.id) } returns listOf(track)

        assertTrue(migrate(current, target, true).isSuccess)
        coVerify(exactly = 0) { tracks.upsertAll(any()) }
        verify(exactly = 0) { val _ = service.migrateTrack(any(), any(), any()) }
    }

    @Test
    fun `compatible enhanced association is migrated even when original source is absent`() = runBlocking {
        val service = mockk<Komga>()
        val track = track(6)
        val migrated = track.copy(mangaId = target.id, remoteUrl = "/new-remote")
        coEvery { sourceManager.get(current.source) } returns null
        every { trackerManager.get(6) } returns service
        every { service.accept(source) } returns true
        every { service.migrateTrack(track.copy(mangaId = target.id), target, source) } returns migrated
        coEvery { tracks.getTracksByMangaId(current.id) } returns listOf(track)
        coEvery { tracks.upsertAll(any()) } returns Unit

        assertTrue(migrate(current, target, true).isSuccess)
        coVerify(exactly = 1) { tracks.upsertAll(listOf(migrated)) }
    }

    @Test
    fun `ordinary tracker associations keep their remote identity`() = runBlocking {
        val track = track(2)
        every { trackerManager.get(2) } returns mockk()
        coEvery { tracks.getTracksByMangaId(current.id) } returns listOf(track)
        coEvery { tracks.upsertAll(any()) } returns Unit

        assertTrue(migrate(current, target, true).isSuccess)
        coVerify(exactly = 1) { tracks.upsertAll(listOf(track.copy(mangaId = target.id))) }
    }

    @Test
    fun `category write failure prevents commit and cleanup`() = runBlocking {
        every { preferences.migrationFlags.get() } returns setOf(MigrationFlag.CATEGORY, MigrationFlag.REMOVE_DOWNLOAD)
        coEvery { categories.await(current.id) } returns emptyList()
        coEvery { mangaRepository.setMangaCategories(target.id, any()) } throws IOException("category write")

        assertTrue(migrate(current, target, true).isFailure)
        assertSourceUntouched()
    }

    @Test
    fun `track read failure must not look like no tracks`() = runBlocking {
        coEvery { tracks.getTracksByMangaId(current.id) } throws IOException("track read")

        assertTrue(migrate(current, target, true).isFailure)
        assertSourceUntouched()
    }

    @Test
    fun `cover copy failure prevents commit and cleanup`() = runBlocking {
        every { preferences.migrationFlags.get() } returns setOf(
            MigrationFlag.CUSTOM_COVER,
            MigrationFlag.REMOVE_DOWNLOAD,
        )
        val cover = File(tempDir, "cover").apply { writeText("cover") }
        every { covers.getCustomCoverFile(current.id) } returns cover
        every { covers.setCustomCoverToCache(target, any()) } throws IOException("cover write")

        assertTrue(migrate(current, target, true).isFailure)
        assertSourceUntouched()
    }

    @Test
    fun `false database commit is a failure and downloads survive`() = runBlocking {
        coEvery { updateManga.awaitAll(any()) } returns false

        assertTrue(migrate(current, target, true).isFailure)
        coVerify(exactly = 0) { downloads.deleteMangaAndAwait(any()) }
    }

    @Test
    fun `target and source commit together before download removal`() = runBlocking {
        coEvery { updateManga.awaitAll(any()) } coAnswers {
            val updates = firstArg<List<tachiyomi.domain.manga.model.MangaUpdate>>()
            assertEquals(listOf(target.id, current.id), updates.map { it.id })
            assertEquals(current.favoriteAt, updates.first().favoriteAt)
            assertEquals(null, updates.last().favoriteAt)
            true
        }

        assertTrue(migrate(current, target, true).isSuccess)
        coVerifyOrder {
            updateManga.awaitAll(any())
            downloads.deleteMangaAndAwait(current)
        }
    }

    @Test
    fun `download cleanup failure is reported after target is committed`() = runBlocking {
        val failure = IOException("download cleanup")
        coEvery { downloads.deleteMangaAndAwait(current) } throws failure

        assertSame(failure, migrate(current, target, true).exceptionOrNull()?.cause)
        coVerifyOrder {
            updateManga.awaitAll(any())
            downloads.deleteMangaAndAwait(current)
        }
    }

    @Test
    fun `committed migration retries only cleanup even if target or operation changes`() = runBlocking {
        val session = MigrationSession()
        coEvery { downloads.deleteMangaAndAwait(current) } throws IOException("cleanup")
        assertTrue(migrate(current, target, true, session).isFailure)
        assertTrue(session.state.value is MigrationSession.State.CleanupPending)

        // A retry must not refetch or overwrite progress the user has read since the commit.
        coEvery { downloads.deleteMangaAndAwait(current) } returns Unit
        assertTrue(migrate(current, target.copy(id = 3), false, session).isSuccess)
        assertEquals(MigrationSession.State.Complete, session.state.value)
        coVerify(exactly = 1) { updateManga.awaitAll(any()) }
        coVerify(exactly = 1) { val _ = remote(target, updateChapters = true) }
        coVerify(exactly = 2) { downloads.deleteMangaAndAwait(current) }
    }

    @Test
    fun `cancellation during cleanup preserves committed state for cleanup only retry`() = runBlocking {
        val session = MigrationSession()
        coEvery { downloads.deleteMangaAndAwait(current) } throws CancellationException("cleanup cancelled")
        try {
            val _ = migrate(current, target, true, session)
            error("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertTrue(session.state.value is MigrationSession.State.CleanupPending)
        }
        coEvery { downloads.deleteMangaAndAwait(current) } returns Unit
        assertTrue(migrate(current, target, true, session).isSuccess)
        coVerify(exactly = 1) { updateManga.awaitAll(any()) }
    }

    @Test
    fun `actual job cancellation during commit records committed session before returning`() = runBlocking {
        val session = MigrationSession()
        val commitStarted = CompletableDeferred<Unit>()
        val releaseCommit = CompletableDeferred<Unit>()
        coEvery { updateManga.awaitAll(any()) } coAnswers {
            commitStarted.complete(Unit)
            releaseCommit.await()
            true
        }
        val job = async { migrate(current, target, true, session) }
        withTimeout(5_000) { commitStarted.await() }
        job.cancel()
        releaseCommit.complete(Unit)
        withTimeout(5_000) { job.join() }
        assertTrue(session.state.value is MigrationSession.State.CleanupPending)
        coVerify(exactly = 0) { downloads.deleteMangaAndAwait(any()) }

        assertTrue(migrate(current, target, true, session).isSuccess)
        coVerify(exactly = 1) { updateManga.awaitAll(any()) }
    }

    @Test
    fun `copy keeps source favorite`() = runBlocking {
        coEvery { updateManga.awaitAll(any()) } coAnswers {
            assertEquals(listOf(target.id), firstArg<List<tachiyomi.domain.manga.model.MangaUpdate>>().map { it.id })
            true
        }

        assertTrue(migrate(current, target, false).isSuccess)
    }

    @Test
    fun `cancellation propagates without cleanup`() = runBlocking {
        coEvery { remote(target, updateChapters = true) } returns Result.failure(CancellationException("cancel"))
        var cancelled = false
        try {
            val _ = migrate(current, target, true)
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertSourceUntouched()
    }

    @Test
    fun `self migration is rejected`() = runBlocking {
        assertFalse(migrate(current, current, true).isSuccess)
        assertSourceUntouched()
    }

    private fun assertSourceUntouched() {
        coVerify(exactly = 0) { updateManga.awaitAll(any()) }
        coVerify(exactly = 0) { downloads.deleteMangaAndAwait(any()) }
    }

    private fun track(trackerId: Long) = Track(
        id = 9,
        mangaId = current.id,
        trackerId = trackerId,
        remoteId = 101,
        libraryId = 102,
        title = "Old track",
        lastChapterRead = 5.0,
        totalChapters = 10,
        status = 1,
        score = 0.0,
        remoteUrl = "/old-remote",
        startDate = null,
        finishDate = null,
        private = false,
    )
}
