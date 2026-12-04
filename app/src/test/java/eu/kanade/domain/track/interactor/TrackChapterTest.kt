package eu.kanade.domain.track.interactor

import android.content.Context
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
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track

class TrackChapterTest {

    @ParameterizedTest
    @ValueSource(doubles = [6.0, 20.0])
    fun `remote progress at or ahead of read chapter is saved without upload`(remoteProgress: Double) = runTest {
        val fixture = Fixture(remoteProgress)

        fixture.interactor.await(fixture.context, 1, 6.0, setupJobOnFailure = false)

        coVerify(exactly = 0) { fixture.service.update(any(), any()) }
        coVerify(exactly = 1) {
            fixture.insertTrack.await(match { it.id == 42L && it.lastChapterRead == remoteProgress && it.status == 2L })
        }
        verify(exactly = 1) { fixture.store.remove(42) }
        verify(exactly = 0) { fixture.store.add(any(), any()) }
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

        coVerify(exactly = 1) { fixture.service.update(any(), true) }
        coVerify(exactly = 1) { fixture.insertTrack.await(match { it.lastChapterRead == 6.0 && it.status == 2L }) }
        verify(exactly = 1) { fixture.store.remove(42) }
    }

    private class Fixture(remoteProgress: Double) {
        val context = mockk<Context>()
        val service = mockk<BaseTracker>()
        val insertTrack = mockk<InsertTrack>(relaxed = true)
        val store = mockk<DelayedTrackingStore>(relaxed = true)
        private val getTracks = mockk<GetTracks>()
        private val manager = mockk<TrackerManager>()
        val interactor = TrackChapter(getTracks, manager, insertTrack, store)

        init {
            val cached = Track(42, 1, 2, 3, null, "Title", 5.0, 30, 1, 0.0, "", 0, 0, false)
            coEvery { getTracks.await(1) } returns listOf(cached)
            every { manager.get(2) } returns service
            every { service.isLoggedIn } returns true
            coEvery { service.refresh(any()) } answers {
                firstArg<eu.kanade.tachiyomi.data.database.models.Track>()
                    .toDomainTrack()!!.copy(lastChapterRead = remoteProgress, status = 2).toDbTrack()
            }
        }
    }
}
