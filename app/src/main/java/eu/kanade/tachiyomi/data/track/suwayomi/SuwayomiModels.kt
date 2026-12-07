package eu.kanade.tachiyomi.data.track.suwayomi

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.IOException

enum class MangaStatus(
    val rawValue: String,
) {
    UNKNOWN("UNKNOWN"),
    ONGOING("ONGOING"),
    COMPLETED("COMPLETED"),
    LICENSED("LICENSED"),
    PUBLISHING_FINISHED("PUBLISHING_FINISHED"),
    CANCELLED("CANCELLED"),
    ON_HIATUS("ON_HIATUS"),
}

@Serializable
data class MangaFragment(
    val artist: String?,
    val author: String?,
    val description: String?,
    val id: Int,
    val status: MangaStatus,
    val thumbnailUrl: String?,
    val title: String,
    val url: String,
    val genre: List<String>,
    val inLibraryAt: Long,
    val chapters: Chapters,
    val latestUploadedChapter: LatestUploadedChapter?,
    val latestFetchedChapter: LatestFetchedChapter?,
    val latestReadChapter: LatestReadChapter?,
    val unreadCount: Int,
    val downloadCount: Int,
) {
    @Serializable
    data class Chapters(
        val totalCount: Int,
        val nodes: List<ChapterNumber>,
    )

    @Serializable
    data class ChapterNumber(val chapterNumber: Double)

    @Serializable
    data class LatestUploadedChapter(
        val uploadDate: Long,
    )

    @Serializable
    data class LatestFetchedChapter(
        val fetchedAt: Long,
    )

    @Serializable
    data class LatestReadChapter(
        val lastReadAt: Long,
        val chapterNumber: Double,
    )
}

@Serializable
data class GetMangaResult(
    val data: GetMangaData,
)

@Serializable
data class GetMangaData(
    @SerialName("manga") val entry: MangaFragment,
)

@Serializable
data class GetMangaUnreadChaptersEntry(
    val nodes: List<GetMangaUnreadChaptersNode>,
)

@Serializable
data class GetMangaUnreadChaptersNode(
    val id: Int,
    val chapterNumber: Double,
)

@Serializable
data class GetMangaUnreadChaptersResult(
    val data: GetMangaUnreadChaptersData,
)

@Serializable
data class GetMangaUnreadChaptersData(
    @SerialName("chapters") val entry: GetMangaUnreadChaptersEntry,
)

internal fun JsonObject.requireGraphQLData(vararg fields: String): JsonObject {
    val errors = this["errors"]
    if (errors != null && errors != JsonNull && (errors !is JsonArray || errors.isNotEmpty())) {
        throw IOException("Suwayomi GraphQL error: $errors")
    }
    val data = this["data"]?.takeUnless { it == JsonNull }?.jsonObject
        ?: throw IOException("Suwayomi GraphQL response has no data")
    if (fields.any { data[it] == null || data[it] == JsonNull }) {
        throw IOException("Suwayomi GraphQL response is missing ${fields.joinToString()}")
    }
    return data
}
