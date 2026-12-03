package io.github.johnfawkes.mediaservarrsync.update

import android.app.Application
import android.app.DownloadManager
import android.content.Intent
import android.os.Environment
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import io.github.johnfawkes.mediaservarrsync.TestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class)
class SystemApkDownloadsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(DownloadManager::class.java)
    private val downloads = SystemApkDownloads(app)
    private val update = AppUpdate("0.32.0", "https://github.com/JohnFawkes/Media-Servarr-Sync/releases/download/v0.32.0/media-servarr-sync-v0.32.0.apk",
        "media-servarr-sync-v0.32.0.apk", 5_000_000, "https://github.com/JohnFawkes/Media-Servarr-Sync/releases/tag/v0.32.0")
    private val folder get() = requireNotNull(app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)).apply { mkdirs() }

    // FileProvider caches its folder mapping in a static field, and Robolectric
    // gives every test a new temporary folder; a phone's folder never moves.
    @Before fun forgetFileProviderPaths() {
        FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() }
    }

    @Test fun downloadsIntoTheAppsOwnFolderWithANotification() {
        File(folder, "servarr-sync-update-1.apk").writeText("left over")
        val id = downloads.start(update)
        val request = shadowOf(shadowOf(manager).getRequest(id))
        assertEquals(update.apkUrl, request.uri.toString())
        assertEquals("Servarr Sync 0.32.0", request.title.toString())
        assertEquals(SystemApkDownloads.APK_MIME, request.mimeType.toString())
        assertEquals(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED, request.notificationVisibility)
        assertEquals(File(folder, "servarr-sync-update.apk").absolutePath, request.destination.path)
        assertFalse("earlier updates are cleared first", File(folder, "servarr-sync-update-1.apk").exists())
    }

    @Test fun reportsProgress() {
        val id = downloads.start(update)
        shadowOf(shadowOf(manager).getRequest(id)).apply {
            status = DownloadManager.STATUS_RUNNING; bytesSoFar = 1_250_000; totalSize = 5_000_000
        }
        val s = downloads.status(id) as DownloadStatus.Running
        assertEquals(25, s.percent)
        assertFalse(s.waiting)
    }

    @Test fun anUnknownDownloadIsGone() {
        assertEquals(DownloadStatus.Gone, downloads.status(9_999))
    }

    @Test fun installOpensTheSystemInstallerThroughTheFileProvider() {
        val apk = File(folder, "servarr-sync-update.apk").apply { writeText("apk") }
        assertTrue(downloads.install(apk))
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(SystemApkDownloads.APK_MIME, intent.type)
        assertEquals("content", intent.data?.scheme)
        assertEquals("${app.packageName}.updates", intent.data?.authority)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test fun aFileOutsideTheUpdatesFolderIsNeverShared() {
        val elsewhere = File(app.filesDir, "secret.apk").apply { writeText("x") }
        assertFalse(downloads.install(elsewhere))
        assertEquals(null, shadowOf(app).nextStartedActivity)
    }
}
