package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category

class BackupCategoryMappingTest {
    @Test
    fun `system category survives backups with no categories`() {
        assertEquals("0", remapBackupCategoryId("0", emptyMap(), emptyMap()))
    }

    @Test
    fun `custom categories map by name while missing categories are skipped`() {
        val backup = mapOf("5" to BackupCategory("Protected", id = 5))
        val local = mapOf("Protected" to Category(12, "Protected", 0, 0))
        assertEquals("12", remapBackupCategoryId("5", backup, local))
        assertEquals("0", remapBackupCategoryId("0", backup, local))
        assertNull(remapBackupCategoryId("9", backup, local))
        assertNull(remapBackupCategoryId("5", backup, emptyMap()))
    }
}
