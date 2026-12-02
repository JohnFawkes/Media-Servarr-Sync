package io.github.johnfawkes.mediaservarrsync.work

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.johnfawkes.mediaservarrsync.container
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.HistoryItem

/** The Retry button on a failed-sync notification. */
class RetryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, 0L).takeIf { it > 0 } ?: return
        val request = OneTimeWorkRequestBuilder<RetryWorker>()
            .setInputData(workDataOf(EXTRA_ID to id, EXTRA_PATH to intent.getStringExtra(EXTRA_PATH)))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }

    companion object {
        const val EXTRA_ID = "history_id"
        const val EXTRA_PATH = "path"

        fun pendingIntent(context: Context, item: HistoryItem): PendingIntent =
            PendingIntent.getBroadcast(context, item.id.toInt(),
                Intent(context, RetryReceiver::class.java)
                    .putExtra(EXTRA_ID, item.id).putExtra(EXTRA_PATH, item.path),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}

class RetryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong(RetryReceiver.EXTRA_ID, 0L)
        val path = inputData.getString(RetryReceiver.EXTRA_PATH).orEmpty()
        val item = HistoryItem(id = id, ts = "", label = "", path = path, status = "error")
        val message = when (val r = applicationContext.container.repository.retry(id)) {
            is ApiResult.Ok -> r.value.message ?: "Retry queued"
            is ApiResult.Err -> r.message
        }
        Alerts.showRetryResult(applicationContext, item, message)
        return Result.success()
    }
}
