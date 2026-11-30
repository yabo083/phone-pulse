package miyakko.phonepulse

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * 周期上报由 WorkManager 调度：系统允许的节拍下限 15 分钟，用户可配更长。
 * 这里只做一次 Sync.run，失败让 WorkManager 按退避重试，不做自己的轮询。
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val outcome = Sync.run(applicationContext, manual = false)
        return if (outcome.ok || outcome.kind == "quiet") Result.success() else Result.retry()
    }
}

object Scheduler {
    private const val NAME = "phone-pulse-sync"

    fun apply(context: Context) {
        val minutes = Prefs(context).intervalMinutes.toLong().coerceAtLeast(15)
        val request = PeriodicWorkRequestBuilder<SyncWorker>(minutes, TimeUnit.MINUTES)
            .setInitialDelay(1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun syncNow(context: Context) {
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<SyncWorker>().build())
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(NAME)
    }
}
