package eu.kanade.tachiyomi.ui.manga.track

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrackerSearchModelTest {
    private val store = ViewModelStore()
    private val tracker = mockk<BaseTracker>()
    private val manager = mockk<TrackerManager>()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { manager.get(123) } returns tracker
        every { tracker.supportsPrivateTracking } returns false
    }

    @AfterEach
    fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `late old success cannot replace new results or the user's new selection`() = runBlocking {
        withTimeout(5000) {
            val old = result(1, "old")
            val current = result(2, "current")
            val chosen = result(3, "chosen")
            verifyLateResponse(
                oldResponse = Result.success(listOf(old)),
                newResponse = Result.success(listOf(current, chosen)),
            ) { model ->
                assertSame(current, model.state.value.selected)
                model.updateSelection(chosen)
                assertSame(chosen, model.state.value.selected)
            }.let { final ->
                assertEquals(listOf(current, chosen), final.queryResult!!.getOrThrow())
                assertSame(chosen, final.selected)
            }
        }
    }

    @Test
    fun `late old failure cannot turn a newer success into an error`() = runBlocking {
        withTimeout(5000) {
            val current = result(2, "current")
            val final = verifyLateResponse(
                oldResponse = Result.failure(IllegalStateException("old query failed")),
                newResponse = Result.success(listOf(current)),
            )

            assertEquals(listOf(current), final.queryResult!!.getOrThrow())
            assertSame(current, final.selected)
        }
    }

    @Test
    fun `late old success cannot hide the new query's failure`() = runBlocking {
        withTimeout(5000) {
            val error = IllegalStateException("new query failed")
            val final = verifyLateResponse(
                oldResponse = Result.success(listOf(result(1, "old"))),
                newResponse = Result.failure(error),
            )

            assertSame(error, final.queryResult!!.exceptionOrNull())
            assertNull(final.selected)
        }
    }

    private suspend fun verifyLateResponse(
        oldResponse: Result<List<TrackSearch>>,
        newResponse: Result<List<TrackSearch>>,
        afterNewResult: (TrackerSearchViewModel) -> Unit = {},
    ): TrackerSearchViewModel.State {
        val oldStarted = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        val newStarted = CompletableDeferred<Unit>()
        val releaseNew = CompletableDeferred<Unit>()
        coEvery { tracker.search("old") } coAnswers {
            // Simulate a remote client that finishes its work even after the parent search is cancelled.
            withContext(NonCancellable) {
                oldStarted.complete(Unit)
                releaseOld.await()
                oldResponse.getOrThrow()
            }
        }
        coEvery { tracker.search("new") } coAnswers {
            newStarted.complete(Unit)
            releaseNew.await()
            newResponse.getOrThrow()
        }
        val model = TrackerSearchViewModel(
            mangaId = 100,
            currentUrl = "current",
            initialQuery = "",
            trackerId = 123,
            appScope = mockk(),
            getManga = mockk(),
            trackerManager = manager,
        ).also { store.put("search", it) }

        try {
            model.trackingSearch("old")
            oldStarted.await()
            val oldJob = model.viewModelScope.coroutineContext[Job]!!.children.single()
            model.trackingSearch("new")
            newStarted.await()
            assertTrue(oldJob.isCancelled)
            assertNull(model.state.value.queryResult)
            assertNull(model.state.value.selected)

            releaseNew.complete(Unit)
            model.state.first { it.queryResult != null }
            afterNewResult(model)
            releaseOld.complete(Unit)
            oldJob.join()
            return model.state.value
        } finally {
            releaseOld.complete(Unit)
            releaseNew.complete(Unit)
        }
    }

    private fun result(id: Long, url: String) = TrackSearch.create(123).apply {
        remote_id = id
        title = url
        tracking_url = url
    }
}
