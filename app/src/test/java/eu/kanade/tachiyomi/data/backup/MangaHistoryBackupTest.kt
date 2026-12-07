package eu.kanade.tachiyomi.data.backup

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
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
import java.util.Date

class MangaHistoryBackupTest {
    @Test
    fun `history without chapters option survives restoration into an empty database`() = runTest {
        val sourceDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val targetDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            val observingDriver = SnapshotDriver(sourceDriver)
            val source = database(observingDriver)
            val target = database(targetDriver)
            Database.Schema.create(sourceDriver).await()
            Database.Schema.create(targetDriver).await()
            val manga = Manga.create().copy(url = "/manga", title = "Manga", source = 1)
            val mangaId = MangaRepositoryImpl(source).insertNetworkManga(listOf(manga)).single().id
            val storedManga = manga.copy(id = mangaId)
            val chapters = ChapterRepositoryImpl(source).addAll(
                listOf(
                    Chapter.create().copy(mangaId = mangaId, url = "/read", name = "Read"),
                    Chapter.create().copy(mangaId = mangaId, url = "/other", name = "Other"),
                ),
            )
            source.historyQueries.upsert(chapters.first().id, Date(1000), 50)

            val creator = MangaBackupCreator(source, mockk())
            observingDriver.observe = true
            val backup = creator(
                listOf(storedManga),
                BackupOptions(chapters = false, history = true, categories = false, tracking = false),
            ).single()
            assertEquals(listOf("/read"), backup.chapters.map { it.url })
            assertEquals(listOf("/read"), backup.history.map { it.url })
            assertNotNull(observingDriver.chapterTransaction)
            assertSame(observingDriver.chapterTransaction, observingDriver.historyTransaction)

            // Mutating the source after the snapshot cannot remove exported history dependencies.
            observingDriver.observe = false
            source.chaptersQueries.removeChaptersWithIds(chapters.map { it.id })

            val interval = mockk<FetchInterval> {
                every { getWindow(any(), any()) } returns (0L to 0L)
            }
            val restorer = MangaRestorer(
                database = target,
                getCategories = mockk { coEvery { await() } returns emptyList() },
                getMangaByUrlAndSourceId = mockk { coEvery { await(any(), any()) } returns null },
                getChaptersByMangaId = GetChaptersByMangaId(ChapterRepositoryImpl(target)),
                updateManga = mockk(relaxed = true),
                getTracks = mockk { coEvery { await(any()) } returns emptyList() },
                insertTrack = mockk(),
                fetchInterval = interval,
            )
            restorer.restore(backup, emptyList())

            val restored = target.historyQueries.getHistoryByChapterUrlAndMangaId("/read", 1).awaitAsOne()
            assertEquals(1000L, restored.last_read?.time)
            assertEquals(50L, restored.time_read)
        } finally {
            sourceDriver.close()
            targetDriver.close()
        }
    }

    @Test
    fun `history query failure propagates instead of producing a partial backup`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            val observingDriver = SnapshotDriver(driver)
            val database = database(observingDriver)
            Database.Schema.create(driver).await()
            val manga = Manga.create().copy(url = "/manga", title = "Manga", source = 1)
            val storedManga = MangaRepositoryImpl(database).insertNetworkManga(listOf(manga)).single()
            observingDriver.failHistory = true

            assertThrows(IllegalStateException::class.java) {
                kotlinx.coroutines.runBlocking {
                    MangaBackupCreator(database, mockk())(
                        listOf(storedManga),
                        BackupOptions(chapters = false, history = true, categories = false, tracking = false),
                    )
                }
            }
        } finally {
            driver.close()
        }
    }

    private class SnapshotDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        var observe = false
        var failHistory = false
        var chapterTransaction: Transacter.Transaction? = null
        var historyTransaction: Transacter.Transaction? = null

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            if (sql.contains("FROM history H")) {
                if (failHistory) error("Injected history read failure")
                if (observe) historyTransaction = delegate.currentTransaction()
            }
            if (observe && sql.contains("FROM chapters C")) {
                chapterTransaction = delegate.currentTransaction()
            }
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }

    private fun database(driver: SqlDriver) = Database(
        driver,
        Chapters.Adapter(MemoColumnAdapter),
        History.Adapter(DateColumnAdapter),
        Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
    )
}
