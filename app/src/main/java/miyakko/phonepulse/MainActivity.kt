package miyakko.phonepulse

import android.Manifest
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val deepLinkCreds = mutableStateOf<PairingParser.Credentials?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        extractPairing(intent)
        setContent {
            PhonePulseTheme {
                val p = LocalPulsePalette.current
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(p.bg)
                ) {
                    PulseRoot(
                        incomingCreds = deepLinkCreds.value,
                        onConsumedCreds = { deepLinkCreds.value = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        extractPairing(intent)
    }

    private fun extractPairing(intent: Intent?) {
        val data = intent?.dataString ?: return
        PairingParser.parse(data)?.let { deepLinkCreds.value = it }
    }
}

private data class PermissionSummary(
    val usage: Boolean,
    val batteryExempt: Boolean,
    val notifications: Boolean,
    val activity: Boolean,
    val dnd: Boolean,
    val healthAvailable: Boolean,
    val healthGranted: Boolean
) {
    /** 日常体验最核心的缺失项（使用情况 + 电池优化 + 通知） */
    val essentialMissingCount: Int
        get() = listOf(usage, batteryExempt, notifications).count { !it }

    val totalMissingCount: Int
        get() = listOf(
            usage,
            batteryExempt,
            notifications,
            activity,
            dnd,
            !healthAvailable || healthGranted
        ).count { !it }
}

private suspend fun inspectPermissions(context: Context): PermissionSummary {
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val notifyOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
    val hcAvailable = HealthRead.available(context)
    val hcGranted = if (hcAvailable) HealthRead.granted(context) else false
    return PermissionSummary(
        usage = Collector.hasUsageAccess(context),
        batteryExempt = power.isIgnoringBatteryOptimizations(context.packageName),
        notifications = notifyOk,
        activity = Signals.hasActivityPermission(context),
        dnd = nm.isNotificationPolicyAccessGranted,
        healthAvailable = hcAvailable,
        healthGranted = hcGranted
    )
}

@Composable
private fun PulseRoot(
    incomingCreds: PairingParser.Credentials?,
    onConsumedCreds: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var paired by remember { mutableStateOf(prefs.paired) }
    var screen by remember { mutableStateOf("home") }
    var snapshot by remember { mutableStateOf<Sync.Snapshot?>(null) }
    var perms by remember { mutableStateOf<PermissionSummary?>(null) }
    var syncing by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf("") }
    var resumeTick by remember { mutableIntStateOf(0) }
    var clockTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var availableUpdate by remember { mutableStateOf<Updater.ReleaseInfo?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var settingsUpdateHint by remember { mutableStateOf("") }

    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        resumeTick += 1
    }

    // 每次回到前台自动刷新权限状态与时间，授权完返回立刻变绿
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick += 1
                clockTick = System.currentTimeMillis()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 仅在前台 STARTED 状态时每分钟刷新相对时间显示，退后台自动挂起零耗电
    LaunchedEffect(paired, lifecycleOwner) {
        if (!paired) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(60_000L)
                clockTick = System.currentTimeMillis()
            }
        }
    }

    // 收到深链配对信息自动切到配对页或更新凭证
    LaunchedEffect(incomingCreds) {
        if (incomingCreds != null && !paired) {
            screen = "home"
        }
    }

    // 首次配对后启动调度（不在每次切页重复触发网络同步）
    LaunchedEffect(paired) {
        if (paired) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            PulseService.syncRunningState(context)
            Scheduler.apply(context)
            Alarms.scheduleNext(context)
        }
    }

    // 权限检查与首页数据采集（缓存 15 秒内不重复采集，切页丝滑无卡顿）
    LaunchedEffect(paired, resumeTick) {
        if (!paired) return@LaunchedEffect
        perms = inspectPermissions(context)
        val current = snapshot
        if (current == null || System.currentTimeMillis() - current.collectedAt > 15_000L) {
            snapshot = Sync.collect(context)
        }
        // 仅在前台且联网时最多每 24 小时静默检查一次更新（仅成功结果写入 24h 时间戳）
        val now = System.currentTimeMillis()
        if (availableUpdate == null &&
            Collector.isOnline(context) &&
            now - prefs.lastUpdateCheckAt >= Updater.AUTO_CHECK_INTERVAL_MS
        ) {
            when (val res = Updater.checkLatest()) {
                is Updater.CheckResult.Available -> {
                    prefs.lastUpdateCheckAt = System.currentTimeMillis()
                    availableUpdate = res.release
                }
                is Updater.CheckResult.UpToDate -> {
                    prefs.lastUpdateCheckAt = System.currentTimeMillis()
                }
                is Updater.CheckResult.Error -> Unit
            }
        }
    }

    // Toast 自动消退
    LaunchedEffect(toast) {
        if (toast.isNotEmpty()) {
            delay(3_200L)
            toast = ""
        }
    }

    if (!paired) {
        OnboardingScreen(
            prefs = prefs,
            incomingCreds = incomingCreds,
            onConsumedCreds = onConsumedCreds,
            onConnected = {
                paired = true
                screen = "home"
                PulseService.syncRunningState(context)
                Scheduler.apply(context)
                Alarms.scheduleNext(context)
                syncing = true
                scope.launch {
                    try {
                        val snap = Sync.collect(context)
                        snapshot = snap
                        val outcome = Sync.run(context, manual = true, preCollected = snap)
                        clockTick = System.currentTimeMillis()
                        toast = if (outcome.ok) "已连上并完成首次同步" else outcome.message
                    } finally {
                        syncing = false
                    }
                }
            }
        )
        return
    }

    BackHandler(enabled = screen != "home") { screen = "home" }

    when (screen) {
        "settings" -> SettingsScreen(
            prefs = prefs,
            perms = perms,
            snapshot = snapshot,
            availableUpdate = availableUpdate,
            checkingUpdate = checkingUpdate,
            externalFeedback = settingsUpdateHint,
            onCheckUpdate = {
                if (checkingUpdate) return@SettingsScreen
                checkingUpdate = true
                settingsUpdateHint = ""
                scope.launch {
                    try {
                        when (val res = Updater.checkLatest()) {
                            is Updater.CheckResult.Available -> {
                                prefs.lastUpdateCheckAt = System.currentTimeMillis()
                                availableUpdate = res.release
                                showUpdateDialog = true
                            }
                            is Updater.CheckResult.UpToDate -> {
                                prefs.lastUpdateCheckAt = System.currentTimeMillis()
                                availableUpdate = null
                                settingsUpdateHint = "当前已是最新版本 v${BuildConfig.VERSION_NAME}"
                            }
                            is Updater.CheckResult.Error -> {
                                settingsUpdateHint = res.message
                            }
                        }
                    } finally {
                        checkingUpdate = false
                    }
                }
            },
            onOpenUpdate = { if (availableUpdate != null) showUpdateDialog = true },
            onBack = { settingsUpdateHint = ""; screen = "home" },
            onRefreshPerms = { resumeTick += 1 },
            onScheduleChanged = {
                PulseService.syncRunningState(context)
                Scheduler.apply(context)
                Alarms.scheduleNext(context)
                clockTick = System.currentTimeMillis()
            },
            onToast = { toast = it },
            onUnpaired = {
                PulseService.stop(context)
                Alarms.cancel(context)
                Scheduler.cancel(context)
                Outbox.clear(context)
                prefs.clearPairing()
                snapshot = null
                paired = false
                screen = "home"
            }
        )

        else -> HomeScreen(
            prefs = prefs,
            snapshot = snapshot,
            perms = perms,
            availableUpdate = availableUpdate,
            syncing = syncing,
            toast = toast,
            nowMs = clockTick,
            onOpenUpdate = { if (availableUpdate != null) showUpdateDialog = true },
            onSyncNow = {
                if (syncing) return@HomeScreen
                syncing = true
                scope.launch {
                    try {
                        val snap = Sync.collect(context)
                        snapshot = snap
                        val outcome = Sync.run(context, manual = true, preCollected = snap)
                        clockTick = System.currentTimeMillis()
                        toast = if (outcome.ok) "已同步给机器人" else outcome.message
                    } finally {
                        syncing = false
                    }
                }
            },
            onOpenSettings = { screen = "settings" }
        )
    }

    val pendingRelease = availableUpdate
    if (showUpdateDialog && pendingRelease != null) {
        UpdateDialog(
            release = pendingRelease,
            resumeTick = resumeTick,
            onDismiss = { showUpdateDialog = false }
        )
    }
}

