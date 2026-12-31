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
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import java.lang.reflect.Proxy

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
        writer.enqueue(
            ChapterUpdate(1) {
                lastPageRead = 8
            },
        )
        runCurrent()
        writer.enqueue(
            ChapterUpdate(1) {
                lastPageRead = 9
            },
        )
        writer.enqueue(
            ChapterUpdate(1) {
                lastPageRead = 3
            },
        )
        writer.close()
        runCurrent()
        assertEquals(emptyList<ChapterUpdate>(), written)

        releaseFirstWrite.complete(Unit)
        runCurrent()
        assertEquals(listOf(8, 9, 3), written.map { it.lastPageRead })
    }

    @Test
    fun `completion work and chapter transitions share the persistence order`() = runTest {
        val completed = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val writer = ReaderProgressWriter(this) { events += "write ${it.id}:${it.lastPageRead}" }
        writer.enqueue(
            ChapterUpdate(1) {
                lastPageRead = 10
                read = true
            },
        ) {
            completed.await()
            events += "complete 1"
        }
        writer.enqueue(
            ChapterUpdate(2) {
                lastPageRead = 0
            },
        )
        writer.close()
        runCurrent()
        assertEquals(listOf("write 1:10"), events)

        completed.complete(Unit)
        runCurrent()
        assertEquals(listOf("write 1:10", "complete 1", "write 2:0"), events)
    }

    @Test
    fun `closing the reader drains accepted selections after scope cancellation`() = runTest {
        val scope = CoroutineScope(coroutineContext + Job())
        val release = CompletableDeferred<Unit>()
        val written = mutableListOf<Int?>()
        val writer = ReaderProgressWriter(scope) { update ->
            release.await()
            written += update.lastPageRead
        }
        writer.enqueue(
            ChapterUpdate(1) {
                lastPageRead = 4
            },
        )
        writer.enqueue(
            ChapterUpdate(1) {
                lastPageRead = 2
            },
        )
        runCurrent()
        writer.close()
        scope.cancel()
        release.complete(Unit)
        runCurrent()

        assertEquals(listOf(4, 2), written)
    }

    @Test
    fun `restore waits for final progress and keeps other paused chapters`() = runTest {
        val scope = CoroutineScope(coroutineContext + Job())
        val releaseWrite = CompletableDeferred<Unit>()
        val paused = linkedSetOf(1L, 2L, 3L)
        var restored: List<Long>? = null
        val writer = ReaderProgressWriter(scope) { releaseWrite.await() }
        writer.enqueue(
            ChapterUpdate(1) {
                read = true
            },
        ) { paused.remove(1) }
        writer.close { restored = paused.toList() }
        scope.cancel()
        runCurrent()
        assertEquals(null, restored)

        releaseWrite.complete(Unit)
        runCurrent()
        assertEquals(listOf(2L, 3L), restored)
    }

    @Test
    fun `repository failure through UpdateChapter skips completion and restores paused downloads on close`() = runTest {
        val scope = CoroutineScope(coroutineContext + Job())
        val releaseWrite = CompletableDeferred<Unit>()
        val attempted = mutableListOf<ChapterUpdate>()
        val updateChapter = UpdateChapter(
            repository { update ->
                attempted += update
                releaseWrite.await()
                throw IllegalStateException("database write failed")
            },
        )
        val paused = linkedSetOf(1L, 2L)
        var completed = false
        var restored: List<Long>? = null
        val writer = ReaderProgressWriter(scope) { updateChapter.awaitOrThrow(it) }
        val update = ChapterUpdate(1) {
            read = true
            lastPageRead = 17
        }
        writer.enqueue(update) {
            completed = true
            paused.remove(update.id)
        }
        runCurrent()
        assertEquals(listOf(update), attempted)
        writer.close { restored = paused.toList() }
        scope.cancel()
        runCurrent()
        assertEquals(null, restored)

        releaseWrite.complete(Unit)
        runCurrent()
        assertEquals(false, completed)
        assertEquals(listOf(1L, 2L), restored)
    }

    @Test
    fun `repository failure does not prevent later chapter persistence and completion`() = runTest {
        val persisted = mutableListOf<Long>()
        val completed = mutableListOf<Long>()
        val paused = linkedSetOf(1L, 2L, 3L)
        var restored: List<Long>? = null
        val updateChapter = UpdateChapter(
            repository { update ->
                if (update.id == 1L) throw IllegalStateException("database write failed")
                persisted += update.id
            },
        )
        val writer = ReaderProgressWriter(this) { updateChapter.awaitOrThrow(it) }
        for (id in listOf(1L, 2L)) {
            writer.enqueue(
                ChapterUpdate(id) {
                    read = true
                },
            ) {
                completed += id
                paused.remove(id)
            }
        }
        writer.close { restored = paused.toList() }
        runCurrent()

        assertEquals(listOf(2L), persisted)
        assertEquals(listOf(2L), completed)
        assertEquals(listOf(1L, 3L), restored)
    }

    @Test
    fun `legacy UpdateChapter await methods keep their failure swallowing contract`() = runTest {
        val attempted = mutableListOf<String>()
        val repository = Proxy.newProxyInstance(
            ChapterRepository::class.java.classLoader,
            arrayOf(ChapterRepository::class.java),
        ) { _, method, _ ->
            attempted += method.name
            throw IllegalStateException("database write failed")
        } as ChapterRepository
        val updateChapter = UpdateChapter(repository)
        val update = ChapterUpdate(1) {
            read = true
        }

        updateChapter.await(update)
        updateChapter.awaitAll(listOf(update))

        assertEquals(listOf("update", "updateAll"), attempted)
    }

    private fun repository(persist: suspend (ChapterUpdate) -> Unit): ChapterRepository {
        val unusedMethods = Proxy.newProxyInstance(
            ChapterRepository::class.java.classLoader,
            arrayOf(ChapterRepository::class.java),
        ) { _, method, _ -> error("Unexpected repository call: ${method.name}") } as ChapterRepository
        return object : ChapterRepository by unusedMethods {
            override suspend fun update(chapterUpdate: ChapterUpdate) = persist(chapterUpdate)
        }
    }
}
