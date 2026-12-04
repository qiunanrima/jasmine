package eu.kanade.tachiyomi.source.builtin.jmcomic

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JmcomicFavoriteSyncTest {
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

        assertEquals("JMComic favorite state did not update", error.message)
    }
}