// ============================================================================
// 1. 傻瓜化配对引导页
// ============================================================================

@Composable
private fun OnboardingScreen(
    prefs: Prefs,
    incomingCreds: PairingParser.Credentials?,
    onConsumedCreds: () -> Unit,
    onConnected: () -> Unit
) {
    val context = LocalContext.current
    val p = LocalPulsePalette.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var server by remember { mutableStateOf(prefs.serverUrl) }
    var token by remember { mutableStateOf(prefs.token) }
    var showToken by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf("") }
    var pasteFeedback by remember { mutableStateOf("") }
    var showHelp by remember { mutableStateOf(false) }

    LaunchedEffect(incomingCreds) {
        if (incomingCreds != null) {
            server = incomingCreds.serverUrl
            token = incomingCreds.token
            pasteFeedback = "已自动识别配对链接"
            errorText = ""
            onConsumedCreds()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp)
    ) {
        Spacer(Modifier.height(44.dp))
        BrandMark(54)
        Spacer(Modifier.height(18.dp))
        Text("Phone Pulse", style = PulseType.pageTitle, color = p.ink)
        Spacer(Modifier.height(8.dp))
        Text(
            "后台低功耗同步睡眠、电量与屏幕状态给 ChatLuna，让早晚安问候更懂你的作息。",
            style = PulseType.body,
            color = p.secondary
        )

        Spacer(Modifier.height(24.dp))

        PulseCard {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("连接服务器", style = PulseType.cardTitle, color = p.ink)
                SecondaryPillButton(text = "一键粘贴配对码") {
                    val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val text = clip.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    val parsed = PairingParser.parse(text)
                    if (parsed != null) {
                        server = parsed.serverUrl
                        token = parsed.token
                        pasteFeedback = "已自动填好地址和令牌"
                        errorText = ""
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    } else if (text.isNotBlank()) {
                        errorText = "剪贴板里没识别到「地址 + 令牌」，请确认包含 http:// 与完整令牌"
                    } else {
                        errorText = "剪贴板为空，请先复制配对链接或服务器信息"
                    }
                }
            }

            if (pasteFeedback.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(pasteFeedback, style = PulseType.caption, color = p.accent)
            }

            Spacer(Modifier.height(16.dp))

            val fieldColors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = p.accent,
                unfocusedBorderColor = p.border,
                focusedLabelColor = p.accent,
                unfocusedLabelColor = p.secondary,
                focusedTextColor = p.ink,
                unfocusedTextColor = p.ink,
                cursorColor = p.accent
            )

            OutlinedTextField(
                value = server,
                onValueChange = { server = it; errorText = "" },
                label = { Text("服务器地址") },
                placeholder = { Text("例如 http://192.168.1.100:5028", color = p.tertiary, fontSize = 13.sp) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = token,
                onValueChange = { token = it; errorText = "" },
                label = { Text("上报令牌") },
                placeholder = { Text("粘贴服务器生成的令牌", color = p.tertiary, fontSize = 13.sp) },
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { showToken = !showToken }) {
                        Text(if (showToken) "隐藏" else "显示", fontSize = 12.sp, color = p.secondary)
                    }
                },
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            AnimatedVisibility(visible = errorText.isNotEmpty()) {
                Box(
                    Modifier
                        .padding(top = 14.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.dangerSoft)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(errorText, style = PulseType.caption, color = p.danger)
                }
            }

            Spacer(Modifier.height(18.dp))

            PrimaryButton(
                text = "连接并开始守护",
                loading = connecting,
                enabled = server.isNotBlank() && token.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) {
                connecting = true
                errorText = ""
                scope.launch {
                    val outcome = Sync.pingDirect(server, token)
                    connecting = false
                    if (outcome.ok) {
                        prefs.serverUrl = server
                        prefs.token = token
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onConnected()
                    } else {
                        errorText = outcome.message
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable { showHelp = !showHelp }
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("不知道令牌在哪？", style = PulseType.caption, color = p.secondary)
            Text(if (showHelp) "收起" else "查看说明", style = PulseType.caption, color = p.accent)
        }

        AnimatedVisibility(visible = showHelp) {
            PulseCard(modifier = Modifier.padding(top = 4.dp)) {
                Text(
                    "1. 在 ChatLuna WebUI 的「插件设置 → 手机状态」中查看或复制令牌。\n" +
                        "2. 也可直接复制另一台手机里导出的 phonepulse://pair?... 链接，点击上方「一键粘贴配对码」即可自动填好。\n" +
                        "3. 本应用只发送电量、作息、步数与应用时长汇总，不收集聊天内容或精确位置。",
                    style = PulseType.caption,
                    color = p.secondary
                )
            }
        }

        Spacer(Modifier.height(36.dp))
    }
}

