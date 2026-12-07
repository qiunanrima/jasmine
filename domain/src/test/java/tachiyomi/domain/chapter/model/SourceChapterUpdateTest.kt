package tachiyomi.domain.chapter.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SourceChapterUpdateTest {
    @Test
    fun `source metadata never contains a stale reader snapshot`() {
        val update = Chapter.create().copy(
            id = 12,
            name = "New title",
            read = true,
            bookmark = true,
            lastPageRead = 20,
            version = 8,
            dateFetch = 100,
            scanlator = "Group",
        ).toSourceChapterUpdate()

        assertEquals(12L, update.id)
        assertEquals("New title", update.name)
        assertEquals("Group", update.scanlator)
        assertFalse(update.clearScanlator)
        assertNull(update.read)
        assertNull(update.bookmark)
        assertNull(update.lastPageRead)
        assertNull(update.version)
        assertNull(update.dateFetch)
    }

    @Test
    fun `source removal explicitly clears scanlator while partial updates leave it alone`() {
        assertTrue(Chapter.create().copy(scanlator = null).toSourceChapterUpdate().clearScanlator)
        assertFalse(ChapterUpdate(id = 12, read = true).clearScanlator)
    }
}
