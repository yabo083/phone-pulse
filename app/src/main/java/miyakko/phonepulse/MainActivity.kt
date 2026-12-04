package miyakko.phonepulse

import android.Manifest
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.ContextThemeWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.health.connect.client.PermissionController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

// 现代深色：三阶明度差分层，鼠尾草绿→薄荷的主渐变，圆角大、无描边卡片。
private val BgTop = Color(0xFF0E1110)
private val BgBottom = Color(0xFF0A0C0B)
private val SurfaceC = Color(0xFF171C1A)
private val SurfaceHigh = Color(0xFF212825)
private val Hairline = Color(0xFF2E3733)
private val Ink = Color(0xFFEEF3F0)
private val Muted = Color(0xFF9AA8A1)
private val Accent = Color(0xFF6CE5B1)
private val Accent2 = Color(0xFF3BA882)
private val Amber = Color(0xFFF5B971)
private val ErrorC = Color(0xFFFF7B72)

private val DisplayNum = TextStyle(
    fontSize = 44.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = (-1.2).sp,
    color = Ink
)

private val SmallNum = TextStyle(
    fontSize = 24.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = (-0.6).sp,
    color = Ink
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent,
                    background = BgTop,
                    surface = SurfaceC,
                    onPrimary = Color(0xFF06120D),
                    onBackground = Ink,
                    onSurface = Ink,
                    error = ErrorC
                )
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Brush.verticalGradient(listOf(BgTop, BgBottom)))
                ) { PulseApp() }
            }
        }
    }
}

@Composable
private fun PulseApp() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var paired by remember { mutableStateOf(prefs.paired) }
    var tab by remember { mutableStateOf("today") }
    var snapshot by remember { mutableStateOf<Sync.Snapshot?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // Android 13+ 不给通知权限时，前台服务的常驻通知会被系统静默丢弃。
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(paired) {
        if (paired) {
            PulseService.start(context)
            Alarms.scheduleNext(context)
            Scheduler.syncNow(context)
        }
    }
    LaunchedEffect(paired, tab) {
        if (paired) snapshot = Sync.collect(context)
    }

    if (!paired) {
        PairScreen(onSaved = {
            paired = true
            PulseService.start(context)
            Scheduler.apply(context)
            Alarms.scheduleNext(context)
        })
        return
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Box(Modifier.weight(1f)) {
            when (tab) {
                "settings" -> SettingsScreen(
                    prefs = prefs,
                    onBack = { tab = "today" },
                    onChanged = {
                        Scheduler.apply(context)
                        // 节拍或静默时段改了，下一次唤醒要按新配置重排。
                        Alarms.scheduleNext(context)
                    },
                    onUnpaired = {
                        PulseService.stop(context)
                        Alarms.cancel(context)
                        Scheduler.cancel(context)
                        paired = false
                        tab = "today"
                    }
                )
                else -> TodayScreen(
                    snapshot = snapshot,
                    prefs = prefs,
                    message = message,
                    onRefresh = { scope.launch { snapshot = Sync.collect(context) } }
                )
            }
        }
        Dock(
            prefs = prefs,
            queue = Outbox.size(context),
            busy = busy,
            settingsOpen = tab == "settings",
            onSync = {
                busy = true
                message = ""
                scope.launch {
                    val outcome = Sync.run(context, manual = true)
                    // 手动上报也算一轮节拍：下次唤醒从这次起算。
                    Alarms.scheduleNext(context)
                    message = if (outcome.ok) "已推送给机器人" else "${outcome.kind}: ${outcome.message}"
                    snapshot = Sync.collect(context)
                    busy = false
                }
            },
            onPreview = { preview = true },
            onSettings = { tab = if (tab == "settings") "today" else "settings" }
        )
    }

    if (preview) {
        val payload = snapshot?.let { Sync.payloadOf(it).toString(2) } ?: "{}"
        AlertDialog(
            onDismissRequest = { preview = false },
            confirmButton = { TextButton(onClick = { preview = false }) { Text("关闭", color = Accent) } },
            title = { Text("这条会发出去", color = Ink, fontSize = 15.sp) },
            text = {
                Column(Modifier.height(320.dp).verticalScroll(rememberScrollState())) {
                    Text(payload, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Muted)
                }
            },
            containerColor = SurfaceC
        )
    }
}

