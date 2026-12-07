package eu.kanade.tachiyomi.data.library

import androidx.work.WorkManager
import eu.kanade.tachiyomi.data.notification.Notifications
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class MetadataUpdateCancellationTest {
    @Test
    fun `metadata stop only cancels metadata work and uses a separate progress notification`() {
        val workManager = mockk<WorkManager>(relaxed = true)

        MetadataUpdateJob.stop(workManager)

        verify(exactly = 1) { workManager.cancelAllWorkByTag("MetadataUpdate") }
        verify(exactly = 0) { workManager.cancelAllWorkByTag(match { it != "MetadataUpdate" }) }
        verify(exactly = 0) { workManager.cancelUniqueWork(any()) }
        assertNotEquals(Notifications.ID_LIBRARY_PROGRESS, Notifications.ID_METADATA_PROGRESS)
    }
}
