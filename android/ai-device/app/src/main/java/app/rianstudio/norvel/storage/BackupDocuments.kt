package app.rianstudio.norvel.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal suspend fun writeBackupDocument(context: Context, uri: Uri, encrypted: ByteArray) = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    try {
        requireDeviceUnlocked(context)
        resolver.openOutputStream(uri, "wt")?.use { output ->
            for (offset in encrypted.indices step DEFAULT_BUFFER_SIZE) {
                ensureActive()
                output.write(encrypted, offset, minOf(DEFAULT_BUFFER_SIZE, encrypted.size - offset))
            }
        } ?: throw BackupFailure(BackupIssue.FILE_ACCESS)
        val actual = resolver.openInputStream(uri)?.use { readBackupBytes(it) { ensureActive() } }
        if (actual == null || !encrypted.contentEquals(actual)) throw BackupFailure(BackupIssue.FILE_ACCESS)
    } catch (failure: Exception) {
        // ACTION_CREATE_DOCUMENT grants a newly created document for this export.
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        when (failure) {
            is IOException, is SecurityException, is IllegalArgumentException -> throw BackupFailure(BackupIssue.FILE_ACCESS)
            else -> throw failure
        }
    }
}

internal suspend fun readBackupDocument(context: Context, uri: Uri, code: String): BackupSnapshot =
    withContext(Dispatchers.IO) {
        requireDeviceUnlocked(context)
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { readBackupBytes(it) { ensureActive() } }
                ?: throw BackupFailure(BackupIssue.FILE_ACCESS)
        } catch (_: IOException) {
            throw BackupFailure(BackupIssue.FILE_ACCESS)
        } catch (_: SecurityException) {
            throw BackupFailure(BackupIssue.FILE_ACCESS)
        } catch (_: IllegalArgumentException) {
            throw BackupFailure(BackupIssue.FILE_ACCESS)
        }
        ensureActive()
        MemoryBackup.restore(bytes, code)
    }
