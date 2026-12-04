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
 * 闹钟醒来时就地跑一轮上报。`goAsync` 只有约 10 秒窗口，所以整轮网络操作压到 6 秒
 * 预算里：发不完就把剩下的留在队列里，下一次接着发。服务被系统杀掉、进程被 OEM
 * 冻结时这条链路照样成立——系统会为广播把进程拉起来。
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
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                if (prefs.quiet(Collector.nowHabit())) {
                    PulseService.publishStatus(app, "静默时段")
                } else {
                    val outcome = Sync.run(app, budgetMs = BUDGET_MS)
                    Log.i(TAG, "alarm sync ok=${outcome.ok} kind=${outcome.kind} sent=${outcome.sent}")
                    PulseService.publishStatus(app, PulseService.outcomeText(app, outcome))
                }
            } catch (error: Exception) {
                Log.w(TAG, "alarm sync failed", error)
                PulseService.publishStatus(app, "上报失败：${error.javaClass.simpleName}")
            } finally {
                Alarms.scheduleNext(app)
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "PhonePulseAlarm"

        /** goAsync 的窗口约 10 秒，留一半给收尾与重排。 */
        private const val BUDGET_MS = 6_000L
    }
}
