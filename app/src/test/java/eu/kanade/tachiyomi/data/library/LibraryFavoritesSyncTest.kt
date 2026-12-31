package eu.kanade.tachiyomi.data.library

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.source.builtin.base.AlignedPageResult
import eu.kanade.tachiyomi.source.builtin.base.BaseAlignedMangaSource
import eu.kanade.tachiyomi.source.model.SManga
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import java.io.IOException
import kotlin.time.Instant

class LibraryFavoritesSyncTest {
    private val manager = mockk<SourceManager>()
    private val source = mockk<BaseAlignedMangaSource>()
    private val categories = mockk<GetCategories>()
    private val createCategory = mockk<CreateCategoryWithName>()
    private val setCategories = mockk<SetMangaCategories>(relaxed = true)
    private val importer = mockk<NetworkToLocalManga>()
    private val update = mockk<UpdateManga>()
    private val library = mockk<GetLibraryManga>()
    private val category = Category(10, "EH", 0, 0)
    private val sync =
        LibraryFavoritesSync(manager, categories, createCategory, setCategories, importer, update, library)

    @BeforeEach
    fun setUp() {
        coEvery { manager.getOnlineSources() } returns listOf(source)
        coEvery { manager.get(any()) } returns source
        every { source.id } returns 123L
        every { source.name } returns "EH"
        every { source.supportsFavorites } returns true
        every { source.isUserLoggedIn } returns true
        every { source.extractComicId(any()) } answers {
            firstArg<String>().substringAfter("/comic/").let { url ->
                Regex("/g/(\\d+)/([a-f0-9]+)").find(url)?.let { "${it.groupValues[1]}_${it.groupValues[2]}" } ?: url
            }
        }
        coEvery { categories.await() } returns listOf(category)
        coEvery { library.await() } returns emptyList()
        coEvery { importer(any<Manga>()) } answers
            { firstArg<Manga>().copy(id = 55, favoriteAt = Instant.fromEpochMilliseconds(1)) }
    }

    private fun remote(id: String) = SManga.create().apply {
        url = "/comic/$id"
        title = id
    }

    private fun local(url: String) = LibraryManga(
        Manga.create().copy(
            id = 1,
            source = 123,
            url = url,
            title = url,
            favoriteAt = Instant.fromEpochMilliseconds(1),
        ),
        listOf(category.id),
        0,
        0,
        0,
        null,
        null,
        null,
    )

    @Test
    fun `remote existing favorite on later page is never added again despite URL differences`() = runBlocking {
        coEvery { library.await() } returns
            listOf(local("https://e-hentai.org/g/123/abcdef/"), local("/comic/456_abcdef"))
        coEvery { source.fetchFavoriteComics(1) } returns AlignedPageResult(listOf(remote("999_abcdef")), true)
        coEvery { source.fetchFavoriteComics(2) } returns AlignedPageResult(listOf(remote("123_abcdef")), false)
        coEvery { source.addFavoriteComic("/comic/456_abcdef") } returns Result.success(Unit)

        val result = sync.syncAll()

        assertEquals(1, result.uploaded)
        assertEquals(emptyList<LibraryFavoritesSync.SyncFailure>(), result.failures)
        coVerify(exactly = 0) { val _ = source.addFavoriteComic("https://e-hentai.org/g/123/abcdef/") }
        coVerify(exactly = 1) { val _ = source.addFavoriteComic("/comic/456_abcdef") }
    }

    @Test
    fun `pagination failure stops all uploads and is reported`() = runBlocking {
        coEvery { library.await() } returns listOf(local("/comic/123_abcdef"))
        coEvery { source.fetchFavoriteComics(1) } returns AlignedPageResult(listOf(remote("999_abcdef")), true)
        coEvery { source.fetchFavoriteComics(2) } throws IOException("page unavailable")

        val result = sync.syncAll()

        assertEquals(0, result.uploaded)
        assertEquals(0, result.downloaded)
        assertEquals("读取收藏第 2 页", result.failures.single().operation)
        coVerify(exactly = 0) { val _ = source.addFavoriteComic(any()) }
    }

    @Test
    fun `returned upload failure and false local update are both counted as failures`() = runBlocking {
        coEvery { library.await() } returns listOf(local("/comic/123_abcdef"))
        coEvery { source.fetchFavoriteComics(1) } returns AlignedPageResult(listOf(remote("999_abcdef")), false)
        coEvery { source.addFavoriteComic(any()) } returns Result.failure(IOException("upload rejected"))
        coEvery { importer(any<Manga>()) } answers { firstArg<Manga>().copy(id = 55, favoriteAt = null) }
        coEvery { update.awaitUpdateFavorite(55, true) } returns false

        val result = sync.syncAll()

        assertEquals(0, result.uploaded)
        assertEquals(0, result.downloaded)
        assertEquals(2, result.failures.size)
        coVerify(exactly = 0) { setCategories.await(55, any()) }
    }

    @Test
    fun `full snapshot continues beyond old twenty page limit`() = runBlocking {
        coEvery { source.fetchFavoriteComics(any()) } answers {
            val page = firstArg<Int>()
            AlignedPageResult(listOf(remote("${page}_abcdef")), page < 21)
        }
        val result = sync.syncAll()
        assertEquals(0, result.failures.size)
        coVerify(exactly = 1) { val _ = source.fetchFavoriteComics(21) }
    }

    @Test
    fun `repeating page fails closed and cancellation propagates`() {
        coEvery { library.await() } returns listOf(local("/comic/123_abcdef"))
        coEvery { source.fetchFavoriteComics(any()) } returns AlignedPageResult(listOf(remote("999_abcdef")), true)
        val result = runBlocking { sync.syncAll() }
        assertEquals(1, result.failures.size)
        coVerify(exactly = 0) { val _ = source.addFavoriteComic(any()) }
        coEvery { source.fetchFavoriteComics(any()) } throws CancellationException("cancelled")
        assertThrows(CancellationException::class.java) { runBlocking { val _ = sync.syncAll() } }
    }
}
