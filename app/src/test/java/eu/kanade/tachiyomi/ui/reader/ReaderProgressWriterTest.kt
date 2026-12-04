package eu.kanade.tachiyomi.ui.reader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.ChapterUpdate

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderProgressWriterTest {
    @Test
    fun `suspended writes preserve selection order including backward navigation`() = runTest {
        val releaseFirstWrite = CompletableDeferred<Unit>()
        val written = mutableListOf<ChapterUpdate>()
        val writer = ReaderProgressWriter(this) { update ->
            if (written.isEmpty()) releaseFirstWrite.await()
            written += update
        }
        writer.enqueue(ChapterUpdate(id = 1, lastPageRead = 8))
        runCurrent()
        writer.enqueue(ChapterUpdate(id = 1, lastPageRead = 9))
        writer.enqueue(ChapterUpdate(id = 1, lastPageRead = 3))
        writer.close()
        runCurrent()
        assertEquals(emptyList<ChapterUpdate>(), written)

        releaseFirstWrite.complete(Unit)
        runCurrent()
        assertEquals(listOf(8L, 9L, 3L), written.map { it.lastPageRead })
    }

    @Test
    fun `completion work and chapter transitions share the persistence order`() = runTest {
        val completed = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val writer = ReaderProgressWriter(this) { events += "write ${it.id}:${it.lastPageRead}" }
        writer.enqueue(ChapterUpdate(id = 1, lastPageRead = 10, read = true)) {
            completed.await()
            events += "complete 1"
        }
        writer.enqueue(ChapterUpdate(id = 2, lastPageRead = 0))
        writer.close()
        runCurrent()
        assertEquals(emptyList<String>(), events)

        completed.complete(Unit)
        runCurrent()
        assertEquals(listOf("complete 1", "write 1:10", "write 2:0"), events)
    }

    @Test
    fun `closing the reader drains accepted selections after scope cancellation`() = runTest {
        val scope = CoroutineScope(coroutineContext + Job())
        val release = CompletableDeferred<Unit>()
        val written = mutableListOf<Long?>()
        val writer = ReaderProgressWriter(scope) { update ->
            release.await()
            written += update.lastPageRead
        }
        writer.enqueue(ChapterUpdate(id = 1, lastPageRead = 4))
        writer.enqueue(ChapterUpdate(id = 1, lastPageRead = 2))
        runCurrent()
        writer.close()
        scope.cancel()
        release.complete(Unit)
        runCurrent()

        assertEquals(listOf(4L, 2L), written)
    }
}
