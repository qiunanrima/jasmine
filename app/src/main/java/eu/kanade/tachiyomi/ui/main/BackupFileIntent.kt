package eu.kanade.tachiyomi.ui.main

import android.content.Context
import android.content.Intent
import android.provider.OpenableColumns
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

internal const val BACKUP_MIME_TYPE = "application/x-tachiyomi-backup"

internal fun Context.isBackupFileIntent(intent: Intent): Boolean {
    if (intent.action != Intent.ACTION_VIEW) return false
    val uri = intent.data ?: return false
    if (uri.scheme != "content" && uri.scheme != "file") return false

    if (isBackupFile(uri.lastPathSegment, intent.type)) return true
    if (uri.scheme != "content") return false

    val providerType = try {
        contentResolver.getType(uri)
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Unable to read backup MIME type" }
        null
    }
    if (isBackupFile(null, providerType)) return true

    return try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            cursor.moveToFirst() && column >= 0 && isBackupFile(cursor.getString(column), null)
        } ?: false
    } catch (e: Exception) {
        logcat(LogPriority.WARN, e) { "Unable to read backup display name" }
        false
    }
}

// Generic binary/gzip MIME types only expose the chooser entry; they do not identify a backup.
private fun isBackupFile(name: String?, mimeType: String?): Boolean =
    name?.endsWith(".tachibk", ignoreCase = true) == true ||
        mimeType?.substringBefore(';')?.trim().equals(BACKUP_MIME_TYPE, ignoreCase = true)