// ---------- 今日 ----------

@Composable
private fun TodayScreen(snapshot: Sync.Snapshot?, prefs: Prefs, message: String, onRefresh: () -> Unit) {
    val events = snapshot?.screen ?: emptyList()
    val gap = remember(events) { Signals.sleepGap(events, System.currentTimeMillis()) }
    val measured = snapshot?.sleepMinutes
    val estimated = gap?.let { (it.second - it.first) / 60_000L }
    val sleepMinutes = measured ?: estimated

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text("今天", fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, color = Ink)
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .clip(RoundedCornerShape(100.dp))
                    .background(SurfaceHigh)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    LocalDate.now().toString().substring(5),
                    fontSize = 12.sp,
                    color = Muted,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        LastReportRow(prefs)
        Spacer(Modifier.height(14.dp))

        // 睡眠：大数字 + 目标条 + 24 格夜间亮屏
        Panel(gradient = true) {
            Text("昨夜睡眠", fontSize = 12.sp, color = Muted, letterSpacing = 0.6.sp)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                if (sleepMinutes == null) {
                    Text("无数据", fontSize = 24.sp, fontWeight = FontWeight.Medium, color = Muted)
                } else {
                    Text(formatMinutes(sleepMinutes), style = DisplayNum)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    when {
                        measured != null -> listOfNotNull(snapshot?.sleepStart, snapshot?.sleepEnd).joinToString(" — ")
                        gap != null -> "按熄屏估算 · ${clockOf(gap.first)} — ${clockOf(gap.second)}"
                        else -> "HC 与熄屏都没有足够数据"
                    },
                    fontSize = 12.sp,
                    color = Muted,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
            Spacer(Modifier.height(12.dp))
            GoalBar(sleepMinutes)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("夜间亮屏", fontSize = 11.sp, color = Muted)
                Spacer(Modifier.weight(1f))
                Text("22:00 — 10:00", fontSize = 10.sp, color = Muted)
            }
            Spacer(Modifier.height(8.dp))
            NightBars(events)
        }

        Spacer(Modifier.height(10.dp))
        Panel {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Metric("步数", snapshot?.steps?.toString() ?: "—", Modifier.weight(1f))
                Metric("亮屏", snapshot?.screenMinutes?.let { "${it}m" } ?: "—", Modifier.weight(1f))
                Metric(
                    "电量",
                    snapshot?.battery?.let { "$it%" } ?: "—",
                    Modifier.weight(1f),
                    tint = if (snapshot?.charging == true) Amber else Ink
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                listOfNotNull(
                    snapshot?.network?.let { "网络 $it" },
                    snapshot?.dnd?.let { if (it) "勿扰开" else "勿扰关" },
                    snapshot?.unlocks?.let { "解锁 $it" },
                    if (snapshot?.charging == true) "充电中" else null
                ).joinToString("   ").ifEmpty { "还没有读到设备状态" },
                fontSize = 11.sp,
                color = Muted,
            )
        }

        Spacer(Modifier.height(10.dp))
        Panel(high = true) {
            Row(Modifier.fillMaxWidth()) {
                Text("今日应用", fontSize = 12.sp, color = Muted, letterSpacing = 0.6.sp)
                Spacer(Modifier.weight(1f))
                Text(
                    snapshot?.apps?.sumOf { it.minutes }?.let { "${it}m" } ?: "",
                    fontSize = 11.sp,
                    color = Muted,
                )
            }
            Spacer(Modifier.height(12.dp))
            val apps = snapshot?.apps?.take(3) ?: emptyList()
            if (apps.isEmpty()) {
                Text("需要「使用情况访问」权限", fontSize = 12.sp, color = Muted)
            } else {
                val maxMinutes = apps.maxOfOrNull { it.minutes }?.coerceAtLeast(1) ?: 1
                apps.forEachIndexed { index, app ->
                    if (index > 0) Spacer(Modifier.height(12.dp))
                    val alpha = when (index) {
                        0 -> 1f
                        1 -> 0.7f
                        else -> 0.45f
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(SurfaceC)
                        ) {
                            Text(
                                app.name.take(1),
                                fontSize = 13.sp,
                                color = Accent,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(app.name, fontSize = 15.sp, color = Ink, modifier = Modifier.weight(1f))
                        Text(
                            "${app.minutes}m",
                            fontSize = 12.sp,
                            color = Muted,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Hairline)) {
                        Box(
                            Modifier
                                .fillMaxWidth(app.minutes.toFloat() / maxMinutes)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(3.dp))
                                .background(Brush.horizontalGradient(listOf(Accent, Accent2)).let {
                                    Brush.horizontalGradient(listOf(Accent.copy(alpha = alpha), Accent2.copy(alpha = alpha)))
                                })
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    message.isNotEmpty() -> message
                    prefs.lastError.isNotEmpty() -> prefs.lastError
                    snapshot == null -> "读取中…"
                    else -> "数据来自手机上报"
                },
                fontSize = 11.sp,
                color = if (message.isNotEmpty() || prefs.lastError.isNotEmpty()) Amber else Muted,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onRefresh) { Text("刷新", color = Accent, fontSize = 12.sp) }
        }
        Spacer(Modifier.height(80.dp))
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier, tint: Color = Ink) {
    Column(modifier) {
        Text(label, fontSize = 11.sp, color = Muted, letterSpacing = 0.4.sp)
        Spacer(Modifier.height(4.dp))
        Text(value, style = SmallNum, color = tint)
    }
}

@Composable
private fun GoalBar(minutes: Long?) {
    val fraction = ((minutes ?: 0L).toFloat() / 480f).coerceIn(0f, 1f)
    Box(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(Hairline)) {
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .clip(RoundedCornerShape(5.dp))
                .background(Brush.horizontalGradient(listOf(Accent, Accent2)))
        )
    }
    Spacer(Modifier.height(6.dp))
    Text(
        if (minutes == null) "目标 8h" else "目标 8h · 完成 ${(fraction * 100).toInt()}%",
        fontSize = 10.sp,
        color = Muted,
    )
}

/** 22:00 — 10:00，每 30 分钟一根微柱；亮屏占比映射高度与透明度。 */
@Composable
private fun NightBars(events: List<Signals.ScreenEvent>) {
    val now = System.currentTimeMillis()
    val zone = ZoneId.systemDefault()
    val today10 = LocalDate.now(zone).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
    val windowEnd = if (now < today10) now else today10
    val windowStart = windowEnd - 12 * 3600_000L
    val segments = remember(events, windowEnd) {
        val out = mutableListOf<Pair<Long, Long>>()
        var lastOn: Long? = null
        for (event in events) {
            if (event.on) lastOn = event.at
            else if (lastOn != null) {
                out.add(lastOn to event.at)
                lastOn = null
            }
        }
        lastOn?.let { out.add(it to minOf(now, windowEnd)) }
        out
    }
    Canvas(Modifier.fillMaxWidth().height(34.dp)) {
        val slots = 24
        val slotWidth = size.width / slots
        val barWidth = slotWidth * 0.55f
        val slotMs = (windowEnd - windowStart) / slots
        for (index in 0 until slots) {
            val from = windowStart + index * slotMs
            val to = from + slotMs
            var covered = 0L
            for (segment in segments) {
                val start = maxOf(segment.first, from)
                val end = minOf(segment.second, to)
                if (end > start) covered += end - start
            }
            val ratio = (covered.toFloat() / slotMs.toFloat()).coerceIn(0f, 1f)
            val height = (4f + ratio * (size.height - 4f))
            val alpha = 0.18f + ratio * 0.82f
            drawRoundRect(
                color = Accent.copy(alpha = alpha),
                topLeft = Offset(index * slotWidth + (slotWidth - barWidth) / 2f, size.height - height),
                size = Size(barWidth, height),
                cornerRadius = CornerRadius(barWidth / 2f)
            )
        }
    }
}

// ---------- 底部悬浮坞 ----------

@Composable
private fun Dock(
    prefs: Prefs,
    queue: Int,
    busy: Boolean,
    settingsOpen: Boolean,
    onSync: () -> Unit,
    onPreview: () -> Unit,
    onSettings: () -> Unit
) {
    val interval = prefs.intervalMinutes * 60_000L
    val elapsed = (System.currentTimeMillis() - prefs.lastReportAt).coerceAtLeast(0L)
    val fraction = if (prefs.lastReportAt == 0L) 0f else (elapsed.toFloat() / interval.toFloat()).coerceIn(0f, 1f)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .navigationBarsPadding()
            .clip(RoundedCornerShape(24.dp))
            .background(SurfaceC)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .weight(1f)
                .height(48.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(SurfaceHigh)
                .clickable(enabled = !busy, onClick = onSync)
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .background(Brush.horizontalGradient(listOf(Accent.copy(alpha = 0.22f), Accent2.copy(alpha = 0.18f))))
            )
            Row(
                Modifier.fillMaxSize().padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    when {
                        busy -> "推送中…"
                        queue > 0 -> "队列 $queue"
                        else -> "推给机器人"
                    },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (busy) Muted else Ink
                )
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (prefs.lastError.isEmpty() && prefs.lastReportAt > 0) Accent else Amber))
            }
        }
        Spacer(Modifier.width(4.dp))
        IconButton(onClick = onPreview) {
            Icon(Icons.Filled.Refresh, contentDescription = "预览", tint = Muted, modifier = Modifier.size(20.dp))
        }
        IconButton(onClick = onSettings) {
            Icon(
                Icons.Filled.Settings,
                contentDescription = if (settingsOpen) "返回" else "设置",
                tint = if (settingsOpen) Accent else Muted,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

// ---------- 设置 ----------

@Composable
private fun SettingsScreen(prefs: Prefs, onBack: () -> Unit, onChanged: () -> Unit, onUnpaired: () -> Unit) {
    val context = LocalContext.current
    var interval by remember { mutableStateOf(prefs.intervalMinutes) }
    var quietStart by remember { mutableStateOf(prefs.quietStart) }
    var quietEnd by remember { mutableStateOf(prefs.quietEnd) }
    var healthGranted by remember { mutableStateOf<Boolean?>(null) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { healthGranted = HealthRead.granted(context) }

    val healthLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    val activityLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val exempt = power.isIgnoringBatteryOptimizations(context.packageName)
    val dndGranted = (context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
        .isNotificationPolicyAccessGranted

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("设置", fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, color = Ink)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onBack) { Text("完成", color = Accent, fontSize = 13.sp) }
        }
        Spacer(Modifier.height(18.dp))

        Panel {
            Text("上报节拍", fontSize = 12.sp, color = Muted, letterSpacing = 0.6.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15, 30, 60, 120).forEach { value ->
                    Pill("${value}m", interval == value) {
                        interval = value
                        prefs.intervalMinutes = value
                        onChanged()
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Text("静默时段（定时跳过，手动不受限）", fontSize = 12.sp, color = Muted, letterSpacing = 0.6.sp)
            Spacer(Modifier.height(10.dp))
            QuietBar(quietStart, quietEnd)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TimeChip("从", quietStart) { quietStart = it; prefs.quietStart = it; onChanged() }
                TimeChip("到", quietEnd) { quietEnd = it; prefs.quietEnd = it; onChanged() }
            }
        }

        Spacer(Modifier.height(10.dp))
        Panel {
            Text("权限", fontSize = 12.sp, color = Muted, letterSpacing = 0.6.sp)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PermissionTile(
                    "Health",
                    when {
                        !HealthRead.available(context) -> "未安装"
                        healthGranted == null -> "检查中"
                        healthGranted == true -> "已授权"
                        else -> "未授权"
                    },
                    healthGranted == true,
                    Modifier.weight(1f)
                ) {
                    if (HealthRead.available(context)) {
                        val contract = PermissionController.createRequestPermissionResultContract()
                        healthLauncher.launch(contract.createIntent(context, HealthRead.permissions))
                    } else {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata"))
                        )
                    }
                }
                PermissionTile(
                    "使用情况",
                    if (Collector.hasUsageAccess(context)) "已授权" else "未授权",
                    Collector.hasUsageAccess(context),
                    Modifier.weight(1f)
                ) { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PermissionTile(
                    "身体活动",
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
                        PackageManager.PERMISSION_GRANTED
                    ) "已授权" else "未授权",
                    ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
                        PackageManager.PERMISSION_GRANTED,
                    Modifier.weight(1f)
                ) { activityLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION) }
                PermissionTile(
                    "勿扰",
                    if (dndGranted) "已授权" else "未授权",
                    dndGranted,
                    Modifier.weight(1f)
                ) { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
            }
            Spacer(Modifier.height(10.dp))
            PermissionTile(
                "后台保活",
                if (exempt) "已豁免电池优化" else "未豁免（会被系统冻结）",
                exempt,
                Modifier.fillMaxWidth()
            ) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Panel {
            Text("数据", fontSize = 12.sp, color = Muted, letterSpacing = 0.6.sp)
            Spacer(Modifier.height(10.dp))
            Text(
                "离线队列 ${Outbox.size(context)} 条" +
                    if (prefs.lastError.isEmpty()) "" else " · 最近错误：${prefs.lastError.take(40)}",
                fontSize = 12.sp,
                color = if (prefs.lastError.isEmpty()) Muted else Amber
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("补发队列", false) {
                    scope.launch {
                        val outcome = Sync.run(context, manual = true)
                        Alarms.scheduleNext(context)
                        message = if (outcome.ok) "已补发 ${outcome.sent} 条" else "${outcome.kind}: ${outcome.message}"
                    }
                }
                Pill("清空队列", false) { Outbox.clear(context); message = "队列已清空" }
            }
            if (message.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(message, fontSize = 11.sp, color = Muted)
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            "发送内容：电量/充电、亮屏/勿扰/网络、今日步数与屏幕分钟数、亮/熄屏时间点、每应用前台时长、昨夜睡眠。不发通知内容、聊天内容、位置。",
            fontSize = 11.sp,
            color = Muted
        )
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = {
            prefs.serverUrl = ""
            prefs.token = ""
            Outbox.clear(context)
            Alarms.cancel(context)
            Scheduler.cancel(context)
            PulseService.stop(context)
            onUnpaired()
        }) { Text("解除配对", color = ErrorC, fontSize = 13.sp) }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun PermissionTile(
    title: String,
    state: String,
    ok: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(SurfaceHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(if (ok) Accent else Amber))
            Spacer(Modifier.width(7.dp))
            Text(title, fontSize = 14.sp, color = Ink)
        }
        Spacer(Modifier.height(4.dp))
        Text(state, fontSize = 11.sp, color = Muted)
    }
}

@Composable
private fun TimeChip(label: String, hour: Int, onChange: (Int) -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(SurfaceHigh)
            .clickable {
                // DeviceDefault 对话框主题：让 vivo/iQOO 用自己的时钟样式，而不是 App 内 Material 皮肤。
                val themed = ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                TimePickerDialog(themed, { _, pickedHour, _ -> onChange(pickedHour) }, hour, 0, true).show()
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 11.sp, color = Muted)
        Spacer(Modifier.width(8.dp))
        Text(
            "${hour.toString().padStart(2, '0')}:00",
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            color = Ink,
        )
    }
}

