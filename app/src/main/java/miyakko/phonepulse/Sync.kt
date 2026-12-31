package miyakko.phonepulse

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 采集 → 组包 → 投递。
 * - 单次采集走统一 Collector.collectUsageBundle，大幅降低 CPU/IPC 耗电。
 * - 离线快失败：无网络时直接入队并指数退避，不唤醒射频做无效连接等待。
 */
object Sync {
    private val mutex = Mutex()
    /** 采集互斥：UI 的 collect 与后台 Sync.run 共用，避免并发采集传感器/Health Connect。 */
    private val collectMutex = Mutex()

    data class Snapshot(
        val battery: Int? = null,
        val charging: Boolean? = null,
        val screenOn: Boolean? = null,
        val batterySaver: Boolean? = null,
        val dnd: Boolean? = null,
        val network: String? = null,
        val screenMinutes: Int? = null,
        val unlocks: Int? = null,
        val steps: Long? = null,
        val sleepMinutes: Long? = null,
        val sleepStart: String? = null,
        val sleepEnd: String? = null,
        val screen: List<Signals.ScreenEvent> = emptyList(),
        val apps: List<Signals.AppUse> = emptyList(),
        val collectedAt: Long = System.currentTimeMillis()
    )

    data class Outcome(val ok: Boolean, val kind: String, val message: String, val sent: Int)

    suspend fun collect(context: Context): Snapshot = collectMutex.withLock { collectLocked(context) }

    /** 加锁顺序固定：run.mutex → collectMutex；collect 不取 run.mutex。 */
    private suspend fun collectLocked(context: Context): Snapshot = withContext(Dispatchers.IO) {
        val prefs = Prefs(context)
        val battery = Collector.battery(context)
        val state = Collector.state(context)
        val usageBundle = Collector.collectUsageBundle(context)
        val health = HealthRead.read(context)
        val sleep = health?.sleep
        val steps = health?.steps ?: Signals.todaySteps(context, prefs)
        Snapshot(
            battery = battery?.optInt("level")?.takeIf { battery.has("level") },
            charging = if (battery?.has("charging") == true) battery.optBoolean("charging") else null,
            screenOn = if (state?.has("screenOn") == true) state.optBoolean("screenOn") else null,
            batterySaver = if (state?.has("batterySaver") == true) state.optBoolean("batterySaver") else null,
            dnd = if (state?.has("dnd") == true) state.optBoolean("dnd") else null,
            network = state?.optString("network")?.takeIf { it.isNotEmpty() },
            screenMinutes = usageBundle?.screenMinutes,
            unlocks = usageBundle?.unlocks,
            steps = steps,
            sleepMinutes = sleep?.optLong("minutes")?.takeIf { sleep.has("minutes") },
            sleepStart = sleep?.optString("start")?.takeIf { it.isNotEmpty() },
            sleepEnd = sleep?.optString("end")?.takeIf { it.isNotEmpty() },
            screen = usageBundle?.screenEvents ?: emptyList(),
            apps = usageBundle?.apps ?: emptyList(),
            collectedAt = System.currentTimeMillis()
        )
    }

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
        snapshot.batterySaver?.let { stateData.put("batterySaver", it) }
        snapshot.network?.let { stateData.put("network", it) }
        if (stateData.length() > 0) {
            events.put(JSONObject().put("kind", "state").put("at", now).put("data", stateData))
        }

