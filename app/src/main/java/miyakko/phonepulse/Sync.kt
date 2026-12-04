package miyakko.phonepulse

import android.content.Context
import org.json.JSONArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * 采集 → 组包 → 投递。组包与投递分开，UI 的「发送前预览」复用同一个 buildEvents，
 * 看到的就是真正会发出去的内容。
 */
object Sync {
    private val mutex = Mutex()

    data class Snapshot(
        val battery: Int? = null,
        val charging: Boolean? = null,
        val screenOn: Boolean? = null,
        val dnd: Boolean? = null,
        val network: String? = null,
        val screenMinutes: Int? = null,
        val unlocks: Int? = null,
        val steps: Long? = null,
        val sleepMinutes: Long? = null,
        val sleepStart: String? = null,
        val sleepEnd: String? = null,
        val screen: List<Signals.ScreenEvent> = emptyList(),
        val apps: List<Signals.AppUse> = emptyList()
    )

    data class Outcome(val ok: Boolean, val kind: String, val message: String, val sent: Int)

    suspend fun collect(context: Context): Snapshot = withContext(Dispatchers.IO) {
        val battery = Collector.battery(context)
        val state = Collector.state(context)
        val usage = Collector.usage(context)
        val sleep = HealthRead.lastSleep(context)
        val steps = HealthRead.stepsToday(context) ?: Signals.todaySteps(context, Prefs(context))
        val screen = Signals.screenEvents(context, System.currentTimeMillis() - 24 * 3600_000L)
        val apps = Signals.appUsage(context)
        Snapshot(
            battery = battery?.optInt("level")?.takeIf { battery.has("level") },
            charging = if (battery?.has("charging") == true) battery.optBoolean("charging") else null,
            screenOn = if (state?.has("screenOn") == true) state.optBoolean("screenOn") else null,
            dnd = if (state?.has("dnd") == true) state.optBoolean("dnd") else null,
            network = state?.optString("network")?.takeIf { it.isNotEmpty() },
            screenMinutes = usage?.first,
            unlocks = usage?.second,
            steps = steps,
            sleepMinutes = sleep?.optLong("minutes")?.takeIf { sleep.has("minutes") },
            sleepStart = sleep?.optString("start")?.takeIf { it.isNotEmpty() },
            sleepEnd = sleep?.optString("end")?.takeIf { it.isNotEmpty() },
            screen = screen,
            apps = apps
        )
    }

    /** 只保留今天真正采到的字段；缺的整条不发，服务端 tool 会把它们列进 missing。 */
    fun buildEvents(snapshot: Snapshot): JSONArray {
        val now = OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        val events = JSONArray()

        if (snapshot.battery != null) {
            val data = JSONObject().put("level", snapshot.battery)
            snapshot.charging?.let { data.put("charging", it) }
            events.put(JSONObject().put("kind", "battery").put("at", now).put("data", data))
        }

        val stateData = JSONObject()
        snapshot.dnd?.let { stateData.put("dnd", it) }
        snapshot.screenOn?.let { stateData.put("screenOn", it) }
        snapshot.network?.let { stateData.put("network", it) }
        if (stateData.length() > 0) {
            events.put(JSONObject().put("kind", "state").put("at", now).put("data", stateData))
        }

        val daily = JSONObject()
        snapshot.steps?.let { daily.put("steps", it) }
        snapshot.screenMinutes?.let { daily.put("screenMinutes", it) }
        snapshot.unlocks?.let { daily.put("unlocks", it) }
        if (daily.length() > 0) {
            val day = java.time.LocalDate.now().toString()
            events.put(JSONObject().put("kind", "daily").put("day", day).put("at", now).put("data", daily))
        }

        for (event in snapshot.screen) {
            events.put(
                JSONObject()
                    .put("kind", "screen")
                    .put("at", isoOf(event.at))
                    .put("data", JSONObject().put("on", event.on))
            )
        }

        if (snapshot.apps.isNotEmpty()) {
            val apps = JSONArray()
            var total = 0
            for (app in snapshot.apps) {
                apps.put(JSONObject().put("name", app.name).put("minutes", app.minutes))
                total += app.minutes
            }
            val data = JSONObject().put("apps", apps).put("totalMinutes", total)
            events.put(
                JSONObject()
                    .put("kind", "usage")
                    .put("day", java.time.LocalDate.now().toString())
                    .put("at", now)
                    .put("data", data)
            )
        }

        if (snapshot.sleepEnd != null && snapshot.sleepStart != null) {
            val data = JSONObject()
                .put("start", snapshot.sleepStart)
                .put("end", snapshot.sleepEnd)
            snapshot.sleepMinutes?.let { data.put("minutes", it) }
            events.put(JSONObject().put("kind", "sleep").put("data", data))
        }
        return events
    }

