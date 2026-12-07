package tachiyomi.data.chapter

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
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
    fun `successful replacement transfers real history date and accumulated duration`() = runTest {
        val old = repository.addAll(listOf(chapter().copy(chapterNumber = 7.0))).single()
        database.historyQueries.upsert(old.id, Date(1000), 50)
        database.historyQueries.upsert(old.id, Date(2000), 25)

        val added = repository.syncChapters(
            listOf(chapter().copy(url = "/new", chapterNumber = 7.0)),
            listOf(old.id),
            emptyList(),
        ).single()

        val history = database.historyQueries.getHistoryByChapterUrlAndMangaId(added.url, 1).awaitAsOne()
        assertEquals(added.id, history.chapter_id)
        assertEquals(Date(2000), history.last_read)
        assertEquals(75L, history.time_read)
        assertEquals(75L, database.historyQueries.getReadDuration().awaitAsOne())
        assertNull(repository.getChapterById(old.id))
    }

    @Test
    fun `multiple replacement editions preserve history once with latest read date`() = runTest {
        val old = repository.addAll(
            listOf(
                chapter().copy(chapterNumber = 3.0),
                chapter().copy(url = "/edition", chapterNumber = 3.0),
            ),
        )
        database.historyQueries.upsert(old[0].id, Date(3000), 50)
        database.historyQueries.upsert(old[1].id, Date(1000), 25)

        repository.syncChapters(
            listOf(
                chapter().copy(url = "/new", chapterNumber = 3.0),
                chapter().copy(url = "/new-edition", chapterNumber = 3.0),
            ),
            old.map { it.id },
            emptyList(),
        )

        val histories = database.historyQueries.getHistoryByMangaId(1).awaitAsList()
        assertEquals(1, histories.size)
        assertEquals(Date(3000), histories.single().last_read)
        assertEquals(75L, database.historyQueries.getReadDuration().awaitAsOne())
    }

    @Test
    fun `replacement does not synthesize history for an unread chapter`() = runTest {
        val old = repository.addAll(listOf(chapter().copy(chapterNumber = 1.0))).single()
        repository.syncChapters(
            listOf(chapter().copy(url = "/new", chapterNumber = 1.0)),
            listOf(old.id),
            emptyList(),
        )
        assertEquals(emptyList<Any>(), database.historyQueries.getHistoryByMangaId(1).awaitAsList())
    }

    @Test
    fun `deleted maximum chapter ID is never reused by a new chapter`() = runTest {
        val old = repository.addAll(listOf(chapter())).single()
        repository.removeChaptersWithIds(listOf(old.id))
        val added = repository.addAll(listOf(chapter().copy(url = "/unrelated"))).single()

        repository.update(ChapterUpdate(old.id, read = true, lastPageRead = 17))

        assertEquals(true, added.id > old.id)
        assertNull(repository.getChapterById(old.id))
        assertEquals(false, repository.getChapterById(added.id)?.read)
        assertEquals(0L, repository.getChapterById(added.id)?.lastPageRead)
    }

    @Test
    fun `overlapping refreshes recheck stale additions and return only inserted chapters`() = runTest {
        val old = repository.addAll(listOf(chapter().copy(chapterNumber = 1.0))).single()
        database.historyQueries.upsert(old.id, Date(1000), 50)
        val plan = listOf(chapter().copy(url = "/new", chapterNumber = 1.0))
        val firstCommitted = CompletableDeferred<Unit>()
        val first = async {
            repository.syncChapters(plan, listOf(old.id), emptyList()).also { firstCommitted.complete(Unit) }
        }
        val second = async {
            // Both refreshes planned from the same snapshot; commit the second stale plan last.
            firstCommitted.await()
            repository.syncChapters(plan, listOf(old.id), emptyList())
        }

        assertEquals(1, first.await().size)
        assertEquals(emptyList<Chapter>(), second.await())
        assertEquals(listOf("/new"), repository.getChapterByMangaId(1).map { it.url })
        assertEquals(50L, database.historyQueries.getReadDuration().awaitAsOne())
    }

    @Test
    fun `refresh deduplicates repeated URLs within its own batch`() = runTest {
        val planned = chapter().copy(url = "/new")
        val added = repository.syncChapters(listOf(planned, planned), emptyList(), emptyList())
        assertEquals(1, added.size)
        assertEquals(1, repository.getChapterByMangaId(1).size)
    }

    @Test
    fun `replacement URL inserted since planning retains identity state and both histories`() = runTest {
        val old = repository.addAll(
            listOf(chapter().copy(chapterNumber = 1.0, read = true, lastPageRead = 17, dateFetch = 100)),
        ).single()
        val planned = chapter().copy(url = "/new", chapterNumber = 1.0, dateFetch = 200)
        val existing = repository.addAll(listOf(planned.copy(bookmark = true, lastPageRead = 30))).single()
        database.historyQueries.upsert(old.id, Date(1000), 50)
        database.historyQueries.upsert(existing.id, Date(2000), 10)

        val added = repository.syncChapters(listOf(planned), listOf(old.id), emptyList())

        assertEquals(emptyList<Chapter>(), added)
        val retained = repository.getChapterByUrlAndMangaId("/new", 1)!!
        assertEquals(existing.id, retained.id)
        assertEquals(true, retained.read)
        assertEquals(true, retained.bookmark)
        assertEquals(30L, retained.lastPageRead)
        assertEquals(100L, retained.dateFetch)
        assertEquals(60L, database.historyQueries.getReadDuration().awaitAsOne())
        assertEquals(Date(2000), database.historyQueries.getHistoryByMangaId(1).awaitAsOne().last_read)
    }

    @Test
    fun `migration merges latest progress and bookmarks without copying stale metadata`() = runTest {
        val target = repository.addAll(listOf(chapter().copy(bookmark = true))).single()
        repository.update(ChapterUpdate(target.id, read = true, lastPageRead = 30))
        val current = repository.getChapterById(target.id)!!

        repository.mergeProgress(
            listOf(
                ChapterUpdate(target.id, read = false, bookmark = false, lastPageRead = 5, name = "Stale", version = 0),
            ),
        )

        assertEquals(current, repository.getChapterById(target.id))
        repository.mergeProgress(listOf(ChapterUpdate(target.id, lastPageRead = 40)))
        val merged = repository.getChapterById(target.id)!!
        assertEquals(true, merged.read)
        assertEquals(true, merged.bookmark)
        assertEquals(40L, merged.lastPageRead)
        assertEquals(current.version + 1, merged.version)
        assertEquals(current.name, merged.name)
    }

    @Test
    fun `migration merges flags and ignores deleted chapter IDs`() = runTest {
        val target = repository.addAll(listOf(chapter())).single()
        repository.mergeProgress(
            listOf(
                ChapterUpdate(-999, read = true),
                ChapterUpdate(target.id, read = true, bookmark = true, lastPageRead = 7),
            ),
        )
        val merged = repository.getChapterById(target.id)!!
        assertEquals(true, merged.read)
        assertEquals(true, merged.bookmark)
        assertEquals(7L, merged.lastPageRead)
    }

    @Test
    fun `migration batch failure rolls back earlier progress merges`() = runTest {
        val targets = repository.addAll(listOf(chapter(), chapter().copy(url = "/other")))
        driver.execute(
            null,
            """
            CREATE TRIGGER fail_migration_update BEFORE UPDATE ON chapters
            WHEN new.url = '/other' BEGIN SELECT RAISE(ABORT, 'Injected failure'); END
            """.trimIndent(),
            0,
        ).await()
        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                repository.mergeProgress(targets.map { ChapterUpdate(it.id, read = true) })
            }
        }
        assertEquals(targets, repository.getChapterByMangaId(1))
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
        val old = repository.addAll(listOf(chapter().copy(chapterNumber = 1.0))).single()
        val retained = repository.addAll(listOf(chapter().copy(url = "/retained"))).single()
        database.historyQueries.upsert(old.id, Date(1000), 50)

        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                repository.syncChapters(
                    listOf(chapter().copy(url = "/new", chapterNumber = 1.0)),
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
