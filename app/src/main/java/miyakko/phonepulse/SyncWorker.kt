package miyakko.phonepulse

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * WorkManager 仅作兜底安全网：
 * 1) 加上 CONNECTED 网络约束，无网时系统直接延迟，零无效唤醒。
 * 2) 新鲜度守卫：如果主闹钟刚在节拍 75% 内成功上报且无离线积压，直接跳过，避免与闹钟重复采集耗电。
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val prefs = Prefs(app)
        if (!prefs.paired) return Result.success()

        val intervalMs = prefs.intervalMinutes.coerceAtLeast(15) * 60_000L
        val ageMs = System.currentTimeMillis() - prefs.lastReportAt
        val fresh = prefs.lastReportAt > 0L && ageMs in 0L until (intervalMs * 75L / 100L)
        if (fresh && Outbox.size(app) == 0) {
            return Result.success()
        }

        val outcome = Sync.run(app, manual = false)
        return if (outcome.ok || outcome.kind == "quiet") Result.success() else Result.retry()
    }
}

object Scheduler {
    private const val NAME = "phone-pulse-sync"

    private fun networkConstraint() = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    fun apply(context: Context) {
        val minutes = Prefs(context).intervalMinutes.toLong().coerceAtLeast(15)
        val request = PeriodicWorkRequestBuilder<SyncWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(networkConstraint())
            .setInitialDelay(minutes, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun syncNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(networkConstraint())
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(NAME)
    }
}
