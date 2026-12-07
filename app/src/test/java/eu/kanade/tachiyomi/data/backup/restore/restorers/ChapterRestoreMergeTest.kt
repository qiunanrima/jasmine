package eu.kanade.tachiyomi.data.backup.restore.restorers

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
        version = 20,
        lastModifiedAt = 200,
        memo = JsonObject(mapOf("note" to JsonPrimitive("new memo"))),
    )

    @Test
    fun `old backup preserves unfinished progress memo and version`() {
        val backup = Chapter.create().copy(lastPageRead = 5, version = 2, lastModifiedAt = 100)
        assertEquals(local, mergeRestoredChapter(backup, local))
    }

    @Test
    fun `new backup restores newer progress and memo without replacing local identity`() {
        val backup = Chapter.create().copy(lastPageRead = 8, version = 21, lastModifiedAt = 300)
        val merged = mergeRestoredChapter(backup, local)
        assertEquals(local.copy(lastPageRead = 8, version = 21, memo = backup.memo), merged)
    }

    @Test
    fun `timestamp resolves equal versions and exact ties preserve local edits`() {
        val backup = local.copy(lastPageRead = 40, lastModifiedAt = 201)
        assertEquals(40, mergeRestoredChapter(backup, local).lastPageRead.toInt())
        assertEquals(local, mergeRestoredChapter(backup.copy(lastModifiedAt = 200), local))
    }

    @Test
    fun `read and bookmarks stay combined even when backup is older`() {
        val backup = Chapter.create().copy(read = true, bookmark = true, lastPageRead = 5, version = 2)
        val merged = mergeRestoredChapter(backup, local)
        assertTrue(merged.read)
        assertTrue(merged.bookmark)
        assertEquals(local.lastPageRead, merged.lastPageRead)
        assertEquals(local.memo, merged.memo)
    }

    @Test
    fun `local read page and nonzero page fallback retain restore semantics`() {
        val newer = local.copy(version = 21, lastPageRead = 5)
        assertEquals(35L, mergeRestoredChapter(newer, local.copy(read = true)).lastPageRead)
        assertEquals(35L, mergeRestoredChapter(newer.copy(lastPageRead = 0), local).lastPageRead)
    }

    @Test
    fun `version only differences are merged`() {
        assertEquals(21L, mergeRestoredChapter(local.copy(version = 21), local).version)
    }
}
