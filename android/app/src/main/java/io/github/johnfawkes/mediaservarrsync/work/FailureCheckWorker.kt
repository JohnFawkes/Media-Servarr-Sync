package io.github.johnfawkes.mediaservarrsync.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.johnfawkes.mediaservarrsync.container
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import kotlinx.coroutines.flow.first

/**
 * Looks for syncs that failed since the last check. The first run after
 * signing in only records where "now" is, so old failures don't flood the
 * notification shade.
 */
class FailureCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        c.sessions.current() ?: return Result.success()
        val alerts = c.sessions.alerts.first()
        if (!alerts.enabled) return Result.success()

        if (alerts.lastSeenFailureId == 0L) {
            return when (val r = c.repository.latestId()) {
                is ApiResult.Ok -> {
                    c.sessions.setLastSeenFailure(r.value.items.firstOrNull()?.id ?: 1L)
                    Result.success()
                }
                is ApiResult.Err -> if (r.signedOut) Result.success() else Result.retry()
            }
        }
        return when (val r = c.repository.failuresAfter(alerts.lastSeenFailureId)) {
            is ApiResult.Ok -> {
                // Newest first from the server; notify oldest first.
                val fresh = r.value.items.filter { it.canRetry }.sortedBy { it.id }
                Alerts.showFailures(applicationContext, fresh)
                r.value.items.maxOfOrNull { it.id }?.let { c.sessions.setLastSeenFailure(it) }
                Result.success()
            }
            is ApiResult.Err -> if (r.signedOut) Result.success() else Result.retry()
        }
    }
}
