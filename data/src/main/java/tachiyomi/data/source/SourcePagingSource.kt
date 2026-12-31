package tachiyomi.data.source

import androidx.paging.PagingState
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.repository.SourcePagingSource

class SourceSearchPagingSource(
    source: suspend () -> Source,
    private val query: String,
    private val filters: FilterList,
    networkToLocalManga: NetworkToLocalManga,
) : BaseSourcePagingSource(source, networkToLocalManga) {
    override suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage {
        return source.getSearchManga(currentPage, query, filters)
    }
}

class SourcePopularPagingSource(
    source: suspend () -> Source,
    networkToLocalManga: NetworkToLocalManga,
) : BaseSourcePagingSource(source, networkToLocalManga) {
    override suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage {
        return source.getPopularManga(currentPage)
    }
}

class SourceLatestPagingSource(
    source: suspend () -> Source,
    networkToLocalManga: NetworkToLocalManga,
) : BaseSourcePagingSource(source, networkToLocalManga) {
    override suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage {
        return source.getLatestUpdates(currentPage)
    }
}

abstract class BaseSourcePagingSource(
    private val source: suspend () -> Source,
    private val networkToLocalManga: NetworkToLocalManga,
) : SourcePagingSource() {

    private val seenMangaByPage = mutableMapOf<Long, Set<String>>()

    abstract suspend fun requestNextPage(source: Source, currentPage: Int): MangasPage

    override suspend fun load(params: LoadParams<Long>): LoadResult<Long, Manga> {
        val page = params.key ?: 1L

        return try {
            val source = source()
            val mangasPage = withContext(Dispatchers.IO) {
                requestNextPage(source, page.toInt())
                    .takeIf { it.mangas.isNotEmpty() }
                    ?: throw NoResultsException()
            }

            // A dropped page may be loaded again through prevKey. Its own URLs must remain visible.
            val seenManga = if (params is LoadParams.Refresh) {
                emptySet()
            } else {
                seenMangaByPage.filterKeys { it != page }.values.flatten().toHashSet()
            }
            val incoming = mangasPage.mangas
                .map { it.toDomainManga(source.id) }
                .distinctBy { it.url }
                .filterNot { it.url in seenManga }
            val manga = networkToLocalManga(incoming)

            if (params is LoadParams.Refresh) seenMangaByPage.clear()
            // Identity compatibility may return a historical stored URL for a canonical network URL.
            seenMangaByPage[page] = (manga.map { it.url } + incoming.map { it.url }).toSet()

            LoadResult.Page(
                data = manga,
                prevKey = (page - 1).takeIf { page > 1 },
                nextKey = if (mangasPage.hasNextPage) page + 1 else null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    // Source APIs may keep sequential page cursors, so a new generation always starts at page one.
    override fun getRefreshKey(state: PagingState<Long, Manga>): Long = 1L
}

class NoResultsException : Exception()
