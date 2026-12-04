package tachiyomi.data.chapter

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.model.toSourceChapterUpdate
import java.util.Date

class ChapterSyncTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val database = Database(
        driver,
        Chapters.Adapter(MemoColumnAdapter),
        History.Adapter(DateColumnAdapter),
        Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
    )
    private val repository = ChapterRepositoryImpl(database)

    @BeforeEach
    fun setUp() = runTest {
        driver.execute(null, "PRAGMA foreign_keys=ON", 0).await()
        Database.Schema.create(driver).await()
        driver.execute(
            null,
            """
            INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,viewer,
                chapter_flags,cover_last_modified,date_added)
            VALUES(1,1,'/manga','Manga',0,1,1,0,0,0,0)
            """.trimIndent(),
            0,
        ).await()
    }

    @AfterEach
    fun tearDown() = driver.close()

    @Test
    fun `failed replacement rolls back deleted chapters and cascading history`() = runTest {
        val old = repository.addAll(listOf(chapter())).single()
        database.historyQueries.upsert(old.id, Date(1000), 50)

        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                repository.syncChapters(
                    listOf(chapter().copy(mangaId = -999, url = "/new")),
                    listOf(old.id),
                    emptyList(),
                )
            }
        }

        assertEquals(old.url, repository.getChapterById(old.id)?.url)
        val history = database.historyQueries.getHistoryByChapterUrlAndMangaId(old.url, 1).awaitAsOne()
        assertEquals(50L, history.time_read)
    }

    @Test
    fun `metadata refresh preserves newly persisted progress and clears removed scanlator`() = runTest {
        val stale = repository.addAll(listOf(chapter().copy(scanlator = "Old group"))).single()
        repository.update(ChapterUpdate(stale.id, read = true, bookmark = true, lastPageRead = 20))
        val before = repository.getChapterById(stale.id)!!

        repository.syncChapters(
            emptyList(),
            emptyList(),
            listOf(stale.copy(name = "New metadata", scanlator = null).toSourceChapterUpdate()),
        )

        val after = repository.getChapterById(stale.id)!!
        assertEquals("New metadata", after.name)
        assertNull(after.scanlator)
        assertEquals(true, after.read)
        assertEquals(true, after.bookmark)
        assertEquals(20L, after.lastPageRead)
        assertEquals(before.version, after.version)
    }

    @Test
    fun `partial progress update preserves existing scanlator`() = runTest {
        val old = repository.addAll(listOf(chapter().copy(scanlator = "Group"))).single()
        repository.update(ChapterUpdate(old.id, lastPageRead = 1))
        assertEquals("Group", repository.getChapterById(old.id)?.scanlator)
    }

    @Test
    fun `recently fetched chapters with old upload dates remain in updates`() = runTest {
        val oldUpload = repository.addAll(listOf(chapter().copy(dateUpload = 1, dateFetch = 1000))).single()
        val updates = database.updatesViewQueries.getRecentUpdates(after = 500, limit = 100).awaitAsList()
        assertEquals(listOf(oldUpload.id), updates.map { it.chapterId })
    }

    @Test
    fun `replacement transfers state persisted after the source snapshot`() = runTest {
        val stale = repository.addAll(listOf(chapter().copy(chapterNumber = 7.0, dateFetch = 100))).single()
        val replacement = stale.copy(id = -1, url = "/new", name = "New metadata", dateFetch = 900)
        val memo = JsonObject(mapOf("progress" to JsonPrimitive("current")))
        repository.update(
            ChapterUpdate(stale.id, read = true, bookmark = true, lastPageRead = 19, memo = memo, version = 8),
        )
        val latest = repository.getChapterById(stale.id)!!

        val added = repository.syncChapters(listOf(replacement), listOf(stale.id), emptyList()).single()

        assertNull(repository.getChapterByUrlAndMangaId(stale.url, 1))
        assertEquals("New metadata", added.name)
        assertEquals(latest.read, added.read)
        assertEquals(latest.bookmark, added.bookmark)
        assertEquals(latest.lastPageRead, added.lastPageRead)
        assertEquals(latest.version, added.version)
        assertEquals(latest.memo, added.memo)
        assertEquals(latest.dateFetch, added.dateFetch)
        assertEquals(added, repository.getChapterById(added.id))
    }

    @Test
    fun `replacement respects subsequently cleared read and bookmark flags`() = runTest {
        val stale = repository.addAll(
            listOf(chapter().copy(chapterNumber = 2.0, read = true, bookmark = true, lastPageRead = 9)),
        ).single()
        repository.update(ChapterUpdate(stale.id, read = false, bookmark = false, lastPageRead = 0))

        val added = repository.syncChapters(
            listOf(stale.copy(id = -1, url = "/new")),
            listOf(stale.id),
            emptyList(),
        ).single()

        assertEquals(false, added.read)
        assertEquals(false, added.bookmark)
        assertEquals(0L, added.lastPageRead)
    }

    @Test
    fun `multiple removed editions combine state and preserve earliest fetch date`() = runTest {
        val originalMemo = JsonObject(mapOf("old" to JsonPrimitive("keep")))
        val sourceMemo = JsonObject(mapOf("source" to JsonPrimitive("keep too")))
        val old = repository.addAll(
            listOf(
                chapter().copy(
                    chapterNumber = 3.0,
                    read = true,
                    lastPageRead = 20,
                    dateFetch = 200,
                    version = 5,
                    memo = originalMemo,
                ),
                chapter().copy(
                    url = "/edition",
                    chapterNumber = 3.0,
                    bookmark = true,
                    lastPageRead = 10,
                    dateFetch = 100,
                    version = 9,
                ),
            ),
        )

        val added = repository.syncChapters(
            listOf(chapter().copy(url = "/replacement", chapterNumber = 3.0, dateFetch = 999, memo = sourceMemo)),
            old.map { it.id },
            emptyList(),
        ).single()

        assertEquals(true, added.read)
        assertEquals(true, added.bookmark)
        assertEquals(20L, added.lastPageRead)
        assertEquals(9L, added.version)
        assertEquals(100L, added.dateFetch)
        assertEquals(JsonObject(sourceMemo + originalMemo), added.memo)
    }

    @Test
    fun `unknown chapter numbers never transfer unrelated state`() = runTest {
        val old = repository.addAll(
            listOf(chapter().copy(read = true, bookmark = true, lastPageRead = 20, dateFetch = 100)),
        ).single()
        val replacement = chapter().copy(url = "/unrelated", dateFetch = 999)

        val added = repository.syncChapters(
            listOf(replacement),
            listOf(old.id),
            emptyList(),
            markDuplicateAsRead = true,
        ).single()

        assertEquals(replacement.copy(id = added.id), added)
    }

    @Test
    fun `duplicate read policy uses current state inside the transaction`() = runTest {
        val old = repository.addAll(listOf(chapter().copy(chapterNumber = 4.0))).single()
        repository.update(ChapterUpdate(old.id, read = true))

        val added = repository.syncChapters(
            listOf(chapter().copy(url = "/duplicate", chapterNumber = 4.0)),
            emptyList(),
            emptyList(),
            markDuplicateAsRead = true,
        ).single()

        assertEquals(true, added.read)
    }

    @Test
    fun `nested update failure rolls back insert deletion metadata and cascading history`() = runTest {
        val old = repository.addAll(listOf(chapter())).single()
        val retained = repository.addAll(listOf(chapter().copy(url = "/retained"))).single()
        database.historyQueries.upsert(old.id, Date(1000), 50)

        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                repository.syncChapters(
                    listOf(chapter().copy(url = "/new")),
                    listOf(old.id),
                    listOf(
                        ChapterUpdate(retained.id, name = "Must roll back"),
                        ChapterUpdate(retained.id, mangaId = -999),
                    ),
                )
            }
        }

        assertEquals(old, repository.getChapterById(old.id))
        assertEquals(retained, repository.getChapterById(retained.id))
        assertNull(repository.getChapterByUrlAndMangaId("/new", 1))
        assertEquals(
            50L,
            database.historyQueries.getHistoryByChapterUrlAndMangaId(old.url, 1).awaitAsOne().time_read,
        )
    }

    private fun chapter() = Chapter.create().copy(mangaId = 1, url = "/old", name = "Chapter")
}
