package eu.kanade.tachiyomi.source.builtin.picacg

import eu.kanade.tachiyomi.source.model.Filter
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PicacgSourceBehaviorTest {
    private class TestCategoryFilter(names: List<String>) : Filter.Group<Filter<*>>(
        "Categories",
        names.map { TestCategoryOption(it) },
    )

    private class TestCategoryOption(name: String) : Filter.CheckBox(name)

    @Test
    fun `browsing rejects multiple categories instead of silently dropping them`() {
        assertThrows(IllegalArgumentException::class.java) {
            val _ = picacgBrowsingCategory(listOf("Romance", "Comedy"))
        }
        assertEquals("Romance", picacgBrowsingCategory(listOf("Romance")))
        assertEquals(null, picacgBrowsingCategory(emptyList()))
    }

    @Test
    fun `failed HTTP response is not treated as a usable channel`() {
        assertEquals(Long.MAX_VALUE, channelLatencyOrUnavailable(isSuccessful = false, elapsedMillis = 12))
    }

    @Test
    fun `successful HTTP response retains its measured latency`() {
        assertEquals(12L, channelLatencyOrUnavailable(isSuccessful = true, elapsedMillis = 12))
    }

    @Test
    fun `comment entry is hidden when the comic forbids comments`() {
        assertEquals(false, isCommentAllowed(sourceSupportsComments = true, mangaAllowsComments = false))
    }

    @Test
    fun `comment entry stays hidden until comment permission is loaded`() {
        assertEquals(false, isCommentAllowed(sourceSupportsComments = true, mangaAllowsComments = null))
    }

    @Test
    fun `keyword search categories support multiple selections`() {
        val categories = TestCategoryFilter(listOf("All", "Full Color", "Romance", "Comedy"))
        categories.state.filterIsInstance<Filter.CheckBox>().apply {
            first { it.name == "Full Color" }.state = true
            first { it.name == "Comedy" }.state = true
        }

        assertEquals(listOf("Full Color", "Comedy"), selectedPicacgCategories(categories))
    }

    @Test
    fun `category filter defaults to no selected categories`() {
        val categories = TestCategoryFilter(listOf("Full Color", "Romance"))

        assertEquals(emptyList<String>(), selectedPicacgCategories(categories))
    }

    @Test
    fun `pinned comment floors appear above the regular comment sequence`() {
        assertEquals(102, pinnedCommentFloor(totalComments = 100, pinnedCount = 2, index = 0))
        assertEquals(101, pinnedCommentFloor(totalComments = 100, pinnedCount = 2, index = 1))
    }

    @Test
    fun `regular comment floors continue across pages`() {
        assertEquals(100, regularCommentFloor(totalComments = 100, pageSize = 20, page = 1, index = 0))
        assertEquals(80, regularCommentFloor(totalComments = 100, pageSize = 20, page = 2, index = 0))
        assertEquals(79, regularCommentFloor(totalComments = 100, pageSize = 20, page = 2, index = 1))
    }

    @Test
    fun `adding an existing favorite does not toggle it`() = runBlocking {
        var toggleCount = 0

        ensureFavoriteState(
            desired = true,
            currentState = { true },
            toggle = { toggleCount++ },
        )

        assertEquals(0, toggleCount)
    }

    @Test
    fun `adding a missing favorite toggles once and verifies the result`() = runBlocking {
        var favorite = false
        var toggleCount = 0

        ensureFavoriteState(
            desired = true,
            currentState = { favorite },
            toggle = {
                favorite = !favorite
                toggleCount++
            },
        )

        assertTrue(favorite)
        assertEquals(1, toggleCount)
    }

    @Test
    fun `removing an existing favorite toggles once`() = runBlocking {
        var favorite = true
        var toggleCount = 0

        ensureFavoriteState(
            desired = false,
            currentState = { favorite },
            toggle = {
                favorite = !favorite
                toggleCount++
            },
        )

        assertEquals(false, favorite)
        assertEquals(1, toggleCount)
    }

    @Test
    fun `removing an absent favorite does not add it`() = runBlocking {
        var toggleCount = 0

        ensureFavoriteState(
            desired = false,
            currentState = { false },
            toggle = { toggleCount++ },
        )

        assertEquals(0, toggleCount)
    }

    @Test
    fun `fails when the toggle does not reach the requested state`() {
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                ensureFavoriteState(
                    desired = true,
                    currentState = { false },
                    toggle = {},
                )
            }
        }

        assertEquals("PicACG favorite state did not update", error.message)
    }
}
