package eu.kanade.tachiyomi.ui.manga.comment

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.kanade.tachiyomi.source.builtin.base.AlignedComment
import eu.kanade.tachiyomi.source.builtin.base.AlignedCommentPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Screen-owned state survives lazy item disposal and owns refresh/append request lifetimes. */
internal class CommentScreenState(private val scope: CoroutineScope) {
    val comments = mutableStateListOf<AlignedComment>()
    val replyCache = mutableStateMapOf<String, List<AlignedComment>>()
    val replyPagination = mutableStateMapOf<String, Pair<Int, Boolean>>()
    var isLoading by mutableStateOf(true)
        private set
    var isRefreshing by mutableStateOf(false)
        private set
    var currentPage by mutableIntStateOf(1)
        private set
    var totalComments by mutableIntStateOf(0)
        private set
    var hasNextPage by mutableStateOf(false)
        private set
    var refreshVersion by mutableIntStateOf(0)
        private set
    var failedPage by mutableStateOf<Int?>(null)
        private set
    var inputText by mutableStateOf("")
    var replyTarget by mutableStateOf<AlignedComment?>(null)
    var isSubmitting by mutableStateOf(false)
        private set

    private var loadJob: Job? = null
    private var requestGeneration = 0L

    fun load(
        page: Int,
        isRefresh: Boolean = false,
        fetch: suspend (Int) -> AlignedCommentPage,
        onError: suspend (Throwable) -> Unit,
    ): Job? {
        if (page > 1 && (isLoading || isRefreshing)) return null
        val generation = ++requestGeneration
        loadJob?.cancel()
        isLoading = !isRefresh
        isRefreshing = isRefresh
        failedPage = null
        return scope.launch {
            try {
                val result = fetch(page)
                if (generation != requestGeneration) return@launch
                if (isRefresh || page == 1) {
                    comments.clear()
                    replyCache.clear()
                    replyPagination.clear()
                    refreshVersion++
                }
                val knownIds = comments.mapTo(mutableSetOf()) { it.id }
                comments.addAll(result.comments.filter { knownIds.add(it.id) })
                currentPage = result.currentPage
                totalComments = result.totalComments
                hasNextPage = result.hasNextPage
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                if (generation == requestGeneration) {
                    failedPage = page
                    isLoading = false
                    isRefreshing = false
                    onError(e)
                }
            } finally {
                if (generation == requestGeneration) {
                    isLoading = false
                    isRefreshing = false
                }
            }
        }.also { loadJob = it }
    }

    fun updateReplies(id: String, version: Int, replies: List<AlignedComment>, page: Int, hasNext: Boolean) {
        if (version != refreshVersion) return
        replyCache[id] = replies
        replyPagination[id] = page to hasNext
    }

    fun confirmLike(id: String) {
        for (index in comments.indices) comments[index] = comments[index].updateLikedComment(id)
        for (parentId in replyCache.keys.toList()) {
            replyCache[parentId] = replyCache.getValue(parentId).map { it.updateLikedComment(id) }
        }
    }

    fun submit(
        post: suspend (String, AlignedComment?) -> Result<Unit>,
        onSuccess: suspend () -> Unit,
        onError: suspend (Throwable) -> Unit,
    ): Job? {
        if (inputText.isBlank() || isSubmitting) return null
        val draft = inputText
        val target = replyTarget
        isSubmitting = true
        return scope.launch {
            try {
                post(draft.trim(), target).getOrThrow()
                if (inputText == draft && replyTarget == target) {
                    inputText = ""
                    replyTarget = null
                }
                onSuccess()
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                onError(e)
            } finally {
                isSubmitting = false
            }
        }
    }
}
