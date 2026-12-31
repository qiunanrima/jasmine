package tachiyomi.data.backup

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class ChapterRestoreMergeTest {
    private val local = Chapter.create().copy(
        id = 4,
        mangaId = 2,
        url = "/local",
        name = "Local chapter",
        lastPageRead = 35,
        memo = JsonObject(mapOf("note" to JsonPrimitive("new memo"))),
    )

    @Test
    fun `shorter backup preserves unfinished progress and memo`() {
        val backup = Chapter.create().copy(lastPageRead = 5)
        assertEquals(local, mergeRestoredChapter(backup, local))
    }

    @Test
    fun `further backup progress preserves local identity`() {
        val backup = Chapter.create().copy(lastPageRead = 40)
        assertEquals(local.copy(lastPageRead = 40), mergeRestoredChapter(backup, local))
    }

    @Test
    fun `duplicate memo keys retain local values and import missing keys`() {
        val backup = local.copy(memo = JsonObject(mapOf("note" to JsonPrimitive("old"), "extra" to JsonPrimitive(1))))
        val merged = mergeRestoredChapter(backup, local)
        assertEquals(local.memo["note"], merged.memo["note"])
        assertEquals(JsonPrimitive(1), merged.memo["extra"])
    }

    @Test
    fun `read and bookmarks stay combined even when backup is older`() {
        val backup = Chapter.create().copy(read = true, bookmark = true, lastPageRead = 5)
        val merged = mergeRestoredChapter(backup, local)
        assertTrue(merged.read)
        assertTrue(merged.bookmark)
        assertEquals(local.lastPageRead, merged.lastPageRead)
        assertEquals(local.memo, merged.memo)
    }

    @Test
    fun `local read page and nonzero page fallback retain restore semantics`() {
        val newer = local.copy(lastPageRead = 5)
        assertEquals(35, mergeRestoredChapter(newer, local.copy(read = true)).lastPageRead)
        assertEquals(35, mergeRestoredChapter(newer.copy(lastPageRead = 0), local).lastPageRead)
    }

    @Test
    fun `replaying the same backup is idempotent`() {
        val once = mergeRestoredChapter(local.copy(bookmark = true), local)
        assertEquals(once, mergeRestoredChapter(local, once))
    }
}
