package io.github.johnfawkes.mediaservarrsync.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import io.github.johnfawkes.mediaservarrsync.MainActivity
import io.github.johnfawkes.mediaservarrsync.R
import io.github.johnfawkes.mediaservarrsync.data.HistoryItem
import java.util.concurrent.TimeUnit

/** Failed-sync notifications and the periodic check that raises them. */
object Alerts {
    const val CHANNEL = "failed_syncs"
    private const val WORK = "failure_check"
    private const val GROUP = "failed_syncs_group"
    private const val SUMMARY_ID = 1

    fun createChannel(context: Context) {
        val channel = NotificationChannel(CHANNEL, context.getString(R.string.channel_failures),
            NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = context.getString(R.string.channel_failures_desc)
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** WorkManager's minimum period is 15 minutes. */
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<FailureCheckWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun notificationId(item: HistoryItem): Int = (1000 + item.id % 1_000_000).toInt()

    /** One notification per failure, grouped under a summary. */
    fun showFailures(context: Context, failures: List<HistoryItem>) {
        if (failures.isEmpty() || !canPost(context)) return
        val nm = NotificationManagerCompat.from(context)
        failures.takeLast(10).forEach { item ->
            try { nm.notify(notificationId(item), failureNotification(context, item)) } catch (_: SecurityException) {}
        }
        if (failures.size > 1) {
            val summary = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("${failures.size} syncs failed")
                .setContentIntent(openFailed(context, 0))
                .setGroup(GROUP).setGroupSummary(true).setAutoCancel(true)
                .build()
            try { nm.notify(SUMMARY_ID, summary) } catch (_: SecurityException) {}
        }
    }

    private fun failureNotification(context: Context, item: HistoryItem) =
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Sync failed: ${displayName(item.path)}")
            .setContentText(item.error.ifBlank { item.path })
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                listOf(item.episodeDisplay, item.error, item.path).filter { it.isNotBlank() }.joinToString("\n")))
            .setContentIntent(openFailed(context, item.id.toInt()))
            .addAction(0, "Retry", RetryReceiver.pendingIntent(context, item))
            .setGroup(GROUP)
            .setAutoCancel(true)
            .build()

    fun showRetryResult(context: Context, item: HistoryItem, message: String) {
        if (!canPost(context)) return
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(displayName(item.path))
            .setContentText(message)
            .setContentIntent(openFailed(context, item.id.toInt()))
            .setGroup(GROUP)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build()
        try { NotificationManagerCompat.from(context).notify(notificationId(item), n) } catch (_: SecurityException) {}
    }

    private fun openFailed(context: Context, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(context, requestCode,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_SHOW_FAILED, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** "/data/media/tv/The Simpsons (1989) [tvdb-71663]/" -> "The Simpsons (1989)" */
    fun displayName(path: String): String =
        path.trimEnd('/').substringAfterLast('/').replace(Regex("""\s*[\[{].*$"""), "").ifBlank { path }
}
