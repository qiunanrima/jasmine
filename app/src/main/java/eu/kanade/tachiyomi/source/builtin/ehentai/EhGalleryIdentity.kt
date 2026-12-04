package eu.kanade.tachiyomi.source.builtin.ehentai

import com.ehapi.parser.EhParser

internal fun canonicalEhGalleryUrl(url: String): String? {
    EhParser.extractGidAndToken(url)?.let { (gid, token) -> return "/comic/${gid}_$token" }
    val match = Regex("^/comic/(\\d+)_([a-f0-9]+)(?:[/?#].*)?$").matchEntire(url) ?: return null
    val gid = match.groupValues[1].toLongOrNull() ?: return null
    return "/comic/${gid}_${match.groupValues[2]}"
}
