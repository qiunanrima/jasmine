package eu.kanade.tachiyomi.ui.browse

import androidx.paging.PagingSource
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
    }
}
