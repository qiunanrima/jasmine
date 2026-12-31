package tachiyomi.data.backup

import kotlinx.serialization.json.JsonObject
import tachiyomi.domain.chapter.model.Chapter

// Backups no longer carry per-chapter edit versions. Preserve the furthest progress and local
// values for keys present in both memos, including when an old backup contains duplicate URLs.
internal fun mergeRestoredChapter(backup: Chapter, local: Chapter): Chapter = local.copy(
    read = backup.read || local.read,
    bookmark = backup.bookmark || local.bookmark,
    lastPageRead = maxOf(backup.lastPageRead, local.lastPageRead),
    memo = JsonObject(backup.memo + local.memo),
)
