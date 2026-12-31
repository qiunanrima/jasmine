package tachiyomi.domain.chapter.model

import kotlinx.serialization.json.JsonObject
import kotlin.time.Instant

data class ChapterRemoteUpdate(
    val id: Long,
    val name: String,
    val volume: String?,
    val number: String?,
    val scanlators: List<String>,
    val language: String?,
    val contentAccess: ContentAccess,
    val note: String?,
    val thumbnail: ChapterThumbnail?,
    val stats: ChapterStats,
    val hasMusic: Boolean,
    val dateUpload: Instant?,
    val sourceOrder: Long,
    val memo: JsonObject,
)

fun Chapter.toRemoteUpdate(id: Long = this.id) = ChapterRemoteUpdate(
    id = id,
    name = name,
    volume = volume,
    number = number,
    scanlators = scanlators,
    language = language,
    contentAccess = contentAccess,
    note = note,
    thumbnail = thumbnail,
    stats = stats,
    hasMusic = hasMusic,
    sourceOrder = sourceOrder,
    dateUpload = dateUpload,
    memo = memo,
)