        val daily = JSONObject()
        snapshot.steps?.let { daily.put("steps", it) }
        snapshot.screenMinutes?.let { daily.put("screenMinutes", it) }
        snapshot.unlocks?.let { daily.put("unlocks", it) }
        if (daily.length() > 0) {
            val day = LocalDate.now().toString()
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
                    .put("day", LocalDate.now().toString())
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
        Instant.ofEpochMilli(ms)
            .atZone(ZoneId.systemDefault())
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
     * @param budgetMs 大于 0 时受闹钟唤醒窗口预算限制；用完把剩余留队列下次补发。
     * @param preCollected 可选复用 UI 刚采好的快照，避免点“立即同步”重复采集。
     */
    suspend fun run(
        context: Context,
        manual: Boolean = false,
        budgetMs: Long = 0L,
        preCollected: Snapshot? = null
    ): Outcome = mutex.withLock {
        val prefs = Prefs(context)
        val now = System.currentTimeMillis()
        val deadline = if (budgetMs > 0L) now + budgetMs else Long.MAX_VALUE
        if (!prefs.paired) return Outcome(false, "unpaired", "还没有连接服务器", 0)
        if (!manual && prefs.quiet(Collector.nowHour())) return Outcome(true, "quiet", "夜间静默中，跳过上报", 0)

        val snapshot: Snapshot
        if (preCollected != null) {
            snapshot = preCollected
        } else if (budgetMs > 0L) {
            val remaining = deadline - System.currentTimeMillis()
            val collected = if (remaining > 0L) {
                withTimeoutOrNull(remaining) { collectMutex.withLock { collectLocked(context) } }
            } else {
                null
            }
            if (collected == null) {
                val hint = Net.humanHint("deferred")
                prefs.recordFailure(System.currentTimeMillis(), "deferred", hint)
                Alarms.scheduleNext(context)
                return Outcome(false, "deferred", hint, 0)
            }
            snapshot = collected
        } else {
            snapshot = collectMutex.withLock { collectLocked(context) }
        }
        val events = buildEvents(snapshot)
        if (events.length() == 0) return Outcome(false, "empty", "没有可上报的状态数据", 0)

        val latestPayload = payloadOf(snapshot).toString()

        // 离线快失败：直接暂存队列并退避，不唤醒射频浪费电量
        if (!Collector.isOnline(context)) {
            Outbox.add(context, latestPayload)
            val hint = Net.humanHint("offline")
            prefs.recordFailure(System.currentTimeMillis(), "offline", hint)
            Alarms.scheduleNext(context)
            return Outcome(false, "offline", hint, 0)
        }

        val queue = (Outbox.read(context) + latestPayload).distinct().toMutableList()
        var sent = 0
        while (queue.isNotEmpty()) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) {
                Outbox.write(context, queue)
                val hint = Net.humanHint("deferred")
                prefs.recordFailure(System.currentTimeMillis(), "deferred", hint)
                Alarms.scheduleNext(context)
                return Outcome(false, "deferred", hint, sent)
            }
            val payload = queue.first()
            val timeoutMs = remaining.coerceAtMost(Net.DEFAULT_TIMEOUT_MS.toLong()).toInt()
            when (val result = Net.post("${prefs.serverUrl}/phone/v1/ingest", prefs.token, payload, timeoutMs)) {
                is Net.Result.Failure -> {
                    Outbox.write(context, queue)
                    val hint = Net.humanHint(result.kind, result.message)
                    prefs.recordFailure(System.currentTimeMillis(), result.kind, hint)
                    Alarms.scheduleNext(context)
                    return Outcome(false, result.kind, hint, sent)
                }
                is Net.Result.Ok -> {
                    queue.removeAt(0)
                    sent += 1
                    Outbox.write(context, queue)
                }
            }
        }
        prefs.recordSuccess(System.currentTimeMillis())
        Alarms.scheduleNext(context)
        PulseService.publishStatus(context, PulseService.statusText(context))
        return Outcome(true, "ok", "已同步", sent)
    }

    /** 直接校验传入的服务器与令牌，无需先污染本地 Prefs。 */
    suspend fun pingDirect(serverUrl: String, token: String): Outcome {
        val url = Prefs.normalizeUrl(serverUrl)
        val cleanToken = token.trim()
        if (url.isEmpty() || cleanToken.isEmpty()) {
            return Outcome(false, "invalid", "请填写完整的服务器地址和令牌", 0)
        }
        return when (val result = Net.get("$url/phone/v1/ping", cleanToken)) {
            is Net.Result.Ok -> Outcome(true, "ok", "连接成功", 0)
            is Net.Result.Failure -> Outcome(false, result.kind, Net.humanHint(result.kind, result.message), 0)
        }
    }
}
