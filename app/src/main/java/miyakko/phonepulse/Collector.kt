package miyakko.phonepulse

import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 设备侧状态：电量、充电、亮屏、勿扰、网络，以及需要「使用情况访问」权限的
 * 屏幕时间与解锁次数。读不到的项返回 null，payload 里直接不出现，不填假值。
 */
object Collector {

    fun deviceId(): String {
        val raw = "${Build.MANUFACTURER}-${Build.MODEL}".lowercase()
        val cleaned = raw.replace(Regex("[^a-z0-9._:-]"), "-").trim('-')
        return cleaned.take(40).ifEmpty { "android" }
    }

    fun battery(context: Context): JSONObject? {
        return try {
            val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (level !in 0..100) return null
            JSONObject().put("level", level).put("charging", battery.isCharging)
        } catch (_: Exception) {
            null
        }
    }

    fun state(context: Context): JSONObject? {
        return try {
            val json = JSONObject()
            val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            json.put("screenOn", power.isInteractive)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            json.put("dnd", nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL)
            json.put("network", networkOf(context))
            json
        } catch (_: Exception) {
            null
        }
    }

    private fun networkOf(context: Context): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return "offline"
        val caps = cm.getNetworkCapabilities(network) ?: return "offline"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    }

    fun hasUsageAccess(context: Context): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** 今日屏幕分钟数与解锁次数；没有权限时返回 null，不要传 0 冒充。 */
    fun usage(context: Context): Pair<Int?, Int?>? {
        if (!hasUsageAccess(context)) return null
        return try {
            val zone = ZoneId.systemDefault()
            val start = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
            val now = Instant.now().toEpochMilli()
            val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            var foreground = 0L
            for (stat in manager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, now)) {
                foreground += stat.totalTimeInForeground.coerceAtLeast(0)
            }
            val minutes = (foreground / 60_000L).coerceIn(0L, 1440L).toInt()
            var unlocks = 0
            val events = manager.queryEvents(start, now)
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.KEYGUARD_HIDDEN) unlocks += 1
            }
            minutes to unlocks.coerceAtMost(5000)
        } catch (_: Exception) {
            null
        }
    }

    fun nowHabit(): Int {
        return try {
            java.time.ZonedDateTime.now().hour
        } catch (_: Exception) {
            0
        }
    }
}
