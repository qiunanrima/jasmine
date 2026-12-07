package eu.kanade.tachiyomi.source

/** Optional identity compatibility for sources that previously stored alternative manga URLs. */
interface MangaUrlIdentitySource {
    /** Returns a stable identity for recognized URLs, or null for unrecognized URLs. */
    fun canonicalMangaUrl(url: String): String?
}
