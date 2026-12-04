package eu.kanade.tachiyomi.source.builtin.ehentai

import androidx.paging.PagingSource
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.MangaUrlIdentitySource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
import tachiyomi.data.source.BaseSourcePagingSource
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import java.util.Date

class EhGalleryIdentityTest {
    @Test
    fun `legacy gallery URL and canonical URL share identity across official hosts`() {
        val canonical = "/comic/123_abcdef"
        assertEquals(canonical, canonicalEhGalleryUrl("https://e-hentai.org/g/123/abcdef/"))
        assertEquals(canonical, canonicalEhGalleryUrl("https://exhentai.org/g/123/abcdef/?p=1#comments"))
        assertEquals(canonical, canonicalEhGalleryUrl(canonical))
        assertNull(canonicalEhGalleryUrl("/comic/123_other"))
    }

    @Test
    fun `canonical search and favorite imports reuse legacy ID and retain reading and library state`() = runTest {
        withDatabase { database ->
            val repository = MangaRepositoryImpl(database)
            val legacy = repository.insertNetworkManga(
                listOf(manga("https://e-hentai.org/g/123/abcdef/").copy(favorite = true, dateAdded = 1234)),
            ).single()
            repository.update(MangaUpdate(id = legacy.id, notes = "keep my note", viewerFlags = 7))
            val chapterRepository = ChapterRepositoryImpl(database)
            val chapter = chapterRepository.addAll(
                listOf(
                    Chapter.create().copy(
                        mangaId = legacy.id,
                        url = "/comic/123_abcdef/chapter/1",
                        name = "Chapter",
                        read = true,
                        bookmark = true,
                        lastPageRead = 17,
                    ),
                ),
            ).single()
            val savedChapter = chapterRepository.getChapterById(chapter.id)
            assertTrue(savedChapter!!.read)
            assertTrue(savedChapter.bookmark)
            assertEquals(17L, savedChapter.lastPageRead)
            database.historyQueries.upsert(chapter.id, Date(12345), 98)
            val importer = importer(repository)

            val search = importer(manga("/comic/123_abcdef"))
            val favorite = importer(manga("https://exhentai.org/g/123/abcdef/"))

            assertEquals(legacy.id, search.id)
            assertEquals(legacy.id, favorite.id)
            assertEquals(legacy.url, search.url)
            assertTrue(search.favorite)
            assertEquals(1234L, search.dateAdded)
            assertEquals("keep my note", search.notes)
            assertEquals(7L, search.viewerFlags)
            assertEquals(savedChapter, chapterRepository.getChapterById(chapter.id))
            val history = database.historyQueries.getHistoryByChapterUrlAndMangaId(chapter.url, legacy.id).awaitAsOne()
            assertEquals(12345L, history.last_read?.time)
            assertEquals(98L, history.time_read)
            assertEquals(1, database.mangasQueries.getAllManga().awaitAsList().size)
        }
    }

    @Test
    fun `paging deduplicates canonical results even when persistence returns a historical URL`() = runTest {
        withDatabase { database ->
            val repository = MangaRepositoryImpl(database)
            val legacy = repository.insertNetworkManga(
                listOf(manga("https://e-hentai.org/g/123/abcdef/")),
            ).single()
            val source = mockk<Source> { every { id } returns 123L }
            val paging = object : BaseSourcePagingSource({ source }, importer(repository)) {
                override suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage = MangasPage(
                    listOf(
                        SManga.create().apply {
                            url = "/comic/123_abcdef"
                            title = "Gallery"
                        },
                    ),
                    hasNextPage = true,
                )
            }

            val first = paging.load(PagingSource.LoadParams.Refresh<Long>(null, 20, false)) as
                PagingSource.LoadResult.Page<Long, Manga>
            val second = paging.load(PagingSource.LoadParams.Append(2L, 20, false)) as
                PagingSource.LoadResult.Page<Long, Manga>

            assertEquals(listOf(legacy.id), first.data.map { it.id })
            assertTrue(second.data.isEmpty())
            assertEquals(1, database.mangasQueries.getAllManga().awaitAsList().size)
        }
    }

    @Test
    fun `first import uses canonical key and retains unrelated existing galleries`() = runTest {
        withDatabase { database ->
            val repository = MangaRepositoryImpl(database)
            val unrelated = repository.insertNetworkManga(listOf(manga("/comic/456_abcdef"))).single()
            val importer = importer(repository)

            val first = importer(manga("https://e-hentai.org/g/123/abcdef/"))
            val repeat = importer(manga("/comic/123_abcdef"))

            assertEquals("/comic/123_abcdef", first.url)
            assertEquals(first.id, repeat.id)
            assertEquals(unrelated.id, repository.getMangaById(unrelated.id).id)
            assertEquals(2, database.mangasQueries.getAllManga().awaitAsList().size)
        }
    }

    @Test
    fun `preexisting duplicates remain intact and other sources never reuse EH records`() = runTest {
        withDatabase { database ->
            val repository = MangaRepositoryImpl(database)
            val legacy = repository.insertNetworkManga(
                listOf(manga("https://e-hentai.org/g/123/abcdef/").copy(favorite = true)),
            ).single()
            val canonical = repository.insertNetworkManga(listOf(manga("/comic/123_abcdef"))).single()
            val importer = importer(repository)

            assertEquals(legacy.id, importer(manga("/comic/123_abcdef")).id)
            val otherSource = importer(manga("/comic/123_abcdef").copy(source = 999))

            assertEquals(999L, otherSource.source)
            assertEquals(canonical.id, repository.getMangaById(canonical.id).id)
            assertEquals(3, database.mangasQueries.getAllManga().awaitAsList().size)
        }
    }

    private fun importer(repository: MangaRepositoryImpl): NetworkToLocalManga {
        val source = IdentitySource()
        val manager = mockk<SourceManager>()
        coEvery { manager.get(any()) } returns null
        coEvery { manager.get(123) } returns source
        return NetworkToLocalManga(repository, manager)
    }

    private class IdentitySource : Source by mockk<Source>(), MangaUrlIdentitySource {
        override fun canonicalMangaUrl(url: String): String? = canonicalEhGalleryUrl(url)
    }

    private fun manga(url: String) = Manga.create().copy(source = 123, url = url, title = "Gallery")

    private suspend fun withDatabase(block: suspend (Database) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            val database = Database(
                driver,
                Chapters.Adapter(MemoColumnAdapter),
                History.Adapter(DateColumnAdapter),
                Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
            )
            Database.Schema.create(driver).await()
            block(database)
        } finally {
            driver.close()
        }
    }
}