// ============================================================================
// 2. 极简首页（一眼确认守护状态 + 今日核心 2×2 + 夜间作息）
// ============================================================================

@Composable
private fun HomeScreen(
    prefs: Prefs,
    snapshot: Sync.Snapshot?,
    perms: PermissionSummary?,
    availableUpdate: Updater.ReleaseInfo?,
    syncing: Boolean,
    toast: String,
    nowMs: Long,
    onOpenUpdate: () -> Unit,
    onSyncNow: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val p = LocalPulsePalette.current
    val haptics = LocalHapticFeedback.current
    val queue = Outbox.size(LocalContext.current)

    val events = snapshot?.screen ?: emptyList()
    val gap = remember(events) { Signals.sleepGap(events) }
    val measuredSleep = snapshot?.sleepMinutes
    val estimatedSleep = gap?.let { (it.second - it.first) / 60_000L }
    val sleepMinutes = measuredSleep ?: estimatedSleep

    val isQuietNow = prefs.quiet(Collector.nowHour())
    val hasError = prefs.lastError.isNotEmpty()
    val lastAt = prefs.lastReportAt
    val stale = lastAt > 0L && (nowMs - lastAt) > 180 * 60_000L

    val (statusTitle, statusColor, breathing) = when {
        syncing -> Triple("正在同步…", p.accent, true)
        hasError && queue > 0 -> Triple("待补发 $queue 条", p.amber, false)
        hasError -> Triple("连接暂不可用", p.danger, false)
        isQuietNow -> Triple("夜间静默中", p.accent, false)
        lastAt == 0L -> Triple("准备就绪", p.accent, true)
        stale -> Triple("同步偏久", p.amber, false)
        else -> Triple("后台守护中", p.accent, true)
    }

    val nextClock = remember(prefs.intervalMinutes, prefs.lastReportAt, prefs.lastAttemptAt, prefs.consecutiveFailures, prefs.quietStart, prefs.quietEnd, nowMs / 60_000L) {
        Alarms.nextAtClock(prefs, nowMs)
    }

    val statusSubtitle = when {
        toast.isNotEmpty() -> toast
        hasError -> prefs.lastError
        isQuietNow -> "静默期间零唤醒省电 · $nextClock 恢复同步"
        lastAt == 0L -> "点击右侧按钮立即完成首次同步"
        else -> "上次 ${agoText(lastAt, nowMs)} (${clockOf(lastAt)}) · 下次 $nextClock"
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        Spacer(Modifier.height(14.dp))

        // 顶部简洁栏
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Phone Pulse", style = PulseType.pageTitle, color = p.ink)
                Text(
                    LocalDate.now().format(DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA)),
                    style = PulseType.caption,
                    color = p.secondary
                )
            }
            Box(
                Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(p.card)
                    .border(1.dp, p.border, CircleShape)
                    .clickable(onClick = onOpenSettings),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.Settings,
                    contentDescription = "设置",
                    tint = p.ink,
                    modifier = Modifier.size(20.dp)
                )
                if ((perms?.essentialMissingCount ?: 0) > 0) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(p.amber)
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Hero 守护状态卡
        PulseCard(accentBorder = if (hasError) p.danger.copy(alpha = 0.45f) else null) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PulseDot(statusColor, breathing = breathing)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        statusTitle,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = p.ink
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        statusSubtitle,
                        style = PulseType.caption,
                        color = if (hasError) p.danger else p.secondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (syncing) p.cardMuted else p.accentSoft)
                        .clickable(enabled = !syncing) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSyncNow()
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = "立即同步",
                            tint = if (syncing) p.secondary else p.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            if (syncing) "同步中" else "同步",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (syncing) p.secondary else p.accent
                        )
                    }
                }
            }
        }

        // 发现新版本温和提示条
        if (availableUpdate != null) {
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(p.accentSoft)
                    .border(1.dp, p.accent.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                    .clickable(onClick = onOpenUpdate)
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(p.accent))
                Spacer(Modifier.width(10.dp))
                Text(
                    "发现新版本 v${availableUpdate.version}",
                    style = PulseType.caption,
                    fontWeight = FontWeight.Medium,
                    color = p.ink,
                    modifier = Modifier.weight(1f)
                )
                Text("立即升级 ›", style = PulseType.caption, fontWeight = FontWeight.SemiBold, color = p.accent)
            }
        }

        // 傻瓜化权限体检提示横幅（有缺失时才出现，全开后彻底消失）
        val missingEssential = perms?.essentialMissingCount ?: 0
        if (missingEssential > 0) {
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(p.amberSoft)
                    .border(1.dp, p.amber.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                    .clickable(onClick = onOpenSettings)
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(p.amber))
                Spacer(Modifier.width(10.dp))
                Text(
                    "还有 $missingEssential 项核心权限未开启，点此一键补齐",
                    style = PulseType.caption,
                    fontWeight = FontWeight.Medium,
                    color = p.ink,
                    modifier = Modifier.weight(1f)
                )
                Text("去开启 ›", style = PulseType.caption, fontWeight = FontWeight.SemiBold, color = p.amber)
            }
        }

        Spacer(Modifier.height(14.dp))

        // 2×2 核心今日指标卡片
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricTile(
                title = "昨夜睡眠",
                value = sleepMinutes?.let { formatDuration(it) } ?: "—",
                sub = when {
                    measuredSleep != null && snapshot?.sleepStart != null && snapshot.sleepEnd != null ->
                        "${isoClock(snapshot.sleepStart)}–${isoClock(snapshot.sleepEnd)}"
                    gap != null -> "估算 · ${clockOf(gap.first)}–${clockOf(gap.second)}"
                    else -> "暂无睡眠记录"
                },
                modifier = Modifier.weight(1f)
            )
            MetricTile(
                title = "今日步数",
                value = snapshot?.steps?.let { NumberFormat.getIntegerInstance().format(it) } ?: "—",
                sub = if (snapshot?.steps != null) "步" else "暂未测到步数",
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(12.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricTile(
                title = "今日亮屏",
                value = snapshot?.screenMinutes?.let { formatDuration(it.toLong()) } ?: "—",
                sub = snapshot?.unlocks?.let { "解锁 $it 次" } ?: "需开启使用情况权限",
                modifier = Modifier.weight(1f)
            )
            val batteryColor = when {
                snapshot?.charging == true -> p.accent
                (snapshot?.battery ?: 100) <= 20 -> p.danger
                else -> p.ink
            }
            MetricTile(
                title = "当前电量",
                value = snapshot?.battery?.let { "$it%" } ?: "—",
                valueColor = batteryColor,
                sub = listOfNotNull(
                    if (snapshot?.charging == true) "充电中" else null,
                    if (snapshot?.batterySaver == true) "省电模式" else null,
                    networkLabel(snapshot?.network),
                    if (snapshot?.dnd == true) "勿扰开" else null
                ).joinToString(" · ").ifEmpty { "读取中" },
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(14.dp))

        // 夜间作息条
        PulseCard {
            SectionHeader(
                title = "夜间亮屏分布",
                trailing = if (sleepMinutes != null) "目标 8h · ${(sleepMinutes * 100 / 480).coerceAtMost(100)}%" else "22:00 — 10:00"
            )
            Spacer(Modifier.height(14.dp))
            NightActivityBars(events)
        }

        Spacer(Modifier.height(14.dp))

        // 今日常用应用 Top 3
        PulseCard {
            val apps = snapshot?.apps?.take(4) ?: emptyList()
            val totalAppMin = snapshot?.apps?.sumOf { it.minutes }
            SectionHeader(
                title = "今日常用应用",
                trailing = totalAppMin?.let { formatDuration(it.toLong()) }
            )
            Spacer(Modifier.height(12.dp))
            if (apps.isEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.cardMuted)
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        if (perms?.usage == false) "开启「使用情况访问」后可显示常用应用" else "今日暂无使用时长记录",
                        style = PulseType.caption,
                        color = p.secondary
                    )
                    if (perms?.usage == false) {
                        Text("去开启 ›", style = PulseType.caption, color = p.accent, fontWeight = FontWeight.Medium)
                    }
                }
            } else {
                val maxMin = apps.maxOf { it.minutes }.coerceAtLeast(1)
                apps.forEachIndexed { idx, app ->
                    if (idx > 0) Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            app.name,
                            style = PulseType.body,
                            fontWeight = FontWeight.Medium,
                            color = p.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            formatDuration(app.minutes.toLong()),
                            style = PulseType.caption,
                            color = p.secondary
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(p.cardMuted)
                    ) {
                        val alpha = (1f - idx * 0.18f).coerceAtLeast(0.4f)
                        Box(
                            Modifier
                                .fillMaxWidth((app.minutes.toFloat() / maxMin).coerceIn(0.05f, 1f))
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(999.dp))
                                .background(p.accent.copy(alpha = alpha))
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun MetricTile(
    title: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
    valueColor: Color = Color.Unspecified
) {
    val p = LocalPulsePalette.current
    PulseCard(modifier = modifier) {
        Text(title, style = PulseType.caption, color = p.secondary)
        Spacer(Modifier.height(10.dp))
        Text(
            text = value,
            style = PulseType.metricNumber,
            color = if (valueColor == Color.Unspecified) p.ink else valueColor,
            maxLines = 1
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = sub,
            style = PulseType.micro,
            color = p.tertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ============================================================================
// 3. 设置与权限一站式体检页
// ============================================================================

@Composable
private fun SettingsScreen(
    prefs: Prefs,
    perms: PermissionSummary?,
    snapshot: Sync.Snapshot?,
    availableUpdate: Updater.ReleaseInfo?,
    checkingUpdate: Boolean,
    externalFeedback: String,
    onCheckUpdate: () -> Unit,
    onOpenUpdate: () -> Unit,
    onBack: () -> Unit,
    onRefreshPerms: () -> Unit,
    onScheduleChanged: () -> Unit,
    onToast: (String) -> Unit,
    onUnpaired: () -> Unit
) {
    val context = LocalContext.current
    val p = LocalPulsePalette.current
    val scope = rememberCoroutineScope()

    var interval by remember { mutableIntStateOf(prefs.intervalMinutes) }
    var quietStart by remember { mutableIntStateOf(prefs.quietStart) }
    var quietEnd by remember { mutableIntStateOf(prefs.quietEnd) }
    var keepAlive by remember { mutableStateOf(prefs.keepAliveService) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showJsonDialog by remember { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }

    LaunchedEffect(externalFeedback) {
        feedback = externalFeedback
    }

    val healthLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        onRefreshPerms()
    }
    val activityLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onRefreshPerms()
    }
    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onRefreshPerms()
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
    ) {
        Spacer(Modifier.height(10.dp))

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = p.ink)
            }
            Spacer(Modifier.width(4.dp))
            Text("设置与权限", style = PulseType.pageTitle.copy(fontSize = 22.sp), color = p.ink)
        }

        if (feedback.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(p.accentSoft)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(feedback, style = PulseType.caption, color = p.accent)
            }
        }

        Spacer(Modifier.height(12.dp))

        // 1. 节拍与省电静默
        PulseCard {
            SectionHeader("同步频率", "越长越省电")
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(15, 30, 60, 120).forEach { value ->
                    val label = if (value < 60) "${value}分" else "${value / 60}小时"
                    SecondaryPillButton(
                        text = label,
                        selected = interval == value,
                        horizontalPadding = 6.dp,
                        modifier = Modifier.weight(1f)
                    ) {
                        interval = value
                        prefs.intervalMinutes = value
                        onScheduleChanged()
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            HorizontalDivider(color = p.border)
            Spacer(Modifier.height(16.dp))

            SectionHeader("夜间免打扰（零唤醒省电）", "手动同步不受限")
            Spacer(Modifier.height(12.dp))
            QuietScheduleBar(quietStart, quietEnd)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TimePickChip("开始", quietStart, Modifier.weight(1f)) {
                    quietStart = it
                    prefs.quietStart = it
                    onScheduleChanged()
                }
                TimePickChip("结束", quietEnd, Modifier.weight(1f)) {
                    quietEnd = it
                    prefs.quietEnd = it
                    onScheduleChanged()
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = p.border)
            Spacer(Modifier.height(12.dp))

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("防后台冻结守护", style = PulseType.body, fontWeight = FontWeight.Medium, color = p.ink)
                    Text(
                        "vivo/小米/OPPO 等建议保持开启；纯挂轻量状态通知，零轮询不费电",
                        style = PulseType.micro,
                        color = p.secondary
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = keepAlive,
                    onCheckedChange = {
                        keepAlive = it
                        prefs.keepAliveService = it
                        onScheduleChanged()
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = p.onAccent,
                        checkedTrackColor = p.accent
                    )
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // 2. 一站式权限体检
        PulseCard {
            val missing = perms?.totalMissingCount ?: 0
            SectionHeader(
                "权限体检",
                if (missing == 0) "全部就绪" else "可补齐 $missing 项"
            )
            Spacer(Modifier.height(10.dp))

            PermissionRow(
                title = "电池优化白名单",
                desc = "避免锁屏待机时被系统冻结断连",
                granted = perms?.batteryExempt == true
            ) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            }
            HorizontalDivider(color = p.border)

            PermissionRow(
                title = "使用情况访问",
                desc = "统计今日亮屏时长、解锁次数与常用应用",
                granted = perms?.usage == true
            ) {
                context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
            HorizontalDivider(color = p.border)

            PermissionRow(
                title = "健康连接（睡眠与步数）",
                desc = if (perms?.healthAvailable == false) "未安装 Health Connect，点此安装（可选）" else "读取手环/系统记录的昨夜睡眠与步数",
                granted = perms?.healthGranted == true,
                optional = true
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
            HorizontalDivider(color = p.border)

            PermissionRow(
                title = "身体活动（计步器）",
                desc = "无手环时用手机计步传感器记录今日步数",
                granted = perms?.activity == true,
                optional = true
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    activityLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                }
            }
            HorizontalDivider(color = p.border)

            PermissionRow(
                title = "勿扰状态访问",
                desc = "让机器人知道你正开着勿扰专注模式",
                granted = perms?.dnd == true,
                optional = true
            ) {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                HorizontalDivider(color = p.border)
                PermissionRow(
                    title = "通知权限",
                    desc = "显示极简后台守护状态，防止被系统误杀",
                    granted = perms?.notifications == true
                ) {
                    notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // 3. 跨设备一键配对（Android ↔ iOS 互传）
        PulseCard {
            SectionHeader("跨设备快速配对")
            Spacer(Modifier.height(6.dp))
            Text(
                "复制当前配对链接发给 iPhone 或另一台手机，打开 Phone Pulse 点「一键粘贴配对码」即可直连。",
                style = PulseType.caption,
                color = p.secondary
            )
            Spacer(Modifier.height(12.dp))
            SecondaryPillButton(
                text = "复制配对链接（含令牌）",
                selected = true,
                modifier = Modifier.fillMaxWidth()
            ) {
                val link = PairingParser.buildShareLink(prefs.serverUrl, prefs.token)
                val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clip.setPrimaryClip(ClipData.newPlainText("Phone Pulse Pair Link", link))
                feedback = "已复制配对链接，可直接粘贴到另一台设备"
                onToast("已复制配对链接")
            }
        }

        Spacer(Modifier.height(14.dp))

        // 3.5 应用更新（手动一键检查，不打扰后台）
        PulseCard {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("应用版本", style = PulseType.cardTitle, color = p.ink)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        when {
                            availableUpdate != null -> "当前 v${BuildConfig.VERSION_NAME} · 有新版 v${availableUpdate.version}"
                            externalFeedback.isNotEmpty() -> externalFeedback
                            else -> "当前 v${BuildConfig.VERSION_NAME}"
                        },
                        style = PulseType.caption,
                        color = if (availableUpdate != null) p.accent else p.secondary
                    )
                }
                Spacer(Modifier.width(10.dp))
                SecondaryPillButton(
                    text = when {
                        checkingUpdate -> "检查中…"
                        availableUpdate != null -> "升级 v${availableUpdate.version}"
                        else -> "检查更新"
                    },
                    selected = availableUpdate != null,
                    enabled = !checkingUpdate
                ) {
                    if (availableUpdate != null) onOpenUpdate() else onCheckUpdate()
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // 4. 折叠高级诊断区（保持主视图干净）
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable { showAdvanced = !showAdvanced }
                .padding(horizontal = 6.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("高级与诊断", style = PulseType.caption, color = p.secondary)
            Text(if (showAdvanced) "收起" else "展开", style = PulseType.caption, color = p.tertiary)
        }

        AnimatedVisibility(visible = showAdvanced) {
            PulseCard(modifier = Modifier.padding(top = 4.dp)) {
                val queueSize = Outbox.size(context)
                Text("服务器：${prefs.serverUrl}", style = PulseType.caption, color = p.secondary)
                Spacer(Modifier.height(4.dp))
                Text(
                    "离线待发队列：$queueSize 条 · v${BuildConfig.VERSION_NAME}",
                    style = PulseType.caption,
                    color = p.secondary
                )
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryPillButton("查看发送数据", modifier = Modifier.weight(1f)) {
                        showJsonDialog = true
                    }
                    SecondaryPillButton("立即补发", modifier = Modifier.weight(1f)) {
                        scope.launch {
                            val outcome = Sync.run(context, manual = true)
                            feedback = if (outcome.ok) "已补发 ${outcome.sent} 条" else outcome.message
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryPillButton("清空队列", modifier = Modifier.weight(1f)) {
                        Outbox.clear(context)
                        feedback = "离线队列已清空"
                    }
                    SecondaryPillButton("解除配对", danger = true, modifier = Modifier.weight(1f)) {
                        confirmUnpair = true
                    }
                }
            }
        }

        Spacer(Modifier.height(32.dp))
    }

    if (showJsonDialog) {
        val payload = snapshot?.let { Sync.payloadOf(it).toString(2) } ?: "{}"
        AlertDialog(
            onDismissRequest = { showJsonDialog = false },
            confirmButton = {
                TextButton(onClick = { showJsonDialog = false }) { Text("关闭", color = p.accent) }
            },
            title = { Text("上报载荷预览", color = p.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(Modifier.height(320.dp).verticalScroll(rememberScrollState())) {
                    Text(payload, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = p.secondary)
                }
            },
            containerColor = p.card
        )
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            confirmButton = {
                TextButton(onClick = { confirmUnpair = false; onUnpaired() }) {
                    Text("确定解除", color = p.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnpair = false }) { Text("取消", color = p.secondary) }
            },
            title = { Text("解除服务器配对？", color = p.ink) },
            text = { Text("解除后将停止后台同步并清除本地令牌，可随时重新配对。", color = p.secondary, style = PulseType.body) },
            containerColor = p.card
        )
    }
}

@Composable
private fun UpdateDialog(
    release: Updater.ReleaseInfo,
    resumeTick: Int,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val p = LocalPulsePalette.current
    val scope = rememberCoroutineScope()

    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var downloadedFile by remember { mutableStateOf<java.io.File?>(null) }
    var needsInstallPerm by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }

    // 从「允许安装未知应用」系统页返回后，若已授权则刷新状态
    LaunchedEffect(resumeTick) {
        if (needsInstallPerm && Updater.canInstallPackages(context)) {
            needsInstallPerm = false
        }
    }

    val sizeLabel = remember(release.sizeBytes) { Updater.formatBytes(release.sizeBytes) }

    AlertDialog(
        onDismissRequest = { if (!downloading) onDismiss() },
        containerColor = p.card,
        title = {
            Column {
                Text(
                    "发现新版本 v${release.version}",
                    color = p.ink,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (sizeLabel.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text("安装包大小 $sizeLabel", style = PulseType.micro, color = p.secondary)
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.cardMuted)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Text(release.notes, style = PulseType.caption, color = p.secondary)
                }

                if (downloading) {
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)),
                        color = p.accent,
                        trackColor = p.cardMuted
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "正在下载… ${(progress * 100).toInt()}%",
                        style = PulseType.micro,
                        color = p.secondary
                    )
                }

                if (needsInstallPerm) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "首次应用内安装需要开启「允许安装未知应用」，开启后返回点「继续安装」即可。",
                        style = PulseType.caption,
                        color = p.amber
                    )
                }

                if (errorMsg.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(errorMsg, style = PulseType.caption, color = p.danger)
                }
            }
        },
        dismissButton = {
            if (!downloading) {
                TextButton(onClick = onDismiss) { Text("稍后", color = p.secondary) }
            }
        },
        confirmButton = {
            when {
                downloading -> {
                    TextButton(onClick = {}, enabled = false) {
                        Text("下载中…", color = p.secondary)
                    }
                }
                needsInstallPerm -> {
                    TextButton(onClick = { Updater.openInstallPermissionSettings(context) }) {
                        Text("去开启权限", color = p.amber, fontWeight = FontWeight.SemiBold)
                    }
                }
                downloadedFile != null -> {
                    TextButton(onClick = {
                        errorMsg = ""
                        when (val r = Updater.installApk(context, downloadedFile!!)) {
                            Updater.InstallResult.Launched -> onDismiss()
                            Updater.InstallResult.NeedsPermission -> needsInstallPerm = true
                            is Updater.InstallResult.Error -> errorMsg = r.message
                        }
                    }) {
                        Text("继续安装", color = p.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
                release.apkUrl != null -> {
                    TextButton(onClick = {
                        if (downloading) return@TextButton
                        downloading = true
                        progress = 0f
                        errorMsg = ""
                        scope.launch {
                            try {
                                when (val dl = Updater.downloadApk(context, release) { progress = it }) {
                                    is Updater.DownloadResult.Ready -> {
                                        downloadedFile = dl.file
                                        when (val r = Updater.installApk(context, dl.file)) {
                                            Updater.InstallResult.Launched -> onDismiss()
                                            Updater.InstallResult.NeedsPermission -> needsInstallPerm = true
                                            is Updater.InstallResult.Error -> errorMsg = r.message
                                        }
                                    }
                                    is Updater.DownloadResult.Error -> errorMsg = dl.message
                                }
                            } finally {
                                downloading = false
                            }
                        }
                    }) {
                        Text("下载并安装", color = p.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
                else -> {
                    TextButton(onClick = {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl)))
                        onDismiss()
                    }) {
                        Text("前往下载页", color = p.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    )
}

@Composable
private fun PermissionRow(
    title: String,
    desc: String,
    granted: Boolean,
    optional: Boolean = false,
    onClick: () -> Unit
) {
    val p = LocalPulsePalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = PulseType.body, fontWeight = FontWeight.Medium, color = p.ink)
            Spacer(Modifier.height(2.dp))
            Text(desc, style = PulseType.micro, color = p.secondary)
        }
        Spacer(Modifier.width(10.dp))
        if (granted) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(p.accentSoft)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = p.accent, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(4.dp))
                Text("已开启", style = PulseType.micro, color = p.accent, fontWeight = FontWeight.SemiBold)
            }
        } else {
            Box(
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (optional) p.cardMuted else p.amberSoft)
                    .padding(horizontal = 11.dp, vertical = 5.dp)
            ) {
                Text(
                    "去开启",
                    style = PulseType.micro,
                    color = if (optional) p.secondary else p.amber,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun TimePickChip(label: String, hour: Int, modifier: Modifier = Modifier, onChange: (Int) -> Unit) {
    val context = LocalContext.current
    val p = LocalPulsePalette.current
    Row(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(p.cardMuted)
            .clickable {
                val themed = ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                TimePickerDialog(themed, { _, pickedHour, _ -> onChange(pickedHour) }, hour, 0, true).show()
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = PulseType.caption, color = p.secondary)
        Text(
            "${hour.toString().padStart(2, '0')}:00",
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = p.ink,
            style = PulseType.caption
        )
    }
}

// ============================================================================
// 格式化辅助
// ============================================================================

private fun formatDuration(minutes: Long): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h <= 0 -> "${m}分"
        m == 0L -> "${h}小时"
        else -> "${h}h ${m.toString().padStart(2, '0')}m"
    }
}

private fun clockOf(at: Long): String =
    Instant.ofEpochMilli(at)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("HH:mm"))

private fun isoClock(iso: String): String = try {
    Instant.parse(iso).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
} catch (_: Exception) {
    try {
        java.time.OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("HH:mm"))
    } catch (_: Exception) {
        iso.take(5)
    }
}

private fun agoText(at: Long, now: Long): String {
    val min = ((now - at).coerceAtLeast(0L)) / 60_000L
    return when {
        min < 1 -> "刚刚"
        min < 60 -> "${min} 分钟前"
        min < 60 * 24 -> "${min / 60} 小时前"
        else -> "${min / (60 * 24)} 天前"
    }
}

private fun networkLabel(network: String?): String? = when (network) {
    "wifi" -> "Wi-Fi"
    "cell" -> "蜂窝网络"
    "ethernet" -> "有线网络"
    "offline" -> "离线"
    else -> null
}
