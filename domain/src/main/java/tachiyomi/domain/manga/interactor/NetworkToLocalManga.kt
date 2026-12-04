package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.source.MangaUrlIdentitySource
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager

@Inject
class NetworkToLocalManga(
    private val mangaRepository: MangaRepository,
    private val sourceManager: SourceManager,
) {

    suspend operator fun invoke(manga: Manga): Manga {
        return invoke(listOf(manga)).single()
    }

    suspend operator fun invoke(manga: List<Manga>): List<Manga> {
        val compatible = manga.groupBy { it.source }.mapValues { (sourceId, _) ->
            val source = sourceManager.get(sourceId) as? MangaUrlIdentitySource ?: return@mapValues null
            val stored = mangaRepository.getMangaBySourceId(sourceId)
                // Prefer an existing library entry, then the oldest stable ID. Keep all other records intact.
                .sortedWith(compareByDescending<Manga> { it.favorite }.thenBy { it.id })
                .groupBy { source.canonicalMangaUrl(it.url) }
            source to stored
        }
        return mangaRepository.insertNetworkManga(
            manga.map { incoming ->
                val (source, stored) = compatible[incoming.source] ?: return@map incoming
                val canonical = source.canonicalMangaUrl(incoming.url) ?: return@map incoming
                // Reuse the existing key so chapter/history/category references and reading state survive.
                incoming.copy(url = stored[canonical]?.firstOrNull()?.url ?: canonical)
            },
        )
    }
}