@Composable
private fun QuietBar(startHour: Int, endHour: Int) {
    Canvas(Modifier.fillMaxWidth().height(20.dp)) {
        val baseline = size.height / 2
        drawLine(Hairline, Offset(0f, baseline), Offset(size.width, baseline), 8.dp.toPx())
        if (startHour == endHour) return@Canvas
        val startX = size.width * startHour / 24f
        val endX = size.width * endHour / 24f
        if (startHour < endHour) {
            drawLine(Accent.copy(alpha = 0.85f), Offset(startX, baseline), Offset(endX, baseline), 8.dp.toPx())
        } else {
            drawLine(Accent.copy(alpha = 0.85f), Offset(startX, baseline), Offset(size.width, baseline), 8.dp.toPx())
            drawLine(Accent.copy(alpha = 0.85f), Offset(0f, baseline), Offset(endX, baseline), 8.dp.toPx())
        }
        drawCircle(Accent, 4.dp.toPx(), Offset(startX, baseline))
        drawCircle(Accent, 4.dp.toPx(), Offset(endX, baseline))
    }
}

@Composable
private fun Pill(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(100.dp))
            .background(if (selected) Accent.copy(alpha = 0.18f) else SurfaceHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp)
    ) {
        Text(text, fontSize = 12.sp, color = if (selected) Accent else Muted)
    }
}

