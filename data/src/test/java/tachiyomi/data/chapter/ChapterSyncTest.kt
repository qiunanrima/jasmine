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
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterRemoteUpdate
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.model.toRemoteUpdate
import kotlin.time.Instant

class ChapterSyncTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val database = DatabaseBindings.providesDatabase(driver)
    private val repository = ChapterRepositoryImpl(database)

    @BeforeEach
    fun setUp() = runTest {
        driver.execute(null, "PRAGMA foreign_keys=ON", 0).await()
        Database.Schema.create(driver).await()
        driver.execute(
            null,
            """
            INSERT INTO manga(id,source_id,remote_url,remote_title,remote_status,remote_update_strategy,
                remote_memo,remote_alt_titles,remote_external_links,remote_extra_info,remote_trackers,remote_stats,
                user_favorite_at,user_notes,user_reader_flags,user_chapter_flags,state_chapter_fetch_interval,state_initialized)
            VALUES(1,1,'/manga','Manga',0,0,X'7B7D','[]','[]','[]','{}','{}',0,'',0,0,0,1)
            """.trimIndent(),
            0,
        ).await()
    }

    @AfterEach
    fun tearDown() = driver.close()

    @Test
    fun `failed replacement rolls back deleted chapters and cascading history`() = runTest {
        val old = insert(listOf(chapter())).single()
        database.historyQueries.upsert(Instant.fromEpochMilliseconds(1000), 50, old.id)

        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                sync(
                    listOf(chapter().copy(mangaId = -999, url = "/new")),
                    listOf(old.id),
                    emptyList(),
                )
            }
        }

        assertEquals(old.url, repository.getChapterById(old.id)?.url)
        val history = database.historyQueries.getHistoryByMangaId(1).awaitAsOne()
        assertEquals(50L, history.read_duration)
    }

    @Test
    fun `metadata refresh preserves newly persisted progress and clears removed scanlator`() = runTest {
        val stale = insert(listOf(chapter().copy(scanlators = listOf("Old group")))).single()
        repository.update(
            ChapterUpdate(stale.id) {
                read = true
                bookmark = true
                lastPageRead = 20
            },
        )

        sync(
            emptyList(),
            emptyList(),
            listOf(stale.copy(name = "New metadata", scanlators = emptyList()).toRemoteUpdate()),
        )

        val after = repository.getChapterById(stale.id)!!
        assertEquals("New metadata", after.name)
        assertNull(after.scanlator)
        assertEquals(true, after.read)
        assertEquals(true, after.bookmark)
        assertEquals(20, after.lastPageRead)
    }

    @Test
    fun `partial progress update preserves existing scanlator`() = runTest {
        val old = insert(listOf(chapter().copy(scanlators = listOf("Group")))).single()
        repository.update(
            ChapterUpdate(old.id) {
                lastPageRead = 1
            },
        )
        assertEquals("Group", repository.getChapterById(old.id)?.scanlator)
    }

    @Test
    fun `recently fetched chapters with old upload dates remain in updates`() = runTest {
        val oldUpload = insert(
            listOf(
                chapter().copy(
                    dateUpload = Instant.fromEpochMilliseconds(1),
                    dateFetch = Instant.fromEpochMilliseconds(1000),
                ),
            ),
        ).single()
        val updates = database.updatesViewQueries.getUnreadUpdates(
            after = Instant.fromEpochMilliseconds(500),
            limit = 100,
        ).awaitAsList()
        assertEquals(listOf(oldUpload.id), updates.map { it.chapterId })
    }

    @Test
    fun `replacement transfers state persisted after the source snapshot`() = runTest {
        val stale = insert(
            listOf(chapter().copy(number = "7", dateFetch = Instant.fromEpochMilliseconds(100))),
        ).single()
        val replacement = stale.copy(
            id = -1,
            url = "/new",
            name = "New metadata",
            dateFetch = Instant.fromEpochMilliseconds(900),
        )
        val memo = JsonObject(mapOf("progress" to JsonPrimitive("current")))
        repository.update(
            ChapterUpdate(stale.id) {
                read = true
                bookmark = true
                lastPageRead = 19
            },
        )
        sync(emptyList(), emptyList(), listOf(stale.copy(memo = memo).toRemoteUpdate()))
        val latest = repository.getChapterById(stale.id)!!

        val added = sync(listOf(replacement), listOf(stale.id), emptyList()).single()

        assertNull(repository.getChapterByUrlAndMangaId(stale.url, 1))
        assertEquals("New metadata", added.name)
        assertEquals(latest.read, added.read)
        assertEquals(latest.bookmark, added.bookmark)
        assertEquals(latest.lastPageRead, added.lastPageRead)
        assertEquals(latest.memo, added.memo)
        assertEquals(latest.dateFetch, added.dateFetch)
        assertEquals(added, repository.getChapterById(added.id))
    }

    @Test
    fun `successful replacement transfers real history date and accumulated duration`() = runTest {
        val old = insert(listOf(chapter().copy(number = "7"))).single()
        database.historyQueries.upsert(Instant.fromEpochMilliseconds(1000), 50, old.id)
        database.historyQueries.upsert(Instant.fromEpochMilliseconds(2000), 25, old.id)

        val added = sync(
            listOf(chapter().copy(url = "/new", number = "7")),
            listOf(old.id),
            emptyList(),
        ).single()

        val history = database.historyQueries.getHistoryByMangaId(1).awaitAsOne()
        assertEquals(added.id, history.chapter_id)
        assertEquals(Instant.fromEpochMilliseconds(2000), history.read_at)
        assertEquals(75L, history.read_duration)
        assertEquals(75L, database.historyQueries.getReadDuration().awaitAsOne())
        assertNull(repository.getChapterById(old.id))
    }

    @Test
    fun `multiple replacement editions preserve history once with latest read date`() = runTest {
        val old = insert(
            listOf(
                chapter().copy(number = "3"),
                chapter().copy(url = "/edition", number = "3"),
            ),
        )
        database.historyQueries.upsert(Instant.fromEpochMilliseconds(3000), 50, old[0].id)
        database.historyQueries.upsert(Instant.fromEpochMilliseconds(1000), 25, old[1].id)

        sync(
            listOf(
                chapter().copy(url = "/new", number = "3"),
                chapter().copy(url = "/new-edition", number = "3"),
            ),
            old.map { it.id },
            emptyList(),
        )

        val histories = database.historyQueries.getHistoryByMangaId(1).awaitAsList()
        assertEquals(1, histories.size)
        assertEquals(Instant.fromEpochMilliseconds(3000), histories.single().read_at)
        assertEquals(75L, database.historyQueries.getReadDuration().awaitAsOne())
    }

    @Test
    fun `replacement does not synthesize history for an unread chapter`() = runTest {
        val old = insert(listOf(chapter().copy(number = "1"))).single()
        sync(
            listOf(chapter().copy(url = "/new", number = "1")),
            listOf(old.id),
            emptyList(),
        )
        assertEquals(emptyList<Any>(), database.historyQueries.getHistoryByMangaId(1).awaitAsList())
    }

    @Test
    fun `deleted maximum chapter ID is never reused by a new chapter`() = runTest {
        val old = insert(listOf(chapter())).single()
        sync(emptyList(), listOf(old.id), emptyList())
        val added = insert(listOf(chapter().copy(url = "/unrelated"))).single()

        repository.update(
            ChapterUpdate(old.id) {
                read = true
                lastPageRead = 17
            },
        )

        assertEquals(true, added.id > old.id)
        assertNull(repository.getChapterById(old.id))
        assertEquals(false, repository.getChapterById(added.id)?.read)
        assertEquals(0, repository.getChapterById(added.id)?.lastPageRead)
    }

    @Test
    fun `overlapping refreshes recheck stale additions and return only inserted chapters`() = runTest {
        val old = insert(listOf(chapter().copy(number = "1"))).single()
        database.historyQueries.upsert(Instant.fromEpochMilliseconds(1000), 50, old.id)
        val plan = listOf(chapter().copy(url = "/new", number = "1"))
        val firstCommitted = CompletableDeferred<Unit>()
        val first = async {
            sync(plan, listOf(old.id), emptyList()).also { firstCommitted.complete(Unit) }
        }
        val second = async {
            // Both refreshes planned from the same snapshot; commit the second stale plan last.
            firstCommitted.await()
            sync(plan, listOf(old.id), emptyList())
        }

        assertEquals(1, first.await().size)
        assertEquals(emptyList<Chapter>(), second.await())
        assertEquals(listOf("/new"), repository.getChapterByMangaId(1).map { it.url })
        assertEquals(50L, database.historyQueries.getReadDuration().awaitAsOne())
    }

    @Test
    fun `refresh deduplicates repeated URLs within its own batch`() = runTest {
        val planned = chapter().copy(url = "/new")
        val added = sync(listOf(planned, planned), emptyList(), emptyList())
        assertEquals(1, added.size)
        assertEquals(1, repository.getChapterByMangaId(1).size)
    }

    @Test
    fun `replacement URL inserted since planning retains identity state and both histories`() = runTest {
        val old = insert(
            listOf(
                chapter().copy(
                    number = "1",
                    read = true,
                    lastPageRead = 17,
                    dateFetch = Instant.fromEpochMilliseconds(100),
                ),
            ),
        ).single()
        val planned = chapter().copy(url = "/new", number = "1", dateFetch = Instant.fromEpochMilliseconds(200))
        val existing = insert(listOf(planned.copy(bookmark = true, lastPageRead = 30))).single()
        database.historyQueries.upsert(Instant.fromEpochMilliseconds(1000), 50, old.id)
        database.historyQueries.upsert(Instant.fromEpochMilliseconds(2000), 10, existing.id)

        val added = sync(listOf(planned), listOf(old.id), emptyList())

        assertEquals(emptyList<Chapter>(), added)
        val retained = repository.getChapterByUrlAndMangaId("/new", 1)!!
        assertEquals(existing.id, retained.id)
        assertEquals(true, retained.read)
        assertEquals(true, retained.bookmark)
        assertEquals(30, retained.lastPageRead)
        assertEquals(Instant.fromEpochMilliseconds(100), retained.dateFetch)
        assertEquals(60L, database.historyQueries.getReadDuration().awaitAsOne())
        assertEquals(
            Instant.fromEpochMilliseconds(2000),
            database.historyQueries.getHistoryByMangaId(1).awaitAsOne().read_at,
        )
    }

    @Test
    fun `migration merges latest progress and bookmarks without copying stale metadata`() = runTest {
        val target = insert(listOf(chapter().copy(bookmark = true))).single()
        repository.update(
            ChapterUpdate(target.id) {
                read = true
                lastPageRead = 30
            },
        )
        val current = repository.getChapterById(target.id)!!

        repository.mergeProgress(
            listOf(
                ChapterUpdate(target.id) {
                    read = false
                    bookmark = false
                    lastPageRead = 5
                },
            ),
        )

        assertEquals(current, repository.getChapterById(target.id))
        repository.mergeProgress(
            listOf(
                ChapterUpdate(target.id) {
                    lastPageRead = 40
                },
            ),
        )
        val merged = repository.getChapterById(target.id)!!
        assertEquals(true, merged.read)
        assertEquals(true, merged.bookmark)
        assertEquals(40, merged.lastPageRead)
        assertEquals(current.name, merged.name)
    }

    @Test
    fun `migration merges flags and ignores deleted chapter IDs`() = runTest {
        val target = insert(listOf(chapter())).single()
        repository.mergeProgress(
            listOf(
                ChapterUpdate(-999) {
                    read = true
                },
                ChapterUpdate(target.id) {
                    read = true
                    bookmark = true
                    lastPageRead = 7
                },
            ),
        )
        val merged = repository.getChapterById(target.id)!!
        assertEquals(true, merged.read)
        assertEquals(true, merged.bookmark)
        assertEquals(7, merged.lastPageRead)
    }

    @Test
    fun `migration batch failure rolls back earlier progress merges`() = runTest {
        val targets = insert(listOf(chapter(), chapter().copy(url = "/other")))
        driver.execute(
            null,
            """
            CREATE TRIGGER fail_migration_update BEFORE UPDATE ON chapter
            WHEN new.remote_url = '/other' BEGIN SELECT RAISE(ABORT, 'Injected failure'); END
            """.trimIndent(),
            0,
        ).await()
        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                repository.mergeProgress(
                    targets.map {
                        ChapterUpdate(it.id) {
                            read = true
                        }
                    },
                )
            }
        }
        assertEquals(targets, repository.getChapterByMangaId(1))
    }

    @Test
    fun `replacement respects subsequently cleared read and bookmark flags`() = runTest {
        val stale = insert(
            listOf(chapter().copy(number = "2", read = true, bookmark = true, lastPageRead = 9)),
        ).single()
        repository.update(
            ChapterUpdate(stale.id) {
                read = false
                bookmark = false
                lastPageRead = 0
            },
        )

        val added = sync(
            listOf(stale.copy(id = -1, url = "/new")),
            listOf(stale.id),
            emptyList(),
        ).single()

        assertEquals(false, added.read)
        assertEquals(false, added.bookmark)
        assertEquals(0, added.lastPageRead)
    }

    @Test
    fun `multiple removed editions combine state and preserve earliest fetch date`() = runTest {
        val originalMemo = JsonObject(mapOf("old" to JsonPrimitive("keep")))
        val sourceMemo = JsonObject(mapOf("source" to JsonPrimitive("keep too")))
        val old = insert(
            listOf(
                chapter().copy(
                    number = "3",
                    read = true,
                    lastPageRead = 20,
                    dateFetch = Instant.fromEpochMilliseconds(200),
                    memo = originalMemo,
                ),
                chapter().copy(
                    url = "/edition",
                    number = "3",
                    bookmark = true,
                    lastPageRead = 10,
                    dateFetch = Instant.fromEpochMilliseconds(100),
                ),
            ),
        )

        val added = sync(
            listOf(
                chapter().copy(
                    url = "/replacement",
                    number = "3",
                    dateFetch = Instant.fromEpochMilliseconds(999),
                    memo = sourceMemo,
                ),
            ),
            old.map { it.id },
            emptyList(),
        ).single()

        assertEquals(true, added.read)
        assertEquals(true, added.bookmark)
        assertEquals(20, added.lastPageRead)
        assertEquals(Instant.fromEpochMilliseconds(100), added.dateFetch)
        assertEquals(JsonObject(sourceMemo + originalMemo), added.memo)
    }

    @Test
    fun `unknown chapter numbers never transfer unrelated state`() = runTest {
        val old = insert(
            listOf(
                chapter().copy(
                    read = true,
                    bookmark = true,
                    lastPageRead = 20,
                    dateFetch = Instant.fromEpochMilliseconds(100),
                ),
            ),
        ).single()
        val replacement = chapter().copy(url = "/unrelated", dateFetch = Instant.fromEpochMilliseconds(999))

        val added = sync(
            listOf(replacement),
            listOf(old.id),
            emptyList(),
            markDuplicateAsRead = true,
        ).single()

        assertEquals(replacement.copy(id = added.id), added)
    }

    @Test
    fun `duplicate read policy uses current state inside the transaction`() = runTest {
        val old = insert(listOf(chapter().copy(number = "4"))).single()
        repository.update(
            ChapterUpdate(old.id) {
                read = true
            },
        )

        val added = sync(
            listOf(chapter().copy(url = "/duplicate", number = "4")),
            emptyList(),
            emptyList(),
            markDuplicateAsRead = true,
        ).single()

        assertEquals(true, added.read)
    }

    @Test
    fun `nested update failure rolls back insert deletion metadata and cascading history`() = runTest {
        val old = insert(listOf(chapter().copy(number = "1"))).single()
        val retained = insert(listOf(chapter().copy(url = "/retained"))).single()
        database.historyQueries.upsert(Instant.fromEpochMilliseconds(1000), 50, old.id)

        driver.execute(
            null,
            """
            CREATE TRIGGER fail_metadata BEFORE UPDATE ON chapter
            WHEN new.remote_name = 'Trigger failure' BEGIN SELECT RAISE(ABORT, 'Injected failure'); END
            """.trimIndent(),
            0,
        ).await()
        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                sync(
                    listOf(chapter().copy(url = "/new", number = "1")),
                    listOf(old.id),
                    listOf(
                        retained.copy(name = "Must roll back").toRemoteUpdate(),
                        retained.copy(name = "Trigger failure").toRemoteUpdate(),
                    ),
                )
            }
        }

        assertEquals(old, repository.getChapterById(old.id))
        assertEquals(retained, repository.getChapterById(retained.id))
        assertNull(repository.getChapterByUrlAndMangaId("/new", 1))
        assertEquals(
            50L,
            database.historyQueries.getHistoryByMangaId(1).awaitAsOne().read_duration,
        )
    }

    private suspend fun insert(chapters: List<Chapter>) = repository.updateFromRemote(
        emptyList(),
        chapters,
        emptyList(),
    )

    private suspend fun sync(
        chapters: List<Chapter>,
        removed: List<Long>,
        updated: List<ChapterRemoteUpdate>,
        markDuplicateAsRead: Boolean = false,
    ) = repository.updateFromRemote(removed, chapters, updated, markDuplicateAsRead)

    private fun chapter() = Chapter.create().copy(mangaId = 1, url = "/old", name = "Chapter")
}
