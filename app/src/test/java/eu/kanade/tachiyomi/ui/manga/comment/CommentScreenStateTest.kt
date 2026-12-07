package eu.kanade.tachiyomi.ui.manga.comment

import eu.kanade.tachiyomi.source.builtin.base.AlignedComment
import eu.kanade.tachiyomi.source.builtin.base.AlignedCommentPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommentScreenStateTest {
    @Test
    fun `append survives cancellation of the scroll observer that requested it`() = runTest {
        val state = CommentScreenState(this)
        state.load(1, fetch = { page(1, "first") }, onError = { throw it })!!.join()
        val response = CompletableDeferred<AlignedCommentPage>()
        var append: Job? = null
        val observer = launch {
            append = state.load(2, fetch = { response.await() }, onError = { throw it })
            awaitCancellation()
        }
        runCurrent()
        assertTrue(state.isLoading)

        observer.cancel()
        runCurrent()
        assertTrue(append!!.isActive)
        response.complete(page(2, "second"))
        append!!.join()

        assertEquals(listOf("first", "second"), state.comments.map { it.id })
        assertEquals(2, state.currentPage)
        assertFalse(state.isLoading)
    }

    @Test
    fun `stale append cannot alter refreshing state or append to a new first page`() = runTest {
        val state = CommentScreenState(this)
        state.load(1, fetch = { page(1, "original") }, onError = { throw it })!!.join()
        val oldResponse = CompletableDeferred<AlignedCommentPage>()
        val newResponse = CompletableDeferred<AlignedCommentPage>()
        val append = state.load(
            2,
            fetch = { withContext(NonCancellable) { oldResponse.await() } },
            onError = { throw it },
        )!!
        runCurrent()
        val refresh = state.load(1, isRefresh = true, fetch = { newResponse.await() }, onError = { throw it })!!
        runCurrent()

        oldResponse.complete(page(2, "stale"))
        append.join()
        assertTrue(state.isRefreshing)
        assertEquals(listOf("original"), state.comments.map { it.id })

        newResponse.complete(page(1, "fresh", hasNext = false))
        refresh.join()
        assertEquals(listOf("fresh"), state.comments.map { it.id })
        assertEquals(1, state.currentPage)
        assertFalse(state.hasNextPage)
        assertFalse(state.isLoading)
        assertFalse(state.isRefreshing)
    }

    @Test
    fun `older refresh cannot replace a newer completed refresh`() = runTest {
        val state = CommentScreenState(this)
        val oldResponse = CompletableDeferred<AlignedCommentPage>()
        val old = state.load(
            1,
            isRefresh = true,
            fetch = { withContext(NonCancellable) { oldResponse.await() } },
            onError = { throw it },
        )!!
        runCurrent()
        state.load(1, isRefresh = true, fetch = { page(1, "new") }, onError = { throw it })!!.join()
        oldResponse.complete(page(1, "old"))
        old.join()

        assertEquals(listOf("new"), state.comments.map { it.id })
        assertFalse(state.isRefreshing)
    }

    @Test
    fun `failed append keeps existing comments and exposes the same page for retry`() = runTest {
        val state = CommentScreenState(this)
        state.load(1, fetch = { page(1, "first") }, onError = { throw it })!!.join()
        val failure = IllegalStateException("offline")
        val snackbar = CompletableDeferred<Unit>()
        var error: Throwable? = null
        val failed = state.load(2, fetch = { throw failure }, onError = {
            error = it
            snackbar.await()
        })!!
        runCurrent()

        assertEquals(failure, error)
        assertEquals(2, state.failedPage)
        assertEquals(1, state.currentPage)
        assertEquals(listOf("first"), state.comments.map { it.id })
        assertTrue(state.hasNextPage)
        assertFalse(state.isLoading)

        // Retry is available even while the failure snackbar remains visible.
        val retry = state.load(state.failedPage!!, fetch = {
            page(it, "second", hasNext = false)
        }, onError = { throw it })!!
        retry.join()
        failed.join()
        assertEquals(null, state.failedPage)
        assertEquals(2, state.currentPage)
        assertEquals(listOf("first", "second"), state.comments.map { it.id })
        assertFalse(state.hasNextPage)
        assertFalse(state.isLoading)
    }

    @Test
    fun `late failed append cannot mark a successful refresh as failed`() = runTest {
        val state = CommentScreenState(this)
        state.load(1, fetch = { page(1, "old") }, onError = { throw it })!!.join()
        val response = CompletableDeferred<Unit>()
        val append = state.load(2, fetch = {
            withContext(NonCancellable) {
                response.await()
                error("late failure")
            }
        }, onError = { error("stale error callback") })!!
        runCurrent()
        state.load(1, isRefresh = true, fetch = { page(1, "fresh") }, onError = { throw it })!!.join()
        response.complete(Unit)
        append.join()

        assertEquals(null, state.failedPage)
        assertEquals(listOf("fresh"), state.comments.map { it.id })
        assertFalse(state.isLoading)
        assertFalse(state.isRefreshing)
    }

    @Test
    fun `successful refresh invalidates loaded replies and rejects their delayed callbacks`() = runTest {
        val state = CommentScreenState(this)
        state.load(1, fetch = { page(1, "parent") }, onError = { throw it })!!.join()
        val oldVersion = state.refreshVersion
        state.updateReplies("parent", oldVersion, listOf(comment("old reply")), 2, true)

        state.load(1, isRefresh = true, fetch = { page(1, "parent") }, onError = { throw it })!!.join()
        assertTrue(state.replyCache.isEmpty())
        assertTrue(state.replyPagination.isEmpty())
        state.updateReplies("parent", oldVersion, listOf(comment("delayed old reply")), 3, false)
        assertTrue(state.replyCache.isEmpty())

        state.updateReplies("parent", state.refreshVersion, listOf(comment("new reply")), 1, false)
        assertEquals("new reply", state.replyCache.getValue("parent").single().id)
    }

    @Test
    fun `screen retains likes for parent and cached replies after item state is discarded`() = runTest {
        val state = CommentScreenState(this)
        state.load(1, fetch = { page(1, "parent") }, onError = { throw it })!!.join()
        state.updateReplies("parent", state.refreshVersion, listOf(comment("reply")), 1, false)

        state.confirmLike("parent")
        state.confirmLike("reply")
        // A newly composed item reads these screen-owned values rather than its original network object.
        assertTrue(state.comments.single().isLiked)
        assertEquals(1, state.comments.single().likesCount)
        assertTrue(state.replyCache.getValue("parent").single().isLiked)
        assertEquals(1, state.replyCache.getValue("parent").single().likesCount)

        state.confirmLike("reply")
        assertFalse(state.replyCache.getValue("parent").single().isLiked)
        assertEquals(0, state.replyCache.getValue("parent").single().likesCount)
    }

    @Test
    fun `successful send preserves text and reply target edited during the request`() = runTest {
        val state = CommentScreenState(this)
        val response = CompletableDeferred<Result<Unit>>()
        val oldTarget = comment("old target")
        val newTarget = comment("new target")
        state.inputText = "  first draft  "
        state.replyTarget = oldTarget
        var posted: Pair<String, AlignedComment?>? = null
        val submit = state.submit(
            post = { text, target ->
                posted = text to target
                response.await()
            },
            onSuccess = {},
            onError = { throw it },
        )!!
        runCurrent()
        assertEquals("first draft" to oldTarget, posted)
        state.inputText = "second draft"
        state.replyTarget = newTarget
        response.complete(Result.success(Unit))
        submit.join()

        assertEquals("second draft", state.inputText)
        assertEquals(newTarget, state.replyTarget)
        assertFalse(state.isSubmitting)
    }

    @Test
    fun `unchanged successful draft is cleared and failed draft is retained`() = runTest {
        val state = CommentScreenState(this)
        state.inputText = "sent"
        state.replyTarget = comment("target")
        state.submit(post = { _, _ -> Result.success(Unit) }, onSuccess = {}, onError = { throw it })!!.join()
        assertEquals("", state.inputText)
        assertEquals(null, state.replyTarget)

        val failure = IllegalStateException("offline")
        var error: Throwable? = null
        state.inputText = "retry me"
        state.submit(post = { _, _ -> Result.failure(failure) }, onSuccess = {}, onError = { error = it })!!.join()
        assertEquals("retry me", state.inputText)
        assertEquals(failure, error)
        assertFalse(state.isSubmitting)
    }

    private fun comment(id: String) = AlignedComment(id = id, author = "author", content = id)

    private fun page(number: Int, id: String, hasNext: Boolean = true) = AlignedCommentPage(
        comments = listOf(comment(id)),
        currentPage = number,
        totalPages = 3,
        totalComments = 3,
        hasNextPage = hasNext,
    )
}