// ---------- 配对 ----------

@Composable
private fun PairScreen(onSaved: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var server by remember { mutableStateOf(prefs.serverUrl) }
    var token by remember { mutableStateOf(prefs.token) }
    var status by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().statusBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)
    ) {
        Spacer(Modifier.height(56.dp))
        Text("Phone Pulse", fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp, color = Ink)
        Spacer(Modifier.height(8.dp))
        Text("把手机状态交给家里的 ChatLuna，让早晚安引用真实作息。", fontSize = 13.sp, color = Muted)
        Spacer(Modifier.height(26.dp))
        Panel {
            OutlinedTextField(
                value = server,
                onValueChange = { server = it },
                label = { Text("服务器地址", fontSize = 12.sp) },
                placeholder = { Text("http://192.168.0.107:5028", fontSize = 13.sp, color = Muted) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text("上报令牌", fontSize = 12.sp) },
                placeholder = { Text("服务器上的 token", fontSize = 13.sp, color = Muted) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (status.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    status,
                    fontSize = 11.sp,
                    color = if (status == "连接正常") Accent else ErrorC,
                )
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(if (testing) "测试中…" else "测试连接", false) {
                if (!testing && server.isNotBlank() && token.isNotBlank()) {
                    testing = true
                    status = ""
                    prefs.serverUrl = server
                    prefs.token = token
                    scope.launch {
                        val outcome = Sync.ping(context)
                        status = if (outcome.ok) "连接正常" else "${outcome.kind}: ${outcome.message}"
                        testing = false
                    }
                }
            }
            Pill("保存并启用", true) {
                if (server.isNotBlank() && token.isNotBlank()) {
                    prefs.serverUrl = server
                    prefs.token = token
                    onSaved()
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        Text(
            "令牌在服务器的 /root/chatluna/data/phone-status/token（0600）。失败原因会区分 tls / timeout / auth。",
            fontSize = 11.sp,
            color = Muted
        )
        Spacer(Modifier.height(32.dp))
    }
}

// ---------- 通用 ----------

@Composable
private fun Panel(modifier: Modifier = Modifier, gradient: Boolean = false, high: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val brush = when {
        gradient -> Brush.verticalGradient(listOf(Color(0xFF1F342C), SurfaceC))
        high -> Brush.verticalGradient(listOf(SurfaceHigh, SurfaceC))
        else -> Brush.verticalGradient(listOf(SurfaceC, SurfaceC))
    }
    Column(
        modifier
            .fillMaxWidth()
            .background(brush, RoundedCornerShape(28.dp))
            .padding(18.dp),
        content = content
    )
}

private fun formatMinutes(minutes: Long): String =
    "${minutes / 60}h${(minutes % 60).toString().padStart(2, '0')}m"

private fun clockOf(at: Long): String {
    val time = java.time.Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalTime()
    return "%02d:%02d".format(time.hour, time.minute)
}
/** 上次上报：日期+时间+相对新鲜度；失败时给一条可读的原因。 */
@Composable
private fun LastReportRow(prefs: Prefs) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = System.currentTimeMillis()
        }
    }
    val at = prefs.lastReportAt
    val failed = prefs.lastError.isNotEmpty()
    val dot = when {
        at == 0L -> Muted
        failed -> ErrorC
        now - at <= 35 * 60_000L -> Accent
        now - at <= 180 * 60_000L -> Amber
        else -> ErrorC
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(8.dp))
            Text(
                if (at == 0L) "尚未上报过数据" else "上次上报 ${stampOf(at)} · ${agoOf(at, now)}",
                fontSize = 12.sp,
                color = Muted
            )
        }
        if (failed) {
            Spacer(Modifier.height(5.dp))
            Text(
                "上次推送失败：${prefs.lastError.take(90)}",
                fontSize = 11.sp,
                color = ErrorC
            )
        }
    }
}

private fun stampOf(at: Long): String =
    java.time.Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"))

private fun agoOf(at: Long, now: Long): String {
    val minutes = ((now - at).coerceAtLeast(0L) / 60_000L)
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "${minutes} 分钟前"
        minutes < 60 * 24 -> "${minutes / 60} 小时前"
        else -> "${minutes / (60 * 24)} 天前"
    }
}
