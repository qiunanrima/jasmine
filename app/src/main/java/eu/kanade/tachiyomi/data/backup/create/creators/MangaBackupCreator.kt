package eu.kanade.tachiyomi.data.backup.create.creators

import app.cash.sqldelight.async.coroutines.awaitAsList
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.backupChapterMapper
import eu.kanade.tachiyomi.data.backup.models.backupTrackMapper
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.manga.model.Manga

@Inject
class MangaBackupCreator(
    private val database: Database,
    private val getCategories: GetCategories,
) {

    suspend operator fun invoke(mangas: List<Manga>, options: BackupOptions): List<BackupManga> {
        return mangas.map {
            backupManga(it, options)
        }
    }

    private suspend fun backupManga(manga: Manga, options: BackupOptions): BackupManga {
        // Entry for this manga
        val mangaObject = manga.toBackupManga()

        mangaObject.excludedScanlators = database.excluded_scanlatorsQueries
            .getExcludedScanlatorsByMangaId(manga.id)
            .awaitAsList()

        if (options.chapters || options.history) {
            // Both queries must use this Database's transaction and the same read snapshot.
            val (chapters, history) = database.transactionWithResult {
                val chapters = database.chaptersQueries
                    .getChaptersByMangaId(manga.id, applyScanlatorFilter = 0)
                    .awaitAsList()
                val history = if (options.history) {
                    database.historyQueries.getHistoryByMangaId(manga.id).awaitAsList()
                } else {
                    emptyList()
                }
                chapters to history
            }
            val chaptersById = chapters.associateBy { it._id }
            mangaObject.history = history.map { entry ->
                val chapter = chaptersById.getValue(entry.chapter_id)
                BackupHistory(chapter.url, entry.last_read?.time ?: 0L, entry.time_read)
            }
            // History restoration needs its referenced chapters even when other chapters are omitted.
            val historyChapterIds = history.mapTo(mutableSetOf()) { it.chapter_id }
            mangaObject.chapters = chapters
                .filter { options.chapters || it._id in historyChapterIds }
                .map { it.toBackupChapter() }
        }

        if (options.categories) {
            // Backup categories for this manga
            val categoriesForManga = getCategories.await(manga.id)
            if (categoriesForManga.isNotEmpty()) {
                mangaObject.categories = categoriesForManga.map { it.order }
            }
        }

        if (options.tracking) {
            val tracks = database.manga_syncQueries
                .getTracksByMangaId(manga.id, backupTrackMapper)
                .awaitAsList()
            if (tracks.isNotEmpty()) {
                mangaObject.tracking = tracks
            }
        }

        return mangaObject
    }
}

private fun Chapters.toBackupChapter() = backupChapterMapper(
    _id,
    manga_id,
    url,
    name,
    scanlator,
    read,
    bookmark,
    last_page_read,
    chapter_number,
    source_order,
    date_fetch,
    date_upload,
    last_modified_at,
    version,
    is_syncing,
    memo,
)

private fun Manga.toBackupManga() =
    BackupManga(
        url = this.url,
        title = this.title,
        artist = this.artist,
        author = this.author,
        description = this.description,
        genre = this.genre.orEmpty(),
        status = this.status.toInt(),
        thumbnailUrl = this.thumbnailUrl,
        favorite = this.favorite,
        source = this.source,
        dateAdded = this.dateAdded,
        viewer = (this.viewerFlags.toInt() and ReadingMode.MASK),
        viewer_flags = this.viewerFlags.toInt(),
        chapterFlags = this.chapterFlags.toInt(),
        updateStrategy = this.updateStrategy,
        lastModifiedAt = this.lastModifiedAt,
        favoriteModifiedAt = this.favoriteModifiedAt,
        version = this.version,
        notes = this.notes,
        initialized = this.initialized,
        memo = MemoColumnAdapter.encode(this.memo),
    )
