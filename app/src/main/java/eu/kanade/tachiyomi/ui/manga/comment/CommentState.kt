package eu.kanade.tachiyomi.ui.manga.comment

import eu.kanade.tachiyomi.source.builtin.base.AlignedComment

internal fun AlignedComment.updateLikedComment(commentId: String): AlignedComment = copy(
    isLiked = if (id == commentId) !isLiked else isLiked,
    likesCount = if (id == commentId) {
        if (isLiked) (likesCount - 1).coerceAtLeast(0) else likesCount + 1
    } else {
        likesCount
    },
    replies = replies.map { it.updateLikedComment(commentId) },
)
