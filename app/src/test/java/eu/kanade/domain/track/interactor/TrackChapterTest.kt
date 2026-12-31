package eu.kanade.domain.track.interactor

import android.content.Context
import android.content.SharedPreferences
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.UpsertTrack
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.model.TrackDate
import tachiyomi.domain.track.repository.TrackRepository

class TrackChapterTest {

    @ParameterizedTest
    @ValueSource(doubles = [6.0, 20.0])
    fun `remote progress at or ahead of read chapter is saved without upload`(remoteProgress: Double) = runTest {
        val fixture = Fixture(remoteProgress)

        fixture.interactor.await(fixture.context, 1, 6.0, setupJobOnFailure = false)

        coVerify(exactly = 0) { val _ = fixture.service.update(any(), any()) }
        coVerify(exactly = 1) {
            val _ = fixture.upsertTrack.awaitIfTargetUnchanged(
                any(),
                match {
                    it.id == 42L && it.lastChapterRead == remoteProgress && it.status == 2L
                },
            )
        }
        verify(exactly = 1) { fixture.store.remove(match { it.id == 42L }, remoteProgress) }
        verify(exactly = 0) { fixture.store.add(any(), any(), any()) }
    }

    @ParameterizedTest
    @ValueSource(doubles = [3.0, 5.0])
    fun `reading ahead uploads chapter while keeping refreshed metadata`(remoteProgress: Double) = runTest {
        val fixture = Fixture(remoteProgress)
        coEvery { fixture.service.update(any(), true) } answers {
            firstArg<eu.kanade.tachiyomi.data.database.models.Track>().also {
                it.last_chapter_read shouldBe 6.0
                it.status shouldBe 2L
            }
        }

        fixture.interactor.await(fixture.context, 1, 6.0, setupJobOnFailure = false)

        coVerify(exactly = 1) { val _ = fixture.service.update(any(), true) }
        coVerify(exactly = 1) {
            val _ = fixture.upsertTrack.awaitIfTargetUnchanged(
                any(),
                match {
                    it.lastChapterRead == 6.0 &&
                        it.status == 2L
                },
            )
        }
        verify(exactly = 1) { fixture.store.remove(match { it.id == 42L }, 6.0) }
    }

    @Test
    fun `upload persists returned completion fields and preserves association identity`() = runTest {
        val fixture = Fixture(3.0)
        coEvery { fixture.service.update(any(), true) } answers {
            // Enhanced trackers may return a fresh search object without local IDs.
            eu.kanade.tachiyomi.data.track.model.TrackSearch.create(2).apply {
                last_chapter_read = 6.0
                status = 3
                started_reading_date = TrackDate.parse("2026-01-01")
                finished_reading_date = TrackDate.parse("2026-02-01")
            }
        }

        fixture.interactor.await(fixture.context, 1, 6.0, setupJobOnFailure = false)

        coVerify(exactly = 1) {
            val _ = fixture.upsertTrack.awaitIfTargetUnchanged(
                any(),
                match {
                    it.id == 42L && it.mangaId == 1L && it.remoteId == 3L && it.lastChapterRead == 6.0 &&
                        it.status == 3L && it.startDate == TrackDate.parse("2026-01-01") &&
                        it.finishDate == TrackDate.parse("2026-02-01")
                },
            )
        }
    }

    @Test
    fun `queued progress is not uploaded after rebinding`() = runTest {
        val fixture = Fixture(3.0)
        val oldTarget = DelayedTrackingStore.DelayedTrackingItem(42, 1, 2, 999, null, "", 20.0)

        fixture.interactor.await(fixture.context, 1, 20.0, setupJobOnFailure = false, queuedItem = oldTarget)

        coVerify(exactly = 0) { val _ = fixture.service.refresh(any()) }
        coVerify(exactly = 0) { val _ = fixture.service.update(any(), any()) }
        coVerify(exactly = 0) { val _ = fixture.upsertTrack.awaitIfTargetUnchanged(any(), any()) }
    }

