package miyakko.phonepulse

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.health.connect.client.PermissionController
import kotlinx.coroutines.launch

private val Bg = Color(0xFF121214)
private val SurfaceDark = Color(0xFF1C1C1E)
private val Border = Color(0xFF2C2C2E)
private val Ink = Color(0xFFF2F2F7)
private val Muted = Color(0xFF8E8E93)
private val Accent = Color(0xFF30D158)
private val Warn = Color(0xFFFF9F0A)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { PulseApp() }
    }
}

@Composable
private fun PulseApp() {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            background = Bg,
            surface = SurfaceDark,
            onPrimary = Bg,
            onBackground = Ink,
            onSurface = Ink,
            error = Color(0xFFFF453A)
        )
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = Bg) {
            val context = LocalContext.current
            val prefs = remember { Prefs(context) }
            var paired by remember { mutableStateOf(prefs.paired) }
            var tab by remember { mutableStateOf("home") }
            var snapshot by remember { mutableStateOf<Sync.Snapshot?>(null) }
            var message by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            var preview by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()

            LaunchedEffect(paired) {
                if (paired) Scheduler.syncNow(context)
            }
            LaunchedEffect(paired, tab) {
                if (paired) snapshot = Sync.collect(context)
            }

            if (!paired) {
                SetupScreen(
                    onSaved = { paired = true; Scheduler.apply(context) }
                )
                return@Surface
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
            ) {
                StatusPill(
                    lastReportAt = prefs.lastReportAt,
                    queue = Outbox.size(context),
                    error = message.ifEmpty { prefs.lastError },
                    onClick = { preview = true }
                )
                Spacer(Modifier.height(16.dp))
                if (tab == "home") {
                    Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(12.dp), border = CardDefaults.outlinedCardBorder()) {
                        Column(Modifier.padding(16.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Metric("睡眠", sleepText(snapshot), Modifier.weight(1f))
                                Metric("步数", snapshot?.steps?.toString() ?: "—", Modifier.weight(1f))
                            }
                            Spacer(Modifier.height(16.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Metric("亮屏", snapshot?.screenMinutes?.let { "${it}m" } ?: "—", Modifier.weight(1f))
                                Metric(
                                    "电量",
                                    snapshot?.battery?.let { "$it%${if (snapshot?.charging == true) "⚡" else ""}" } ?: "—",
                                    Modifier.weight(1f)
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            Text(
                                listOfNotNull(
                                    snapshot?.network?.let { "网络 $it" },
                                    snapshot?.dnd?.let { if (it) "勿扰开" else "勿扰关" },
                                    snapshot?.unlocks?.let { "解锁 $it" }
                                ).joinToString(" · ").ifEmpty { "还没有读到设备状态" },
                                fontSize = 12.sp,
                                color = Muted,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            busy = true
                            message = ""
                            scope.launch {
                                val outcome = Sync.run(context, manual = true)
                                message = if (outcome.ok) "已上报 ${outcome.sent} 条" else "${outcome.kind}: ${outcome.message}"
                                snapshot = Sync.collect(context)
                                busy = false
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Bg)
                    ) { Text(if (busy) "上报中…" else "立即上报", fontWeight = FontWeight.SemiBold) }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { snapshot = null; scope.launch { snapshot = Sync.collect(context) } }) {
                            Text("刷新", color = Muted)
                        }
                        TextButton(onClick = { preview = true }) { Text("发送前预览", color = Muted) }
                        TextButton(onClick = { tab = "settings" }) { Text("设置", color = Muted) }
                    }
                } else {
                    SettingsScreen(
                        prefs = prefs,
                        onBack = { tab = "home" },
                        onChanged = { Scheduler.apply(context) },
                        onUnpaired = { paired = false; tab = "home" }
                    )
                }
            }

            if (preview) {
                val payload = snapshot?.let { Sync.payloadOf(it).toString(2) } ?: "{}"
                AlertDialog(
                    onDismissRequest = { preview = false },
                    confirmButton = { TextButton(onClick = { preview = false }) { Text("关闭", color = Accent) } },
                    title = { Text("这条会发出去", color = Ink) },
                    text = {
                        Column(Modifier.height(320.dp).verticalScroll(rememberScrollState())) {
                            Text(payload, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Muted)
                        }
                    },
                    containerColor = SurfaceDark
                )
            }
        }
    }
}

