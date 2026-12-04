package miyakko.phonepulse

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.Instant
import java.time.ZoneId

/**
 * 节拍唤醒：一次性的 `setAndAllowWhileIdle`，不靠轮询，也不需要精确闹钟权限。
 * 每次醒来只上报一轮再排下一次；要醒的时刻落在静默时段里，就直接排到静默结束。
 */
object Alarms {
    const val ACTION_TICK = "miyakko.phonepulse.ALARM_TICK"

    /** 排下一次唤醒；没配对就清掉旧的。 */
    fun scheduleNext(context: Context) {
        val prefs = Prefs(context)
        if (!prefs.paired) {
            cancel(context)
            return
        }
        val at = nextAt(prefs, System.currentTimeMillis())
        alarmManager(context).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(context))
    }

    fun cancel(context: Context) {
        val intent = pending(context)
        alarmManager(context).cancel(intent)
        intent.cancel()
    }

    /** 下一次该醒的时刻：到点（或已过）就是现在，否则按节拍；落进静默时段就往静默结束挪。 */
    fun nextAt(prefs: Prefs, now: Long): Long {
        val interval = prefs.intervalMinutes * 60_000L
        var at = maxOf(now + GRACE_MS, prefs.lastReportAt + interval)
        if (prefs.quiet(hourOf(at))) at = quietEnd(prefs, at)
        return at
    }

    private fun hourOf(at: Long): Int =
        Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).hour

    private fun quietEnd(prefs: Prefs, from: Long): Long {
        val zone = ZoneId.systemDefault()
        val day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        val today = day.atTime(prefs.quietEnd, 0).atZone(zone).toInstant().toEpochMilli()
        val end = if (today > from) today else day.plusDays(1).atTime(prefs.quietEnd, 0).atZone(zone).toInstant().toEpochMilli()
        return end + GRACE_MS
    }

    private fun alarmManager(context: Context) = context.getSystemService(AlarmManager::class.java)

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, PulseAlarmReceiver::class.java).setAction(ACTION_TICK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private const val REQUEST_CODE = 7

    /** 现在醒来时留一点余量，避免和上一轮上报撞在同一秒。 */
    private const val GRACE_MS = 3_000L
}
