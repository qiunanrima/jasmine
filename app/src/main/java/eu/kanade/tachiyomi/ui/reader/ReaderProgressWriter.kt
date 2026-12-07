package eu.kanade.tachiyomi.ui.reader

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.ChapterUpdate

/** Persists page selections in arrival order, including selections made while a write is suspended. */
internal class ReaderProgressWriter(
    scope: CoroutineScope,
    private val persist: suspend (ChapterUpdate) -> Unit,
) {
    private class Pending(val update: ChapterUpdate, val onComplete: suspend () -> Unit)

    private val updates = Channel<Pending>(Channel.UNLIMITED)
    private var onDrained: suspend () -> Unit = {}

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                for (pending in updates) {
                    try {
                        persist(pending.update)
                        pending.onComplete()
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e)
                    }
                }
                onDrained()
            }
        }
    }

    fun enqueue(update: ChapterUpdate, onComplete: suspend () -> Unit = {}) {
        updates.trySend(Pending(update, onComplete))
    }

    fun close(onDrained: suspend () -> Unit = {}) {
        // Drain accepted writes even after the view model's scope is cancelled.
        this.onDrained = onDrained
        updates.close()
    }
}