private fun sleepText(snapshot: Sync.Snapshot?): String {
    val minutes = snapshot?.sleepMinutes ?: return "—"
    return "${minutes / 60}h${(minutes % 60).toString().padStart(2, '0')}m"
}

@Composable
private fun StatusPill(lastReportAt: Long, queue: Int, error: String, onClick: () -> Unit) {
    val minutes = if (lastReportAt == 0L) -1 else ((System.currentTimeMillis() - lastReportAt) / 60000).toInt()
    val healthy = error.isEmpty() && minutes in 0..(3 * 60)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SurfaceDark, RoundedCornerShape(999.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(8.dp).background(if (healthy) Accent else Warn, CircleShape))
        Spacer(Modifier.width(10.dp))
        Text(
            when {
                error.isNotEmpty() -> error.take(40)
                minutes < 0 -> "还没有上报过 · 队列 $queue"
                else -> "上次上报 ${minutes}m 前 · 队列 $queue"
            },
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = if (healthy) Ink else Muted,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onClick) { Text("预览", fontSize = 11.sp, color = Accent) }
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, fontSize = 12.sp, color = Muted)
        Spacer(Modifier.height(4.dp))
        Text(value, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, color = Ink)
    }
}

@Composable
private fun SetupScreen(onSaved: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var server by remember { mutableStateOf(prefs.serverUrl) }
    var token by remember { mutableStateOf(prefs.token) }
    var status by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Text("Phone Pulse", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Ink)
        Spacer(Modifier.height(6.dp))
        Text("把手机状态推给家里的 ChatLuna，让早晚安基于真实作息。", fontSize = 13.sp, color = Muted)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = server,
            onValueChange = { server = it },
            label = { Text("服务器地址") },
            placeholder = { Text("https://chatluna.bren9np.local") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("上报令牌") },
            placeholder = { Text("Bearer 后面的那串") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !testing && server.isNotBlank() && token.isNotBlank(),
                onClick = {
                    testing = true
                    status = ""
                    prefs.serverUrl = server
                    prefs.token = token
                    scope.launch {
                        val outcome = Sync.ping(context)
                        status = if (outcome.ok) "连接正常" else "${outcome.kind}: ${outcome.message}"
                        testing = false
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = SurfaceDark, contentColor = Ink)
            ) { Text(if (testing) "测试中…" else "测试连接") }
            Button(
                enabled = server.isNotBlank() && token.isNotBlank(),
                onClick = {
                    prefs.serverUrl = server
                    prefs.token = token
                    onSaved()
                },
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Bg)
            ) { Text("保存并启用") }
        }
        if (status.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text(status, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = if (status == "连接正常") Accent else Color(0xFFFF453A))
        }
        Spacer(Modifier.height(24.dp))
        Text(
            "令牌在服务器的 /root/chatluna/data/phone-status/token（权限 600）。地址用内网 https 或 http 都可以，证书不被信任时这里会明确提示 tls。",
            fontSize = 12.sp,
            color = Muted
        )
    }
}

