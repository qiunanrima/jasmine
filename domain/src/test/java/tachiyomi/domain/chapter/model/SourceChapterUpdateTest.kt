package tachiyomi.domain.chapter.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class SourceChapterUpdateTest {
    @Test
    fun `source metadata never contains a stale reader snapshot`() {
        val chapter = Chapter.create().copy(id = 12, name = "New title", scanlators = listOf("Group"))
        val update = chapter.copy(read = true, bookmark = true, lastPageRead = 20).toRemoteUpdate()
        assertEquals(chapter.toRemoteUpdate(), update)
        assertEquals(12L, update.id)
        assertEquals("New title", update.name)
        assertEquals(listOf("Group"), update.scanlators)
    }

    @Test
    fun `source removal explicitly clears scanlators while partial updates leave them alone`() {
        assertEquals(emptyList<String>(), Chapter.create().toRemoteUpdate().scanlators)
        val update = ChapterUpdate(12) { read = true }
        assertFalse(update.javaClass.declaredFields.any { it.name.startsWith("scanlator") })
    }
}
