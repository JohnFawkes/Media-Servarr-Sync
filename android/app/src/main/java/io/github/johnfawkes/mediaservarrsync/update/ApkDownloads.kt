package io.github.johnfawkes.mediaservarrsync.update

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.io.IOException

sealed interface DownloadStatus {
    /** [total] is 0 until the size is known; [waiting] while paused, usually for a connection. */
    data class Running(val bytes: Long, val total: Long, val waiting: Boolean = false) : DownloadStatus {
        val percent: Int? get() = if (total > 0) (bytes * 100 / total).toInt().coerceIn(0, 100) else null
    }

    data class Done(val file: File) : DownloadStatus
    data class Failed(val message: String) : DownloadStatus

    /** No longer known to the system, e.g. cancelled from its notification. */
    data object Gone : DownloadStatus
}

/** Downloads an update and hands it to the system installer. */
interface ApkDownloads {
    /** Starts downloading [update] and returns the download's id. */
    fun start(update: AppUpdate): Long

    fun status(id: Long): DownloadStatus

    fun cancel(id: Long)

    /** False until the user lets this app install apps; Android asks the first time. */
    fun installAllowed(): Boolean

    /** Opens the system installer on [file]; false if nothing on the phone can. */
    fun install(file: File): Boolean
}

/**
 * Downloads through the system DownloadManager, so a download carries on (with
 * its own notification) after the app is closed, into the app's own external
 * files directory, which needs no storage permission. The installer reads the
 * file through the `${applicationId}.updates` FileProvider.
 */
class SystemApkDownloads(private val context: Context) : ApkDownloads {
    private val manager: DownloadManager = context.getSystemService(DownloadManager::class.java)

    private fun dir(): File? = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)

    override fun start(update: AppUpdate): Long {
        val dir = dir() ?: throw IOException("Storage isn't available")
        // DownloadManager renames rather than overwrites, so clear earlier updates first.
        dir.listFiles { f -> f.name.startsWith(FILE_STEM) }?.forEach { it.delete() }
        val request = DownloadManager.Request(update.apkUrl.toUri())
            .setTitle("Servarr Sync ${update.version}")
            .setDescription("App update")
            .setMimeType(APK_MIME)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, "$FILE_STEM.apk")
        return manager.enqueue(request)
    }

    override fun status(id: Long): DownloadStatus {
        val cursor = manager.query(DownloadManager.Query().setFilterById(id)) ?: return DownloadStatus.Gone
        cursor.use { c ->
            if (!c.moveToFirst()) return DownloadStatus.Gone
            val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            return when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val local = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))?.toUri()?.path?.let(::File)
                    val file = local?.takeIf { it.exists() } ?: dir()?.let { File(it, "$FILE_STEM.apk") }?.takeIf { it.exists() }
                    if (file != null) DownloadStatus.Done(file) else DownloadStatus.Failed("The downloaded file is missing. Try again.")
                }
                DownloadManager.STATUS_FAILED -> DownloadStatus.Failed(failure(reason))
                else -> DownloadStatus.Running(
                    bytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                    total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)).coerceAtLeast(0),
                    waiting = status == DownloadManager.STATUS_PAUSED,
                )
            }
        }
    }

    override fun cancel(id: Long) {
        manager.remove(id)
    }

    override fun installAllowed(): Boolean = context.packageManager.canRequestPackageInstalls()

    override fun install(file: File): Boolean {
        val uri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        } catch (e: IllegalArgumentException) {
            return false
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    private fun failure(reason: Int): String = when (reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "There isn't enough free storage for the update."
        DownloadManager.ERROR_DEVICE_NOT_FOUND -> "Storage isn't available."
        in 400..599 -> "GitHub refused the download (HTTP $reason)."
        else -> "The download was interrupted. Try again."
    }

    companion object {
        const val APK_MIME = "application/vnd.android.package-archive"
        const val FILE_STEM = "servarr-sync-update"
    }
}