@Composable
private fun SettingsScreen(prefs: Prefs, onBack: () -> Unit, onChanged: () -> Unit, onUnpaired: () -> Unit) {
    val context = LocalContext.current
    var interval by remember { mutableStateOf(prefs.intervalMinutes) }
    var quietStart by remember { mutableStateOf(prefs.quietStart) }
    var quietEnd by remember { mutableStateOf(prefs.quietEnd) }
    var message by remember { mutableStateOf("") }
    var healthGranted by remember { mutableStateOf<Boolean?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { healthGranted = HealthRead.granted(context) }

    val healthLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { }
    val activityLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ 返回", color = Muted) }
            Text("设置", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Ink)
        }
        Spacer(Modifier.height(8.dp))

        SectionTitle("上报节拍")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 30, 60, 120).forEach { value ->
                FilterChip(
                    selected = interval == value,
                    onClick = { interval = value; prefs.intervalMinutes = value; onChanged() },
                    label = { Text("${value}m") }
                )
            }
        }

        SectionTitle("静默时段")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            HourStepper("开始", quietStart) { quietStart = it; prefs.quietStart = it }
            HourStepper("结束", quietEnd) { quietEnd = it; prefs.quietEnd = it }
        }
        Text("静默时段内定时上报跳过；手动「立即上报」不受影响。", fontSize = 12.sp, color = Muted)

        SectionTitle("权限")
        PermissionRow(
            "Health Connect（睡眠、步数）",
            when {
                !HealthRead.available(context) -> "未安装"
                healthGranted == null -> "检查中…"
                healthGranted == true -> "已授权"
                else -> "未授权"
            }
        ) {
            if (HealthRead.available(context)) {
                val contract = PermissionController.createRequestPermissionResultContract()
                healthLauncher.launch(contract.createIntent(context, HealthRead.permissions))
            } else {
                context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=com.google.android.apps.healthdata")))
            }
        }
        PermissionRow(
            "身体活动（手动计步）",
            if (androidx.core.content.ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.ACTIVITY_RECOGNITION
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            ) "已授权" else "未授权"
        ) {
            activityLauncher.launch(android.Manifest.permission.ACTIVITY_RECOGNITION)
        }
        PermissionRow("使用情况访问（屏幕时间、解锁）", if (Collector.hasUsageAccess(context)) "已授权" else "未授权") {
            context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        val dndGranted = (context.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
            .isNotificationPolicyAccessGranted
        PermissionRow("勿扰状态", if (dndGranted) "已授权" else "未授权") {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }

        SectionTitle("数据")
        val queue = Outbox.size(context)
        Text("离线队列：$queue 条", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = Muted)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { Outbox.clear(context); message = "队列已清空" },
                colors = ButtonDefaults.buttonColors(containerColor = SurfaceDark, contentColor = Ink)
            ) { Text("清空队列") }
            Button(
                onClick = {
                    scope.launch {
                        val outcome = Sync.run(context, manual = true)
                        message = if (outcome.ok) "已补发 ${outcome.sent} 条" else "${outcome.kind}: ${outcome.message}"
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = SurfaceDark, contentColor = Ink)
            ) { Text("补发") }
        }
        if (message.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(message, fontSize = 12.sp, color = Muted)
        }
        if (prefs.lastError.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("最近错误：${prefs.lastError}", fontSize = 12.sp, color = Color(0xFFFF453A))
        }

        HorizontalDivider(Modifier.padding(vertical = 20.dp), color = Border)
        Text(
            "只会发送：电量/充电、亮屏/勿扰/网络、今日步数与屏幕分钟数、亮/熄屏时间点、每个应用的前台时长与应用名、昨夜睡眠区间。不发送通知内容、聊天内容、位置。",
            fontSize = 12.sp,
            color = Muted
        )
        Spacer(Modifier.height(16.dp))
        TextButton(onClick = {
            prefs.serverUrl = ""
            prefs.token = ""
            Outbox.clear(context)
            Scheduler.cancel(context)
            onUnpaired()
        }) { Text("解除配对", color = Color(0xFFFF453A)) }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Spacer(Modifier.height(20.dp))
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun HourStepper(label: String, hour: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, color = Muted)
        TextButton(onClick = { onChange((hour + 23) % 24) }) { Text("−", color = Ink) }
        Text("${hour.toString().padStart(2, '0')}:00", fontFamily = FontFamily.Monospace, color = Ink)
        TextButton(onClick = { onChange((hour + 1) % 24) }) { Text("+", color = Ink) }
    }
}

@Composable
private fun PermissionRow(title: String, state: String, onOpen: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, color = Ink)
            Text(state, fontSize = 11.sp, color = Muted)
        }
        TextButton(onClick = onOpen) { Text("打开", color = Accent, fontSize = 12.sp) }
    }
}
