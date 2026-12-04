package eu.kanade.tachiyomi.data.download

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DownloadJobTest {
    @Test
    fun `download completion cancels the infinite network observer`() = runTest {
        var running = true
        var observing = false
        val network = flow {
            observing = true
            try {
                emit(true)
                awaitCancellation()
            } finally {
                observing = false
            }
        }
        val job = launch { awaitDownloadCompletion(network) { running } }
        runCurrent()
        assertTrue(observing)
        assertTrue(job.isActive)

        running = false
        advanceTimeBy(100)
        runCurrent()

        assertTrue(job.isCompleted)
        assertFalse(observing)
    }

    @Test
    fun `network loss completes the worker wait`() = runTest {
        val job = launch {
            awaitDownloadCompletion(
                flow {
                    emit(false)
                    awaitCancellation()
                },
            ) { true }
        }
        advanceTimeBy(100)
        runCurrent()
        assertTrue(job.isCompleted)
    }

    @Test
    fun `worker cancellation cancels network collection`() = runTest {
        var cancelled = false
        val job = launch {
            awaitDownloadCompletion(
                flow {
                    try {
                        emit(true)
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                },
            ) { true }
        }
        runCurrent()
        job.cancelAndJoin()
        assertTrue(cancelled)
    }
}
