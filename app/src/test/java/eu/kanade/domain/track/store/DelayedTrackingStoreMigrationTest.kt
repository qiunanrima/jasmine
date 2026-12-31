package eu.kanade.domain.track.store

import androidx.core.content.edit
import eu.kanade.domain.track.store.DelayedTrackingStore.DelayedTrackingItem
import eu.kanade.tachiyomi.InMemorySharedPreferences
import io.kotest.matchers.collections.shouldContainExactly
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test

class DelayedTrackingStoreMigrationTest {

    private val preferences = InMemorySharedPreferences()
    private val store = DelayedTrackingStore(
        mockk { every { getSharedPreferences(any(), any()) } returns preferences },
    )

    @Test
    fun `reads queued targets from older Jasmine versions without dates`() {
        preferences.edit {
            putString(
                "5:2:3:4:null:url",
                """{"trackId":5,"mangaId":2,"trackerId":3,"remoteId":4,"libraryId":null,"remoteUrl":"url","lastChapterRead":3.0}""",
            )
        }

        store.getItems() shouldContainExactly listOf(DelayedTrackingItem(5, 2, 3, 4, null, "url", 3.0, null, null))
    }
}
