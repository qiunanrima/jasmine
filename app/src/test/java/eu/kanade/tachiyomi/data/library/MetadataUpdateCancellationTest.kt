package eu.kanade.tachiyomi.data.library

import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.UUID

class MetadataUpdateCancellationTest {
    @Test
    fun `only running library workers are cancelled and only scheduled updates are requeued`() = runTest {
        // Metadata now runs in LibraryUpdateWorker. Old separate jobs may still be registered during an upgrade.
        val manager = mockk<WorkManager>(relaxed = true)
        val legacy = job("MetadataUpdate")
        val automatic = job("LibraryUpdate", "LibraryUpdate-auto")
        val manual = job("LibraryUpdate", "LibraryUpdate-manual")
        val queued = job("LibraryUpdate").also { every { it.state } returns WorkInfo.State.ENQUEUED }
        every { manager.getWorkInfosFlow(any()) } returns flowOf(listOf(legacy, automatic, manual, queued))

        var calls = 0
        LibraryUpdateWorker.stopRunningUpdates(manager) { calls++ }

        val cancelled = mutableListOf<UUID>()
        verify(exactly = 2) { manager.cancelWorkById(capture(cancelled)) }
        assertEquals(setOf(automatic.id, manual.id), cancelled.toSet())
        assertEquals(1, calls)
    }

    private fun job(vararg names: String) = mockk<WorkInfo> {
        every { tags } returns names.toSet()
        every { state } returns WorkInfo.State.RUNNING
        every { id } returns UUID.randomUUID()
    }
}
