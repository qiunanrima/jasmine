package eu.kanade.tachiyomi.data.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.backup.RestoreRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga

class MangaProgressRestoreTest {
    @Test
    fun `restoring old backup cannot roll back unfinished chapter state`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            val chapters = ChapterRepositoryImpl(database)
            val mangas = MangaRepositoryImpl(database)
            Database.Schema.create(driver).await()
            val manga = mangas.insertNetworkManga(
                listOf(Manga.create().copy(source = 1, url = "/manga", title = "Manga")),
            ).single()
            val memo = JsonObject(mapOf("note" to JsonPrimitive("local note")))
            val chapter = chapters.updateFromRemote(
                emptyList(),
                listOf(
                    Chapter.create().copy(
                        mangaId = manga.id,
                        url = "/chapter",
                        lastPageRead = 35,
                        memo = memo,
                    ),
                ),
                emptyList(),
            ).single()
            val backup = BackupManga(language = "en", source = 1, url = "/manga", title = "Manga").apply {
                this.chapters = listOf(BackupChapter("/chapter", "Old name", lastPageRead = 5))
            }
            val restorer = MangaRestorer(
                restoreRepository = RestoreRepositoryImpl(database, mangas, chapters, TrackRepositoryImpl(database)),
                getCategories = mockk { coEvery { await() } returns emptyList() },
                fetchInterval = FetchInterval(GetChaptersByMangaId(chapters)),
                sourceManager = mockk(),
            )

            restorer.restore(listOf(backup), emptyList())
            val restored = chapters.getChapterById(chapter.id)!!
            assertEquals(35, restored.lastPageRead)
            assertEquals(memo, restored.memo)

            // Restoring flags still unions read/bookmark, without importing stale progress/memo.
            backup.chapters.single().apply {
                read = true
                bookmark = true
            }
            restorer.restore(listOf(backup), emptyList())
            val withFlags = chapters.getChapterById(chapter.id)!!
            assertTrue(withFlags.read)
            assertTrue(withFlags.bookmark)
            assertEquals(35, withFlags.lastPageRead)
            assertEquals(memo, withFlags.memo)
        } finally {
            driver.close()
        }
    }
}
