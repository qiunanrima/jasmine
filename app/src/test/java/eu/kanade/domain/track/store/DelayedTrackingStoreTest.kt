package eu.kanade.domain.track.store

import android.content.Context
import android.content.SharedPreferences
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import tachiyomi.domain.track.model.Track

class DelayedTrackingStoreTest {

    @Test
    fun `rebinding replaces old queue target without carrying its progress`() {
        val store = fixture()
        val oldTarget = track()
        store.add(oldTarget, 20.0)
        val oldItem = store.getItems().single()
        val newTarget = oldTarget.copy(remoteId = 99, libraryId = 100, remoteUrl = "https://example.test/99")

        oldItem.matches(newTarget) shouldBe false
        store.add(newTarget, 2.0)
        store.remove(oldItem)

        val queued = store.getItems().single()
        queued.matches(newTarget) shouldBe true
        queued.lastChapterRead shouldBe 2.0
    }

    @Test
    fun `successful old upload cannot remove newer queued progress`() {
        val store = fixture()
        val track = track()
        store.add(track, 10.125001)
        val snapshot = store.getItems().single()
        store.add(track, 20.125001)
        store.add(track, 15.0)

        store.remove(snapshot)
        store.remove(track, 10.125001)

        store.getItems().single().lastChapterRead shouldBe 20.125001
        store.remove(track, 20.125001)
        store.getItems() shouldBe emptyList()
    }

    @Test
    fun `late failure from old target cannot overwrite new targets queue`() {
        val store = fixture()
        val oldTarget = track()
        val newTarget = oldTarget.copy(remoteId = 99, remoteUrl = "https://example.test/99")
        store.add(newTarget, 2.0)
        store.add(oldTarget, 20.0)

        store.getItems().single { it.matches(newTarget) }.lastChapterRead shouldBe 2.0
        store.getItems().single { it.matches(oldTarget) }.lastChapterRead shouldBe 20.0
    }

    @Test
    fun `legacy entries without remote identity cannot be replayed`() {
        val values = mutableMapOf<String, Any>("42" to 20f)
        val store = fixture(values)

        store.getItems() shouldBe emptyList()
        values shouldBe emptyMap()
    }

    private fun track() = Track(42, 1, 2, 3, 77, "Title", 5.0, 30, 1, 0.0, "https://example.test/3", null, null, false)

    private fun fixture(values: MutableMap<String, Any> = mutableMapOf()): DelayedTrackingStore {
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
        val context = mockk<Context>()
        every { context.getSharedPreferences("tracking_queue", Context.MODE_PRIVATE) } returns preferences
        return DelayedTrackingStore(context)
    }
}
