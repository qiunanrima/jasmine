package eu.kanade.tachiyomi.source.builtin.fourkhd

internal fun fourKhdSlug(url: String): String = url.substringBefore('#').substringBefore('?')
    .trimEnd('/')
    .substringAfterLast('/')
    .removeSuffix(".html")

/** Match previous relative paths and current permalinks without changing a stored manga's key. */
internal fun canonicalFourKhdUrl(url: String): String? = fourKhdSlug(url)
    .takeIf(String::isNotBlank)
    ?.let { "/fourkhd/$it" }