    @Test
    fun `matching queued progress only uploads the queued tracker`() = runTest {
        val fixture = Fixture(3.0, extraTracker = true)
        val item = DelayedTrackingStore.DelayedTrackingItem(42, 1, 2, 3, null, "", 20.0)
        coEvery { fixture.service.update(any(), true) } answers { firstArg() }

        fixture.interactor.await(fixture.context, 1, 20.0, setupJobOnFailure = false, queuedItem = item)

        coVerify(exactly = 1) { val _ = fixture.service.update(match { it.tracker_id == 2L }, true) }
        coVerify(exactly = 1) {
            val _ = fixture.upsertTrack.awaitIfTargetUnchanged(any(), match { it.trackerId == 2L })
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["ordinary-refresh", "queued-refresh", "ordinary-update", "queued-update"])
    fun `rebind during network request rejects late commit and keeps new targets queue`(scenario: String) = runTest {
        val queuedReplay = scenario.startsWith("queued")
        val pauseRefresh = scenario.endsWith("refresh")
        val original = Track(42, 1, 2, 3, 77, "Original", 5.0, 30, 1, 0.0, "https://example.test/3", null, null, false)
        val rebound = original.copy(remoteId = 4, libraryId = 88, remoteUrl = "https://example.test/4")
        var current = original
        val repository = mockk<TrackRepository>()
        coEvery { repository.updateIfTargetUnchanged(any(), any()) } answers {
            firstArg<Track>() shouldBe original
            current shouldBe rebound
            false
        }
        val getTracks = mockk<GetTracks>()
        coEvery { getTracks.await(1) } answers { listOf(current) }
        val service = mockk<BaseTracker>()
        every { service.isLoggedIn } returns true
        every { service.toTrackDate(any()) } returns TrackDate.parse("2026-02-01")
        every { service.supportsReadingDates } returns false
        val requestStarted = CompletableDeferred<Unit>()
        val releaseRequest = CompletableDeferred<Unit>()
        coEvery { service.refresh(any()) } coAnswers {
            if (pauseRefresh) {
                requestStarted.complete(Unit)
                releaseRequest.await()
            }
            original.toDbTrack()
        }
        coEvery { service.update(any(), true) } coAnswers {
            if (!pauseRefresh) {
                requestStarted.complete(Unit)
                releaseRequest.await()
            }
            firstArg()
        }
        val manager = mockk<TrackerManager>()
        every { manager.get(2) } returns service
        val context = mockk<Context>()
        val values = mutableMapOf<String, Any>()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putString(any(), any()) } answers {
            values[firstArg()] = secondArg<String>()
            editor
        }
        every { editor.remove(any()) } answers {
            values.remove(firstArg<String>())
            editor
        }
        val preferences = mockk<SharedPreferences>()
        every { preferences.all } answers { values.toMap() }
        every { preferences.edit() } returns editor
        every { context.getSharedPreferences("tracking_queue", Context.MODE_PRIVATE) } returns preferences
        val store = DelayedTrackingStore(context)
        store.add(original, 20.0)
        val oldItem = store.getItems().single()
        val interactor = TrackChapter(getTracks, manager, UpsertTrack(repository), store)
        val upload = launch {
            interactor.await(context, 1, 20.0, setupJobOnFailure = false, queuedItem = oldItem.takeIf { queuedReplay })
        }
        requestStarted.await()

        current = rebound
        store.add(rebound, 8.0)
        releaseRequest.complete(Unit)
        upload.join()

        current shouldBe rebound
        store.getItems().single { it.matches(rebound) }.lastChapterRead shouldBe 8.0
        coVerify(exactly = 1) {
            val _ = repository.updateIfTargetUnchanged(original, match { it.lastChapterRead == 20.0 })
        }
        coVerify(exactly = 0) { repository.upsert(any()) }
    }

    private class Fixture(remoteProgress: Double, extraTracker: Boolean = false) {
        val context = mockk<Context>()
        val service = mockk<BaseTracker>()
        val upsertTrack = mockk<UpsertTrack>(relaxed = true)
        val store = mockk<DelayedTrackingStore>(relaxed = true)
        private val getTracks = mockk<GetTracks>()
        private val manager = mockk<TrackerManager>()
        val interactor = TrackChapter(getTracks, manager, upsertTrack, store)

        init {
            coEvery { upsertTrack.awaitIfTargetUnchanged(any(), any()) } returns true
            val cached = Track(42, 1, 2, 3, null, "Title", 5.0, 30, 1, 0.0, "", null, null, false)
            coEvery { getTracks.await(1) } returns if (extraTracker) {
                listOf(cached, cached.copy(id = 43, trackerId = 4))
            } else {
                listOf(cached)
            }
            every { manager.get(2) } returns service
            every { service.isLoggedIn } returns true
            every { service.toTrackDate(any()) } returns TrackDate.parse("2026-02-01")
            every { service.supportsReadingDates } returns false
            coEvery { service.refresh(any()) } answers {
                firstArg<eu.kanade.tachiyomi.data.database.models.Track>()
                    .toDomainTrack()!!.copy(lastChapterRead = remoteProgress, status = 2).toDbTrack()
            }
        }
    }
}