    private fun isoOf(ms: Long): String =
        java.time.Instant.ofEpochMilli(ms)
            .atZone(java.time.ZoneId.systemDefault())
            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    fun payloadOf(snapshot: Snapshot): JSONObject {
        val now = OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        return JSONObject()
            .put("v", 1)
            .put("device", Collector.deviceId())
            .put("sentAt", now)
            .put("events", buildEvents(snapshot))
    }

    /**
     * @param budgetMs 大于 0 时整轮网络操作受这个预算约束（闹钟唤醒只有几秒窗口）；
     *                 预算用完把剩余 payload 留在队列里，下一次接着发。
     */
    suspend fun run(context: Context, manual: Boolean = false, budgetMs: Long = 0L): Outcome = mutex.withLock {
        val prefs = Prefs(context)
        val deadline = if (budgetMs > 0L) System.currentTimeMillis() + budgetMs else Long.MAX_VALUE
        if (!prefs.paired) return Outcome(false, "unpaired", "还没有配对服务器", 0)
        if (!manual && prefs.quiet(Collector.nowHabit())) return Outcome(true, "quiet", "静默时段，本次跳过", 0)

        val snapshot = collect(context)
        val events = buildEvents(snapshot)
        if (events.length() == 0) return Outcome(false, "empty", "没有可上报的字段（权限未授予？）", 0)

        val queue = (Outbox.read(context) + payloadOf(snapshot).toString()).distinct().toMutableList()
        var sent = 0
        while (queue.isNotEmpty()) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) {
                Outbox.write(context, queue)
                return Outcome(false, "deferred", "本轮时间预算用完，剩余 ${queue.size} 条排队", sent)
            }
            val payload = queue.first()
            val timeoutMs = remaining.coerceAtMost(Net.DEFAULT_TIMEOUT_MS.toLong()).toInt()
            when (val result = Net.post("${prefs.serverUrl}/phone/v1/ingest", prefs.token, payload, timeoutMs)) {
                is Net.Result.Failure -> {
                    Outbox.write(context, queue)
                    prefs.lastError = "${result.kind}: ${result.message}"
                    return Outcome(false, result.kind, result.message, sent)
                }
                is Net.Result.Ok -> {
                    queue.removeAt(0)
                    sent += 1
                    Outbox.write(context, queue)
                }
            }
        }
        prefs.lastReportAt = System.currentTimeMillis()
        prefs.lastError = ""
        // 每一轮成功上报之后都按最新节拍重排下一次唤醒（手动、WorkManager、闹钟三条路径共用）。
        Alarms.scheduleNext(context)
        return Outcome(true, "ok", "已上报", sent)
    }

    suspend fun ping(context: Context): Outcome {
        val prefs = Prefs(context)
        if (!prefs.paired) return Outcome(false, "unpaired", "还没有配对服务器", 0)
        return when (val result = Net.get("${prefs.serverUrl}/phone/v1/ping", prefs.token)) {
            is Net.Result.Ok -> Outcome(true, "ok", "连接正常", 0)
            is Net.Result.Failure -> Outcome(false, result.kind, result.message, 0)
        }
    }
}
