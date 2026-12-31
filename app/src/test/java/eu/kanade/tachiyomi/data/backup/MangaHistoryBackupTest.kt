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
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.backup.RestoreRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga
import java.util.Date
import kotlin.time.Instant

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
            val manga = Manga.create().copy(url = "/manga", title = "Manga", source = 1, language = "en")
            val mangaId = MangaRepositoryImpl(source).insertNetworkManga(listOf(manga)).single().id
            val storedManga = manga.copy(id = mangaId)
            val chapters = ChapterRepositoryImpl(source).updateFromRemote(
                emptyList(),
                listOf(
                    Chapter.create().copy(mangaId = mangaId, url = "/read", name = "Read"),
                    Chapter.create().copy(mangaId = mangaId, url = "/other", name = "Other"),
                ),
                emptyList(),
            )
            source.historyQueries.upsert(Instant.fromEpochMilliseconds(1000), 50, chapters.first().id)

            val creator = creator(source)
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
            source.chapterQueries.removeChaptersWithIds(chapters.map { it.id })

            val chapterRepository = ChapterRepositoryImpl(target)
            val restorer = MangaRestorer(
                restoreRepository = RestoreRepositoryImpl(
                    target,
                    MangaRepositoryImpl(target),
                    chapterRepository,
                    TrackRepositoryImpl(target),
                ),
                getCategories = mockk { coEvery { await() } returns emptyList() },
                fetchInterval = FetchInterval(GetChaptersByMangaId(chapterRepository)),
                sourceManager = mockk(),
            )
            restorer.restore(listOf(backup), emptyList())

            val restored = target.historyQueries.getHistoryByMangaId(1).awaitAsOne()
            assertEquals("/read", chapterRepository.getChapterById(restored.chapter_id)?.url)
            assertEquals(1000L, restored.read_at?.toEpochMilliseconds())
            assertEquals(50L, restored.read_duration)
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
            val manga = Manga.create().copy(url = "/manga", title = "Manga", source = 1, language = "en")
            val storedManga = MangaRepositoryImpl(database).insertNetworkManga(listOf(manga)).single()
            observingDriver.failHistory = true

            assertThrows(IllegalStateException::class.java) {
                kotlinx.coroutines.runBlocking {
                    creator(database)(
                        listOf(storedManga),
                        BackupOptions(chapters = false, history = true, categories = false, tracking = false),
                    ).single()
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
            if (sql.contains("FROM history")) {
                if (failHistory) error("Injected history read failure")
                if (observe) historyTransaction = delegate.currentTransaction()
            }
            if (observe && sql.contains("FROM chapter")) {
                chapterTransaction = delegate.currentTransaction()
            }
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }

    private fun database(driver: SqlDriver) = DatabaseBindings.providesDatabase(driver)

    private fun creator(database: Database) = MangaBackupCreator(
        database,
        MangaRepositoryImpl(database),
        ChapterRepositoryImpl(database),
        mockk(),
        HistoryRepositoryImpl(database),
        TrackRepositoryImpl(database),
    )
}
