package miyakko.phonepulse

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 低功耗节拍唤醒：一次性 `setAndAllowWhileIdle`，无轮询、无需精确闹钟权限。
 *
 * 省电关键修复：
 * 1) 失败时使用指数退避（2m → 4m → 8m → 16m → 上限为上报间隔），绝不因 lastReportAt 未更新而陷入 3 秒死循环。
 * 2) 落入静默时段时直接排到静默结束，夜间 0 唤醒。
 */
object Alarms {
    const val ACTION_TICK = "miyakko.phonepulse.ALARM_TICK"
    private const val REQUEST_CODE = 7
    private const val GRACE_MS = 3_000L
    private const val BASE_BACKOFF_MS = 2 * 60_000L

    fun scheduleNext(context: Context): Long {
        val prefs = Prefs(context)
        if (!prefs.paired) {
            cancel(context)
            return 0L
        }
        val at = nextAt(prefs, System.currentTimeMillis())
        alarmManager(context).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(context))
        prefs.nextAlarmAt = at
        return at
    }

    fun cancel(context: Context) {
        val intent = pending(context)
        alarmManager(context).cancel(intent)
        intent.cancel()
        Prefs(context).nextAlarmAt = 0L
    }

    fun nextAt(prefs: Prefs, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        computeNextAt(
            intervalMinutes = prefs.intervalMinutes,
            lastReportAt = prefs.lastReportAt,
            lastAttemptAt = prefs.lastAttemptAt,
            consecutiveFailures = prefs.consecutiveFailures,
            quietStart = prefs.quietStart,
            quietEnd = prefs.quietEnd,
            now = now,
            zone = zone
        )

    fun computeNextAt(
        intervalMinutes: Int,
        lastReportAt: Long,
        lastAttemptAt: Long,
        consecutiveFailures: Int,
        quietStart: Int,
        quietEnd: Int,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Long {
        val interval = intervalMinutes.coerceAtLeast(15) * 60_000L
        var at = if (consecutiveFailures > 0) {
            val shift = (consecutiveFailures - 1).coerceIn(0, 6)
            val backoff = (BASE_BACKOFF_MS shl shift).coerceAtMost(interval)
            val anchor = maxOf(lastAttemptAt, now)
            anchor + backoff
        } else if (lastReportAt <= 0L) {
            now + interval
        } else {
            val target = lastReportAt + interval
            if (target > now + GRACE_MS) target else now + interval
        }
        if (isQuietHour(hourOf(at, zone), quietStart, quietEnd)) {
            at = quietEndMs(quietEnd, at, zone)
        }
        return at
    }

    fun nextAtClock(prefs: Prefs, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        val at = nextAt(prefs, now, zone)
        return Instant.ofEpochMilli(at).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
    }

    private fun isQuietHour(hour: Int, start: Int, end: Int): Boolean {
        if (start == end) return false
        return if (start < end) hour in start until end else hour >= start || hour < end
    }

    private fun hourOf(at: Long, zone: ZoneId): Int =
        Instant.ofEpochMilli(at).atZone(zone).hour

    private fun quietEndMs(quietEnd: Int, from: Long, zone: ZoneId): Long {
        val day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        val today = day.atTime(quietEnd, 0).atZone(zone).toInstant().toEpochMilli()
        val end = if (today > from) today else day.plusDays(1).atTime(quietEnd, 0).atZone(zone).toInstant().toEpochMilli()
        return end + GRACE_MS
    }

    private fun alarmManager(context: Context) = context.getSystemService(AlarmManager::class.java)

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, PulseAlarmReceiver::class.java).setAction(ACTION_TICK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
}
