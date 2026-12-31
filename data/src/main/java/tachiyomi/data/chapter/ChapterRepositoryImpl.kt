package tachiyomi.data.chapter

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterRemoteUpdate
import tachiyomi.domain.chapter.model.ChapterStats
import tachiyomi.domain.chapter.model.ChapterSummary
import tachiyomi.domain.chapter.model.ChapterThumbnail
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.model.ContentAccess
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.ChapterRecognition
import kotlin.time.Instant

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ChapterRepositoryImpl(
    private val database: Database,
) : ChapterRepository {

    override suspend fun update(chapterUpdate: ChapterUpdate) {
        partialUpdate(chapterUpdate)
    }

    override suspend fun updateAll(chapterUpdates: List<ChapterUpdate>) {
        partialUpdate(*chapterUpdates.toTypedArray())
    }

    override suspend fun mergeProgress(chapterUpdates: List<ChapterUpdate>) {
        database.transaction {
            chapterUpdates.forEach { update ->
                val current = getChapterById(update.id) ?: return@forEach
                database.chapterQueries.update(
                    userRead = current.read || update.read == true,
                    userBookmark = current.bookmark || update.bookmark == true,
                    userLastPageRead = maxOf(current.lastPageRead, update.lastPageRead ?: 0),
                    stateDateFetch = update.dateFetch?.let { minOf(it, current.dateFetch) },
                    id = current.id,
                )
            }
        }
    }

    override suspend fun updateFromRemote(
        removedIds: List<Long>,
        added: List<Chapter>,
        updated: List<ChapterRemoteUpdate>,
        markDuplicateAsRead: Boolean,
    ): List<Chapter> {
        return database.transactionWithResult {
            // Read progress inside the transaction: a reader may have advanced since the network fetch.
            val removed = removedIds.toHashSet()
            val current = if (added.isEmpty() || (removed.isEmpty() && !markDuplicateAsRead)) {
                emptyList()
            } else {
                getChaptersByMangaIds(added.map { it.mangaId }.distinct()).values.flatten()
                    .filter { it.isRecognizedNumber }
            }
            val previous = current.filter { it.id in removed }.groupBy { it.mangaId to it.chapterNumber }
            val readNumbers = if (markDuplicateAsRead) {
                current.filter { it.read }.mapTo(mutableSetOf()) { it.mangaId to it.chapterNumber }
            } else {
                emptySet()
            }
            val transferred = mutableSetOf<Pair<Long, Double>>()
            val stored = added.mapNotNull { incoming ->
                val key = incoming.mangaId to incoming.chapterNumber
                val old = previous[key].orEmpty()
                val chapter = if (old.isEmpty()) {
                    if (key in readNumbers) incoming.copy(read = true) else incoming
                } else {
                    incoming.copy(
                        read = old.any { it.read },
                        bookmark = old.any { it.bookmark },
                        lastPageRead = old.maxOf { it.lastPageRead },
                        dateFetch = old.minOf { it.dateFetch },
                        memo = JsonObject(incoming.memo + old.sortedBy { it.id }.flatMap { it.memo.toList() }),
                    )
                }
                val chapterId = database.chapterQueries.insertReturningId(
                    mangaId = chapter.mangaId,
                    remoteUrl = chapter.url,
                    remoteName = chapter.name,
                    remoteScanlators = chapter.scanlators,
                    remoteVolume = chapter.volume,
                    remoteNumber = chapter.number,
                    remoteLanguage = chapter.language,
                    remoteContentAccess = chapter.contentAccess.code.toLong(),
                    remoteUnlockAt = (chapter.contentAccess as? ContentAccess.Scheduled)?.unlockAt,
                    remoteNote = chapter.note,
                    remoteThumbnail = chapter.thumbnail,
                    remoteStats = chapter.stats,
                    remoteHasMusic = chapter.hasMusic,
                    userRead = chapter.read,
                    userBookmark = chapter.bookmark,
                    userLastPageRead = chapter.lastPageRead,
                    remoteOrder = chapter.sourceOrder,
                    stateDateFetch = chapter.dateFetch,
                    remoteDateUpload = chapter.dateUpload,
                    remoteMemo = chapter.memo,
                )
                    .awaitAsOneOrNull()
                if (old.isNotEmpty()) {
                    val targetId = chapterId ?: run {
                        // A concurrent sync inserted this URL. Retain its progress and stable identity.
                        val target = checkNotNull(getChapterByUrlAndMangaId(chapter.url, chapter.mangaId))
                        database.chapterQueries.updateFromBackup(
                            id = target.id,
                            userRead = target.read || chapter.read,
                            userBookmark = target.bookmark || chapter.bookmark,
                            userLastPageRead = maxOf(target.lastPageRead, chapter.lastPageRead),
                            remoteMemo = JsonObject(chapter.memo + target.memo),
                        )
                        if (chapter.dateFetch < target.dateFetch) {
                            database.chapterQueries.update(
                                id = target.id,
                                stateDateFetch = chapter.dateFetch,
                                userRead = null,
                                userBookmark = null,
                                userLastPageRead = null,
                            )
                        }
                        target.id
                    }
                    // A split edition must not duplicate the time spent reading the original.
                    if (transferred.add(key)) {
                        database.historyQueries.mergeChapterHistory(chapter.mangaId, targetId, old.map { it.id })
                    }
                }
                chapterId?.let { chapter.copy(id = it) }
            }
            if (removedIds.isNotEmpty()) {
                database.chapterQueries.removeChaptersWithIds(removedIds)
            }
            updated.forEach { chapterUpdate ->
                database.chapterQueries.updateRemote(
                    remoteName = chapterUpdate.name,
                    remoteScanlators = chapterUpdate.scanlators,
                    remoteVolume = chapterUpdate.volume,
                    remoteNumber = chapterUpdate.number,
                    remoteLanguage = chapterUpdate.language,
                    remoteContentAccess = chapterUpdate.contentAccess.code.toLong(),
                    remoteUnlockAt = (chapterUpdate.contentAccess as? ContentAccess.Scheduled)?.unlockAt,
                    remoteNote = chapterUpdate.note,
                    remoteThumbnail = chapterUpdate.thumbnail,
                    remoteStats = chapterUpdate.stats,
                    remoteHasMusic = chapterUpdate.hasMusic,
                    remoteOrder = chapterUpdate.sourceOrder,
                    remoteDateUpload = chapterUpdate.dateUpload,
                    id = chapterUpdate.id,
                    remoteMemo = chapterUpdate.memo,
                )
            }
            stored
        }
    }

    private suspend fun partialUpdate(vararg chapterUpdates: ChapterUpdate) {
        database.transaction {
            chapterUpdates.forEach { chapterUpdate ->
                database.chapterQueries.update(
                    userRead = chapterUpdate.read,
                    userBookmark = chapterUpdate.bookmark,
                    userLastPageRead = chapterUpdate.lastPageRead,
                    stateDateFetch = chapterUpdate.dateFetch,
                    id = chapterUpdate.id,
                )
            }
        }
    }

    override suspend fun getChapterByMangaId(mangaId: Long, applyScanlatorFilter: Boolean): List<Chapter> {
        return database.chapterQueries
            .getChaptersByMangaId(
                mangaId = mangaId,
                applyScanlatorFilter = applyScanlatorFilter.toLong(),
                mapper = ::mapChapter,
            )
            .awaitAsList()
    }

    override suspend fun getChaptersByMangaIds(mangaIds: List<Long>): Map<Long, List<Chapter>> {
        return database.chapterQueries
            .getChaptersByMangaIds(mangaIds, ::mapChapter)
            .awaitAsList()
            .groupBy { it.mangaId }
    }

    override suspend fun getChapterSummaryByMangaId(mangaId: Long): ChapterSummary {
        return database.chapterQueries
            .getChapterSummaryByMangaId(mangaId) { total, latestChapterNumber ->
                ChapterSummary(chapterCount = total, latestChapterNumber = latestChapterNumber)
            }
            .awaitAsOne()
    }

    override suspend fun getScanlatorsByMangaId(mangaId: Long): List<String> {
        return database.chapterQueries
            .getScanlatorsByMangaId(mangaId)
            .awaitAsList()
            .flatMap { it.ifEmpty { listOf("") } }
            .distinct()
    }

    override fun getScanlatorsByMangaIdAsFlow(mangaId: Long): Flow<List<String>> {
        return database.chapterQueries
            .getScanlatorsByMangaId(mangaId)
            .subscribeToList()
            .map { scanlators -> scanlators.flatMap { it.ifEmpty { listOf("") } }.distinct() }
    }

    override suspend fun getBookmarkedChaptersByMangaId(mangaId: Long): List<Chapter> {
        return database.chapterQueries
            .getBookmarkedChaptersByMangaId(mangaId, ::mapChapter)
            .awaitAsList()
    }

    override suspend fun getChapterById(id: Long): Chapter? {
        return database.chapterQueries
            .getChapterById(id, ::mapChapter)
            .awaitAsOneOrNull()
    }

    override suspend fun getChapterByMangaIdAsFlow(mangaId: Long, applyScanlatorFilter: Boolean): Flow<List<Chapter>> {
        return database.chapterQueries
            .getChaptersByMangaId(
                mangaId = mangaId,
                applyScanlatorFilter = applyScanlatorFilter.toLong(),
                mapper = ::mapChapter,
            )
            .subscribeToList()
    }

    override suspend fun getChapterByUrlAndMangaId(url: String, mangaId: Long): Chapter? {
        return database.chapterQueries
            .getChapterByUrlAndMangaId(mangaId = mangaId, remoteUrl = url, mapper = ::mapChapter)
            .awaitAsOneOrNull()
    }

    private fun mapChapter(
        id: Long,
        mangaId: Long,
        remoteUrl: String,
        remoteName: String,
        remoteScanlators: List<String>,
        remoteVolume: String?,
        remoteNumber: String?,
        remoteDateUpload: Instant?,
        remoteOrder: Long,
        remoteMemo: JsonObject,
        remoteLanguage: String?,
        remoteContentAccess: Long,
        remoteUnlockAt: Instant?,
        remoteNote: String?,
        remoteThumbnail: ChapterThumbnail?,
        remoteStats: ChapterStats,
        remoteHasMusic: Boolean,
        userRead: Boolean,
        userBookmark: Boolean,
        userLastPageRead: Int,
        stateDateFetch: Instant,
    ): Chapter = Chapter(
        id = id,
        mangaId = mangaId,
        read = userRead,
        bookmark = userBookmark,
        lastPageRead = userLastPageRead,
        dateFetch = stateDateFetch,
        sourceOrder = remoteOrder,
        url = remoteUrl,
        name = remoteName,
        dateUpload = remoteDateUpload,
        volume = remoteVolume,
        number = remoteNumber,
        scanlators = remoteScanlators,
        language = remoteLanguage,
        contentAccess = ContentAccess.of(remoteContentAccess.toInt(), remoteUnlockAt),
        note = remoteNote,
        thumbnail = remoteThumbnail,
        stats = remoteStats,
        hasMusic = remoteHasMusic,
        memo = remoteMemo,
    )
}
