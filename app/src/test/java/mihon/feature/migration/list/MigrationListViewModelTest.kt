package mihon.feature.migration.list

import androidx.lifecycle.viewModelScope
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.migration.usecases.MigrationCleanupException
import mihon.domain.migration.usecases.MigrationSession
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.domain.source.models.RemoteMangaUpdate
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import mihon.feature.migration.list.search.SmartSourceSearchEngine
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChapterSummaryByMangaId
import tachiyomi.domain.chapter.model.ChapterSummary
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationListViewModelTest {
    private val preferences = mockk<SourcePreferences>(relaxed = true)
    private val sourceManager = mockk<SourceManager>()
    private val source = mockk<Source>(relaxed = true)
    private val getManga = mockk<GetManga>()
    private val localManga = mockk<NetworkToLocalManga>()
    private val chapters = mockk<GetChapterSummaryByMangaId>()
    private val migrate = mockk<MigrateMangaUseCase>()
    private val remote = mockk<UpdateMangaFromRemote>()
    private val current = Manga.create().copy(id = 1, source = 10)
    private val automatic = Manga.create().copy(id = 2, source = 20)
    private val manual = Manga.create().copy(id = 3, source = 20)
    private var viewModel: MigrationListViewModel? = null

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkStatic("eu.kanade.tachiyomi.source.SourceExtensionsKt")
        every { source.getNameForMangaInfo(preferences) } returns "Source"
        every { preferences.migrationHideUnmatched.get() } returns false
        every { preferences.migrationHideWithoutUpdates.get() } returns false
        every { preferences.migrationPrioritizeByChapters.get() } returns false
        every { preferences.migrationDeepSearchMode.get() } returns false
        every { preferences.migrationSources.get() } returns emptyList()
        coEvery { sourceManager.get(any()) } returns source
        coEvery { sourceManager.getOrStub(any()) } returns source
        coEvery { getManga.await(current.id) } returns current
        coEvery { getManga.await(manual.id) } returns manual
        coEvery { chapters.await(any()) } returns ChapterSummary(1, 1.0)
        coEvery { remote(source = source, manga = manual, updateChapters = true) } returns
            Result.success(RemoteMangaUpdate(manual, emptyList()))
    }

    @AfterEach
    fun tearDown() {
        viewModel?.items?.forEach { it.migrationScope.cancel() }
        viewModel?.viewModelScope?.cancel()
        Dispatchers.resetMain()
        unmockkAll()
    }

    private fun create() = MigrationListViewModel(
        listOf(current.id), null, preferences, sourceManager, getManga, localManga, chapters, migrate, remote,
    ).also { viewModel = it }

    @Test
    fun `late automatic metadata response cannot overwrite or hide manual choice`() = runBlocking {
        mockkConstructor(SmartSourceSearchEngine::class)
        every { preferences.migrationSources.get() } returns listOf(20L)
        every { preferences.migrationHideWithoutUpdates.get() } returns true
        coEvery { anyConstructed<SmartSourceSearchEngine>().search(source, current, false) } returns automatic
        coEvery { localManga(automatic) } returns automatic
        coEvery { remote(automatic, updateChapters = true) } returns
            Result.success(RemoteMangaUpdate(automatic, emptyList()))
        val metadataStarted = CompletableDeferred<Unit>()
        val releaseMetadata = CompletableDeferred<Unit>()
        coEvery { remote(automatic, updateDetails = true, manualFetch = true) } coAnswers {
            metadataStarted.complete(Unit)
            withContext(NonCancellable) { releaseMetadata.await() }
            Result.success(RemoteMangaUpdate(automatic, emptyList()))
        }
        val vm = create()
        withTimeout(5_000) { metadataStarted.await() }
        val initJob = vm.viewModelScope.coroutineContext[Job]!!.children.first()
        val item = vm.items.single()
        try {
            vm.useMangaForMigration(current.id, manual.id) { error("Unexpected missing target") }
            val selected = withTimeout(5_000) { item.searchResult.first { it is SearchResult.Success } }
            assertEquals(manual.id, (selected as SearchResult.Success).manga.id)
        } finally {
            releaseMetadata.complete(Unit)
        }
        withTimeout(5_000) { initJob.join() }

        assertEquals(manual.id, (item.searchResult.value as SearchResult.Success).manga.id)
        assertEquals(listOf(current.id), vm.items.map { it.manga.id })
    }

    @Test
    fun `second manual choice supersedes a slow first choice`() = runBlocking {
        val vm = create()
        withTimeout(5_000) { vm.state.first { it.items.isNotEmpty() } }
        val item = vm.items.single()
        withTimeout(5_000) { item.searchResult.first { it == SearchResult.NotFound } }
        val newer = manual.copy(id = 4)
        coEvery { getManga.await(newer.id) } returns newer
        coEvery { remote(source = source, manga = newer, updateChapters = true) } returns
            Result.success(RemoteMangaUpdate(newer, emptyList()))
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        coEvery { remote(source = source, manga = manual, updateChapters = true) } coAnswers {
            firstStarted.complete(Unit)
            withContext(NonCancellable) { releaseFirst.await() }
            Result.success(RemoteMangaUpdate(manual, emptyList()))
        }
        var missingCallbacks = 0
        vm.useMangaForMigration(current.id, manual.id) { missingCallbacks++ }
        withTimeout(5_000) { firstStarted.await() }
        val firstJob = item.migrationScope.coroutineContext[Job]!!.children.first()
        try {
            vm.useMangaForMigration(current.id, newer.id) { missingCallbacks++ }
            withTimeout(5_000) { item.searchResult.first { it is SearchResult.Success } }
        } finally {
            releaseFirst.complete(Unit)
        }
        withTimeout(5_000) { firstJob.join() }

        assertEquals(newer.id, (item.searchResult.value as SearchResult.Success).manga.id)
        assertEquals(0, missingCallbacks)
    }

    @Test
    fun `single migration failure stays visible and emits error`() = runBlocking {
        val vm = create()
        withTimeout(5_000) { vm.state.first { it.items.isNotEmpty() } }
        val item = vm.items.single()
        withTimeout(5_000) { item.searchResult.first { it == SearchResult.NotFound } }
        item.searchResult.value = SearchResult.Success(manual, 0, null, "Source")
        val failure = IOException("migration failed")
        coEvery { migrate(current, manual, true, any()) } returns Result.failure(failure)
        val error = async(start = CoroutineStart.UNDISPATCHED) { vm.migrationErrorEvent.first() }
        val navigation = async(start = CoroutineStart.UNDISPATCHED) { vm.navigateBackEvent.first() }
        try {
            vm.migrateNow(current.id, true)
            assertSame(failure, withTimeout(5_000) { error.await() })
            assertEquals(listOf(current.id), vm.items.map { it.manga.id })
            assertFalse(navigation.isCompleted)
        } finally {
            navigation.cancel()
        }
    }

    @Test
    fun `batch migration failure stays visible and emits error`() = runBlocking {
        val vm = create()
        withTimeout(5_000) { vm.state.first { it.items.isNotEmpty() } }
        val item = vm.items.single()
        withTimeout(5_000) { item.searchResult.first { it == SearchResult.NotFound } }
        item.searchResult.value = SearchResult.Success(manual, 0, null, "Source")
        val failure = IOException("migration failed")
        coEvery { migrate(current, manual, true, any()) } returns Result.failure(failure)
        val error = async(start = CoroutineStart.UNDISPATCHED) { vm.migrationErrorEvent.first() }
        val navigation = async(start = CoroutineStart.UNDISPATCHED) { vm.navigateBackEvent.first() }
        try {
            vm.migrateMangas()
            assertSame(failure, withTimeout(5_000) { error.await() })
            assertEquals(listOf(current.id), vm.items.map { it.manga.id })
            assertFalse(navigation.isCompleted)
        } finally {
            navigation.cancel()
        }
    }

    @Test
    fun `cancelled batch retains its slot until termination then permits a clean restart`() = runBlocking {
        val vm = create()
        withTimeout(5_000) { vm.state.first { it.items.isNotEmpty() } }
        val item = vm.items.single()
        withTimeout(5_000) { item.searchResult.first { it == SearchResult.NotFound } }
        item.searchResult.value = SearchResult.Success(manual, 0, null, "Source")
        val started = CompletableDeferred<Unit>()
        val cancellationStarted = CompletableDeferred<Unit>()
        val releaseCancellation = CompletableDeferred<Unit>()
        coEvery { migrate(current, manual, true, any()) } coAnswers {
            started.complete(Unit)
            try {
                CompletableDeferred<Unit>().await()
                Result.success(Unit)
            } finally {
                cancellationStarted.complete(Unit)
                withContext(NonCancellable) { releaseCancellation.await() }
            }
        }
        vm.migrateMangas()
        withTimeout(5_000) { started.await() }
        vm.cancelMigrate()
        withTimeout(5_000) { cancellationStarted.await() }
        try {
            vm.migrateMangas()
            assertTrue(vm.state.value.dialog is MigrationListViewModel.Dialog.Progress)
            coVerify(exactly = 1) { val _ = migrate(current, manual, true, any()) }
        } finally {
            releaseCancellation.complete(Unit)
        }
        withTimeout(5_000) { vm.state.first { it.dialog == null } }

        val secondStarted = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        coEvery { migrate(current, manual, true, any()) } coAnswers {
            secondStarted.complete(Unit)
            releaseSecond.await()
            Result.failure(IOException("retry failed"))
        }
        vm.migrateMangas()
        withTimeout(5_000) { secondStarted.await() }
        try {
            assertTrue(vm.state.value.dialog is MigrationListViewModel.Dialog.Progress)
            coVerify(exactly = 2) { val _ = migrate(current, manual, true, any()) }
        } finally {
            releaseSecond.complete(Unit)
        }
        withTimeout(5_000) { vm.state.first { it.dialog == null } }
        assertEquals(listOf(current.id), vm.items.map { it.manga.id })
    }

    @Test
    fun `cleanup pending item retains its session and committed match on retry`() = runBlocking {
        val vm = create()
        withTimeout(5_000) { vm.state.first { it.items.isNotEmpty() } }
        val item = vm.items.single()
        withTimeout(5_000) { item.searchResult.first { it == SearchResult.NotFound } }
        item.searchResult.value = SearchResult.Success(manual, 0, null, "Source")
        var committedSession: MigrationSession? = null
        coEvery { migrate(current, manual, true, any()) } coAnswers {
            committedSession = arg<MigrationSession>(3).also {
                it.setState(MigrationSession.State.CleanupPending(current))
            }
            Result.failure(MigrationCleanupException(IOException("cleanup")))
        }
        val failure = async(start = CoroutineStart.UNDISPATCHED) { vm.migrationErrorEvent.first() }
        vm.migrateNow(current.id, true)
        withTimeout(5_000) { failure.await() }
        assertEquals(setOf(current.id), vm.state.value.cleanupPendingIds)
        vm.useMangaForMigration(current.id, automatic.id) { error("Committed match must not change") }
        assertEquals(manual.id, (item.searchResult.value as SearchResult.Success).manga.id)

        coEvery { migrate(current, manual, false, any()) } coAnswers {
            assertSame(committedSession, arg<MigrationSession>(3))
            arg<MigrationSession>(3).setState(MigrationSession.State.Complete)
            Result.success(Unit)
        }
        val navigation = async(start = CoroutineStart.UNDISPATCHED) { vm.navigateBackEvent.first() }
        vm.migrateNow(current.id, false)
        withTimeout(5_000) { navigation.await() }
        assertTrue(vm.items.isEmpty())
        assertTrue(vm.state.value.cleanupPendingIds.isEmpty())
    }
}
