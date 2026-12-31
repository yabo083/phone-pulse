package miyakko.phonepulse

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.resume

/**
 * 轻量级传感器信号与作息估算：
 * - 计步器改用 suspendCancellableCoroutine + 450ms 超时，绝不阻塞后台线程，拿到首帧立刻注销监听省电。
 * - 修复夜间亮屏时间窗边界，确保晚间 22:00 后与次日白天都能对齐到最近一夜。
 */
object Signals {
    /** 保护 prefs 里的步数基线字段，避免并发采集互相覆盖。 */
    private val stepMutex = Mutex()

    data class ScreenEvent(val at: Long, val on: Boolean)
    data class AppUse(val name: String, val minutes: Int)

    /** 最近一夜 22:00 — 次日 10:00 的时间窗（epoch ms）。 */
    fun nightWindow(now: Long, zone: ZoneId = ZoneId.systemDefault()): Pair<Long, Long> {
        val zdt = Instant.ofEpochMilli(now).atZone(zone)
        val today = zdt.toLocalDate()
        val nightStartDate = if (zdt.hour >= 22) today else today.minusDays(1)
        val start = nightStartDate.atTime(22, 0).atZone(zone).toInstant().toEpochMilli()
        val end = nightStartDate.plusDays(1).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        return start to end
    }

    /** 夜里的熄屏缺口：20:00 后或凌晨 4 点前熄屏，到次日中午前亮屏，缺口 ≥60 分钟，取最长一段。 */
    fun sleepGap(events: List<ScreenEvent>, zone: ZoneId = ZoneId.systemDefault()): Pair<Long, Long>? {
        val hourOf = { at: Long -> Instant.ofEpochMilli(at).atZone(zone).hour }
        var best: Pair<Long, Long>? = null
        for (index in events.indices) {
            val event = events[index]
            if (event.on) continue
            val startHour = hourOf(event.at)
            if (!(startHour >= 20 || startHour <= 4)) continue
            var nextOn: ScreenEvent? = null
            for (j in (index + 1) until events.size) {
                if (events[j].on) {
                    nextOn = events[j]
                    break
                }
            }
            val next = nextOn ?: continue
            if (hourOf(next.at) > 12) continue
            val span = next.at - event.at
            if (span < 60 * 60_000L) continue
            val prevBest = best
            if (prevBest == null || span > (prevBest.second - prevBest.first)) {
                best = event.at to next.at
            }
        }
        return best
    }

    fun hasActivityPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED
    }

    /** 非阻塞读取硬件计步器单帧（最多等待 450ms），拿到后立即注销以节省电量。 */
    suspend fun stepTotal(context: Context, timeoutMs: Long = 450L): Long? {
        if (!hasActivityPermission(context)) return null
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Long?> { cont ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        manager.unregisterListener(this)
                        if (cont.isActive) cont.resume(event.values.firstOrNull()?.toLong())
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
                val ok = try {
                    manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
                } catch (_: Exception) {
                    false
                }
                if (!ok) {
                    manager.unregisterListener(listener)
                    if (cont.isActive) cont.resume(null)
                } else {
                    cont.invokeOnCancellation { manager.unregisterListener(listener) }
                }
            }
        }
    }

    /** 今日步数增量；0 视为未测到增量，留空交由服务端标 missing。 */
    suspend fun todaySteps(context: Context, prefs: Prefs): Long? {
        val total = stepTotal(context) ?: return null
        return stepMutex.withLock {
            val today = LocalDate.now().toString()
            if (prefs.stepDay != today) {
                prefs.stepDay = today
                prefs.stepLastTotal = total
                prefs.stepAccum = 0L
                return@withLock null
            }
            val last = prefs.stepLastTotal
            if (last >= 0) {
                if (total < last) {
                    // 设备重启导致计步器归零：不减少已累计，仅重置基线
                    prefs.stepLastTotal = total
                    return@withLock prefs.stepAccum.takeIf { it > 0 }
                }
                prefs.stepAccum += total - last
            }
            prefs.stepLastTotal = total
            prefs.stepAccum.takeIf { it > 0 }
        }
    }
}
