package eu.kanade.tachiyomi.data.backup.restore.restorers

import tachiyomi.domain.chapter.model.Chapter

internal fun mergeRestoredChapter(backup: Chapter, local: Chapter): Chapter {
    // Versions order edits to the same chapter; timestamps break ties, including legacy backups.
    // Keep local state when both are equal, since old backups may lack either marker.
    val backupIsNewer = compareValuesBy(backup, local, { it.version }, { it.lastModifiedAt }) > 0
    val newer = if (backupIsNewer) backup else local
    val page = when {
        local.read && !backup.read -> local.lastPageRead
        newer.lastPageRead != 0L -> newer.lastPageRead
        else -> local.lastPageRead.takeIf { it != 0L } ?: backup.lastPageRead
    }
    return local.copy(
        read = backup.read || local.read,
        bookmark = backup.bookmark || local.bookmark,
        lastPageRead = page,
        version = maxOf(backup.version, local.version),
        memo = newer.memo,
    )
}
