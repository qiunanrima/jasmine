package eu.kanade.tachiyomi.ui.browse

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.data.source.BaseSourcePagingSource
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager

class SourcePagingSourceTest {
    @Test
    fun `refresh always restarts the source at page one and pages retain backward keys`() = runBlocking {
        val requestedPages = mutableListOf<Int>()
        val pagingSource = createPagingSource(requestedPages)
        val first = pagingSource.load(PagingSource.LoadParams.Refresh(null, 25, false)) as
            PagingSource.LoadResult.Page<Long, Manga>
        val second = pagingSource.load(PagingSource.LoadParams.Append(2L, 25, false)) as
            PagingSource.LoadResult.Page<Long, Manga>
        val third = pagingSource.load(PagingSource.LoadParams.Append(3L, 25, false)) as
            PagingSource.LoadResult.Page<Long, Manga>
        assertEquals(listOf(null, 1L, 2L), listOf(first.prevKey, second.prevKey, third.prevKey))
        assertEquals(listOf(2L, 3L, null), listOf(first.nextKey, second.nextKey, third.nextKey))

        for (anchor in listOf(null, 0, 1, 2)) {
            val key = pagingSource.getRefreshKey(
                PagingState(listOf(first, second, third), anchor, PagingConfig(25), 0),
            )
            assertEquals(1L, key)
            val refreshed = createPagingSource(requestedPages)
                .load(PagingSource.LoadParams.Refresh(key, 25, false)) as PagingSource.LoadResult.Page<Long, Manga>
            assertEquals(listOf("page-1"), refreshed.data.map { it.url })
            assertEquals(1, requestedPages.last())
        }
    }

    @Test
    fun `prepend reload and same instance refresh preserve deduplication boundaries`() = runBlocking {
        val pagingSource = createPagingSource(mutableListOf())
        pagingSource.load(PagingSource.LoadParams.Refresh(null, 25, false))
        pagingSource.load(PagingSource.LoadParams.Append(2L, 25, false))
        pagingSource.load(PagingSource.LoadParams.Append(3L, 25, false))

        val reloaded = pagingSource.load(PagingSource.LoadParams.Prepend(2L, 25, false)) as
            PagingSource.LoadResult.Page<Long, Manga>
        assertEquals(listOf("page-2"), reloaded.data.map { it.url })
        val refreshed = pagingSource.load(PagingSource.LoadParams.Refresh(null, 25, false)) as
            PagingSource.LoadResult.Page<Long, Manga>
        assertEquals(listOf("page-1"), refreshed.data.map { it.url })
    }

    private fun createPagingSource(requestedPages: MutableList<Int>): BaseSourcePagingSource {
        val source = mockk<Source> { every { id } returns 1L }
        val networkToLocal = mockk<NetworkToLocalManga>()
        coEvery { networkToLocal.invoke(any<List<Manga>>()) } answers { firstArg<List<Manga>>() }
        return object : BaseSourcePagingSource({ source }, networkToLocal) {
            override suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage {
                requestedPages.add(currentPage)
                return MangasPage(
                    listOf(
                        SManga.create().apply {
                            url = "page-$currentPage"
                            title = url
                        },
                    ),
                    hasNextPage = currentPage < 3,
                )
            }
        }
    }

    @Test
    fun `failed persistence can retry the same page without losing its manga`() = runBlocking {
        verifyRetry(IllegalStateException("database unavailable"))
    }

    @Test
    fun `cancelled persistence can retry without committing deduplication`() = runBlocking {
        verifyRetry(CancellationException("cancelled"))
    }

    private suspend fun verifyRetry(failure: Exception) {
        val repository = mockk<MangaRepository>()
        val submitted = mutableListOf<List<Manga>>()
        coEvery { repository.insertNetworkManga(any()) } answers {
            val manga = firstArg<List<Manga>>()
            submitted.add(manga)
            if (submitted.size == 1) throw failure
            manga
        }
        val source = mockk<Source> { every { id } returns 1L }
        val sourceManager = mockk<SourceManager>()
        coEvery { sourceManager.get(any()) } returns null
        val pagingSource = object : BaseSourcePagingSource({ source }, NetworkToLocalManga(repository, sourceManager)) {
            override suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage {
                val urls = if (currentPage == 1) listOf("a", "a", "b") else listOf("b", "c")
                return MangasPage(
                    urls.map { url ->
                        SManga.create().apply {
                            this.url = url
                            title = url
                        }
                    },
                    hasNextPage = true,
                )
            }
        }
        val firstPage = PagingSource.LoadParams.Refresh<Long>(null, 25, false)
        if (failure is CancellationException) {
            assertThrows(CancellationException::class.java) {
                runBlocking { pagingSource.load(firstPage) }
            }
        } else {
            assertInstanceOf(PagingSource.LoadResult.Error::class.java, pagingSource.load(firstPage))
        }

        val retry = pagingSource.load(firstPage) as PagingSource.LoadResult.Page<Long, Manga>
        assertEquals(listOf("a", "b"), retry.data.map { it.url })
        assertEquals(listOf("a", "b"), submitted[0].map { it.url })
        assertEquals(submitted[0], submitted[1])

        val next = pagingSource.load(PagingSource.LoadParams.Append(2L, 25, false)) as
            PagingSource.LoadResult.Page<Long, Manga>
        assertEquals(listOf("c"), next.data.map { it.url })
        val previous = pagingSource.load(PagingSource.LoadParams.Prepend(1L, 25, false)) as
            PagingSource.LoadResult.Page<Long, Manga>
        assertEquals(listOf("a", "b"), previous.data.map { it.url })
    }
}
