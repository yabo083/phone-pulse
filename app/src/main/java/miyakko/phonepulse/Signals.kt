package miyakko.phonepulse

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 三个不走 Health Connect 的信号：亮/熄屏时间戳、每应用前台时长、计步器。
 * 都是「主人授权了才读」：没有使用情况访问就返回空，不猜。
 */
object Signals {

    data class ScreenEvent(val at: Long, val on: Boolean)
    data class AppUse(val name: String, val minutes: Int)

    /** 最近 24 小时的亮屏/熄屏事件，按时间升序，最多 80 条。 */
    fun screenEvents(context: Context, sinceMs: Long): List<ScreenEvent> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return emptyList()
        if (!Collector.hasUsageAccess(context)) return emptyList()
        return try {
            val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val events = manager.queryEvents(sinceMs, System.currentTimeMillis())
            val event = UsageEvents.Event()
            val out = ArrayList<ScreenEvent>()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                when (event.eventType) {
                    UsageEvents.Event.SCREEN_INTERACTIVE -> out.add(ScreenEvent(event.timeStamp, true))
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> out.add(ScreenEvent(event.timeStamp, false))
                }
            }
            out.sortBy { it.at }
            if (out.size > 80) out.subList(out.size - 80, out.size) else out
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 今日每个应用的前台时长（分钟），只保留 ≥1 分钟的，取前 12 个；名称取应用标签。 */
    fun appUsage(context: Context, limit: Int = 12): List<AppUse> {
        if (!Collector.hasUsageAccess(context)) return emptyList()
        return try {
            val zone = ZoneId.systemDefault()
            val start = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
            val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val merged = HashMap<String, Long>()
            for (stat in manager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, System.currentTimeMillis())) {
                val foreground = stat.totalTimeInForeground
                if (foreground < 60_000) continue
                val previous = merged[stat.packageName] ?: 0L
                if (foreground > previous) merged[stat.packageName] = foreground
            }
            val pm = context.packageManager
            merged.entries
                .sortedByDescending { it.value }
                .take(limit)
                .map { (pkg, ms) ->
                    val label = try {
                        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                    } catch (_: Exception) {
                        pkg
                    }
                    AppUse(label.take(40), (ms / 60_000).toInt().coerceIn(1, 1440))
                }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 夜里的熄屏缺口：20:00 后或凌晨 4 点前熄屏，到次日中午前亮屏，取最长一段。近似睡眠。 */
    fun sleepGap(events: List<ScreenEvent>, now: Long): Pair<Long, Long>? {
        val zone = ZoneId.systemDefault()
        val hourOf = { at: Long -> java.time.Instant.ofEpochMilli(at).atZone(zone).hour }
        var best: Pair<Long, Long>? = null
        for (index in events.indices) {
            val event = events[index]
            if (event.on) continue
            val startHour = hourOf(event.at)
            if (!(startHour >= 20 || startHour <= 4)) continue
            val next = events.drop(index + 1).firstOrNull { it.on } ?: continue
            if (hourOf(next.at) > 12) continue
            val span = next.at - event.at
            if (span < 60 * 60_000L) continue
            if (best == null || span > (best!!.second - best!!.first)) best = event.at to next.at
        }
        return best
    }

    /** 计步器累计值（开机以来）；没有传感器或读不到时返回 null。 */
    fun stepTotal(context: Context, timeoutMs: Long = 1500): Long? {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return null
        val latch = CountDownLatch(1)
        var value: Long? = null
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (value == null) value = event.values.firstOrNull()?.toLong()
                latch.countDown()
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        return try {
            manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            value
        } catch (_: Exception) {
            null
        } finally {
            manager.unregisterListener(listener)
        }
    }

    /**
     * 今日步数：计步器是开机累计值，按天做基线差。
     * 当天第一次读到时把当前累计值当基线（之前的步数拿不到），重启后不重复扣减。
     */
    fun todaySteps(context: Context, prefs: Prefs): Long? {
        val total = stepTotal(context) ?: return null
        val today = LocalDate.now().toString()
        if (prefs.stepDay != today) {
            prefs.stepDay = today
            prefs.stepLastTotal = total
            prefs.stepAccum = 0L
            return 0L
        }
        val last = prefs.stepLastTotal
        if (last >= 0 && total >= last) prefs.stepAccum += total - last
        prefs.stepLastTotal = total
        // 0 不代表真的没走路，只代表还没测到增量；如实留空让服务端标 missing。
        return prefs.stepAccum.takeIf { it > 0 }
    }
}
