package eu.kanade.tachiyomi.ui.manga.comment

import eu.kanade.tachiyomi.source.builtin.base.AlignedComment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CommentStateTest {
    @Test
    fun `liking a nested reply preserves parent and sibling state`() {
        val reply = comment("reply")
        val sibling = comment("sibling", likes = 3)
        val parent = comment("parent", likes = 5).copy(replies = listOf(reply, sibling))

        val updated = parent.updateLikedComment("reply")

        assertEquals(5, updated.likesCount)
        assertFalse(updated.isLiked)
        assertTrue(updated.replies.first().isLiked)
        assertEquals(1, updated.replies.first().likesCount)
        assertEquals(sibling, updated.replies.last())
        assertEquals(reply, parent.replies.first())
    }

    @Test
    fun `toggling copied comment data twice restores the initial values`() {
        val updated = comment("root").updateLikedComment("root")
        val reconstructed = updated.copy()

        assertTrue(reconstructed.isLiked)
        assertEquals(1, reconstructed.likesCount)
        assertEquals(comment("root"), reconstructed.updateLikedComment("root"))
    }

    @Test
    fun `unliking a zero count never makes it negative`() {
        assertEquals(0, comment("root").copy(isLiked = true).updateLikedComment("root").likesCount)
    }

    private fun comment(id: String, likes: Int = 0) = AlignedComment(
        id = id,
        author = "author",
        content = "content",
        likesCount = likes,
    )
}
