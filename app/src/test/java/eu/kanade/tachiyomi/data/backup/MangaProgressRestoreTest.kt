package eu.kanade.tachiyomi.data.backup

import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga

class MangaProgressRestoreTest {
    @Test
    fun `restoring old backup cannot roll back unfinished chapter state`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            val database = Database(
                driver,
                Chapters.Adapter(MemoColumnAdapter),
                History.Adapter(DateColumnAdapter),
                Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
            )
            Database.Schema.create(driver).await()
            val manga = MangaRepositoryImpl(database).insertNetworkManga(
                listOf(Manga.create().copy(source = 1, url = "/manga", title = "Manga")),
            ).single()
            val memo = JsonObject(mapOf("note" to JsonPrimitive("local note")))
            val chapter = ChapterRepositoryImpl(database).addAll(
                listOf(
                    Chapter.create().copy(
                        mangaId = manga.id,
                        url = "/chapter",
                        lastPageRead = 35,
                        version = 20,
                        memo = memo,
                    ),
                ),
            ).single()
            val backup = BackupManga(source = 1, url = "/manga", title = "Manga").apply {
                chapters = listOf(BackupChapter("/chapter", "Old name", lastPageRead = 5, version = 2))
            }
            val restorer = MangaRestorer(
                database,
                getCategories = mockk { coEvery { await() } returns emptyList() },
                getMangaByUrlAndSourceId = mockk { coEvery { await(any(), any()) } returns manga },
                getChaptersByMangaId = GetChaptersByMangaId(ChapterRepositoryImpl(database)),
                updateManga = mockk(relaxed = true),
                getTracks = mockk { coEvery { await(any()) } returns emptyList() },
                insertTrack = mockk(),
                fetchInterval = mockk<FetchInterval> { every { getWindow(any(), any()) } returns (0L to 0L) },
            )

            restorer.restore(backup, emptyList())
            val restored = database.chaptersQueries.getChapterById(chapter.id).awaitAsOne()
            assertEquals(35L, restored.last_page_read)
            assertEquals(20L, restored.version)
            assertEquals(memo, restored.memo)

            // Restoring flags still unions read/bookmark, without importing stale progress/memo.
            backup.chapters.single().apply {
                read = true
                bookmark = true
            }
            restorer.restore(backup, emptyList())
            val withFlags = database.chaptersQueries.getChapterById(chapter.id).awaitAsOne()
            assertTrue(withFlags.read)
            assertTrue(withFlags.bookmark)
            assertEquals(35L, withFlags.last_page_read)
            assertTrue(withFlags.version >= 20)
            assertEquals(memo, withFlags.memo)
        } finally {
            driver.close()
        }
    }
}
