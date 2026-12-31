package miyakko.phonepulse

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 一次性闹钟唤醒：6 秒预算内完成采集与推送，绝不阻塞主线程。
 * 失败时 Sync.run 会记录指数退避，finally 排定下一次唤醒，杜绝离线死循环耗电。
 */
class PulseAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Alarms.ACTION_TICK) return
        val app = context.applicationContext
        val prefs = Prefs(app)
        if (!prefs.paired) {
            Alarms.cancel(app)
            return
        }
        // 兜底：先落盘本次尝试时间并排好下一次闹钟，进程随后被杀也不会断链
        prefs.lastAttemptAt = System.currentTimeMillis()
        Alarms.scheduleNext(app)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                if (prefs.quiet(Collector.nowHour())) {
                    PulseService.publishStatus(app, "夜间静默中 · ${prefs.quietEnd.toString().padStart(2, '0')}:00 恢复")
                } else {
                    val outcome = Sync.run(app, budgetMs = BUDGET_MS)
                    Log.i(TAG, "alarm sync ok=${outcome.ok} kind=${outcome.kind} sent=${outcome.sent}")
                    PulseService.publishStatus(app, PulseService.outcomeText(app, outcome))
                }
            } catch (error: Exception) {
                Log.w(TAG, "alarm sync failed", error)
                prefs.recordFailure(System.currentTimeMillis(), "error", "后台同步异常，稍后重试")
                PulseService.publishStatus(app, "等待下次重试")
            } finally {
                Alarms.scheduleNext(app)
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "PhonePulseAlarm"
        private const val BUDGET_MS = 6_000L
    }
}
