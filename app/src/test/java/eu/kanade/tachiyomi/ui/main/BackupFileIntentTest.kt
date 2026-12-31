package eu.kanade.tachiyomi.ui.main

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackupFileIntentTest {

    private val resolver = mockk<ContentResolver>()
    private val context = mockk<Context> {
        every { contentResolver } returns resolver
    }
    private val uri = mockk<Uri> {
        every { scheme } returns "content"
        every { lastPathSegment } returns "123"
    }
    private val intent = mockk<Intent> {
        every { action } returns Intent.ACTION_VIEW
        every { data } returns uri
        every { type } returns "application/octet-stream"
    }

    @Test
    fun `opaque content URI uses display name and closes cursor`() {
        val cursor = displayName("backup.TACHIBK")
        every { resolver.getType(uri) } returns "application/octet-stream"

        assertTrue(context.isBackupFileIntent(intent))
        verify(exactly = 1) { cursor.close() }
    }

    @Test
    fun `dedicated MIME accepts opaque URI without querying metadata`() {
        every { intent.type } returns BACKUP_MIME_TYPE

        assertTrue(context.isBackupFileIntent(intent))
        verify(exactly = 0) { resolver.getType(any()) }
        verify(exactly = 0) { resolver.query(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `provider MIME is checked when sender MIME is generic`() {
        every { resolver.getType(uri) } returns BACKUP_MIME_TYPE

        assertTrue(context.isBackupFileIntent(intent))
    }

    @Test
    fun `generic MIME alone does not accept unrelated documents`() {
        val _ = displayName("document.pdf")

        commonProviderMimeTypes.forEach { mime ->
            every { intent.type } returns mime
            every { resolver.getType(uri) } returns mime

            assertFalse(context.isBackupFileIntent(intent), mime)
        }
    }

    @Test
    fun `common provider MIME accepts opaque URI with backup display name`() {
        val _ = displayName("backup.tachibk")

        commonProviderMimeTypes.forEach { mime ->
            every { intent.type } returns mime
            every { resolver.getType(uri) } returns mime

            assertTrue(context.isBackupFileIntent(intent), mime)
        }
        verify(exactly = 3) { resolver.query(uri, any(), null, null, null) }
    }

    @Test
    fun `common provider MIME without backup filename is rejected`() {
        every { resolver.query(uri, any(), null, null, null) } returns null

        commonProviderMimeTypes.forEach { mime ->
            every { intent.type } returns mime
            every { resolver.getType(uri) } returns mime

            assertFalse(context.isBackupFileIntent(intent), mime)
        }
    }

    @Test
    fun `MIME provider failure still allows display name fallback`() {
        val _ = displayName("backup.tachibk")
        every { resolver.getType(uri) } throws SecurityException("No MIME metadata")

        assertTrue(context.isBackupFileIntent(intent))
    }

    @Test
    fun `unreadable provider metadata does not crash`() {
        every { resolver.getType(uri) } returns null
        every { resolver.query(uri, any(), null, null, null) } throws SecurityException("No access")

        assertFalse(context.isBackupFileIntent(intent))
    }

    @Test
    fun `filename in file URI is accepted without content resolver access`() {
        every { uri.scheme } returns "file"
        every { uri.lastPathSegment } returns "backup.tachibk"

        assertTrue(context.isBackupFileIntent(intent))
    }

    @Test
    fun `web URLs and other actions are rejected even with backup names`() {
        every { uri.scheme } returns "https"
        every { uri.lastPathSegment } returns "backup.tachibk"
        assertFalse(context.isBackupFileIntent(intent))

        every { uri.scheme } returns "content"
        every { intent.action } returns Intent.ACTION_SEND
        assertFalse(context.isBackupFileIntent(intent))
    }

    private fun displayName(name: String): Cursor {
        val cursor = mockk<Cursor>(relaxed = true) {
            every { moveToFirst() } returns true
            every { getColumnIndex(OpenableColumns.DISPLAY_NAME) } returns 0
            every { getString(0) } returns name
        }
        every { resolver.query(uri, any(), null, null, null) } returns cursor
        return cursor
    }

    private val commonProviderMimeTypes = listOf(
        "application/octet-stream",
        "application/gzip",
        "application/x-gzip",
    )
}
