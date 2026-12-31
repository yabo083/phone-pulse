package miyakko.phonepulse

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 极轻常驻保活服务（防国产 ROM 冻结后台进程）：
 * - 自身零轮询、零定时器、零 WakeLock，只在状态变化时刷新通知文案。
 * - 用户可在设置中关闭常驻模式（类原生 ROM 下仅靠 Alarm + WorkManager 即可运行）。
 */
class PulseService : Service() {
    override fun onCreate() {
        super.onCreate()
        running = true
        ensureChannel(this)
        val text = statusText(this)
        lastText = text
        startForegroundCompat(buildNotification(this, text))
        Alarms.scheduleNext(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = Prefs(this)
        if (!prefs.paired || !prefs.keepAliveService) {
            if (!prefs.paired) Alarms.cancel(this)
            stopSelf()
            return START_NOT_STICKY
        }
        Alarms.scheduleNext(this)
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        lastText = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat(notification: Notification) {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL = "phone-pulse-sync"
        private const val NOTIFICATION_ID = 1

        @Volatile
        private var running = false

        @Volatile
        private var lastText: String? = null

        fun syncRunningState(context: Context) {
            val prefs = Prefs(context)
            if (prefs.paired && prefs.keepAliveService) {
                start(context)
            } else {
                stopServiceOnly(context)
            }
        }

        fun start(context: Context) {
            val prefs = Prefs(context)
            if (!prefs.paired || !prefs.keepAliveService) return
            val intent = Intent(context, PulseService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopServiceOnly(context: Context) {
            context.stopService(Intent(context, PulseService::class.java))
        }

        fun stop(context: Context) {
            Alarms.cancel(context)
            context.stopService(Intent(context, PulseService::class.java))
        }

        fun outcomeText(context: Context, outcome: Sync.Outcome): String {
            val queue = Outbox.size(context)
            return when {
                outcome.kind == "quiet" -> "夜间静默中 · ${Prefs(context).quietEnd.toString().padStart(2, '0')}:00 恢复"
                !outcome.ok && queue > 0 -> "等待网络恢复 · 待补发 $queue 条"
                !outcome.ok -> "连接暂不可用 · 稍后自动重试"
                else -> statusText(context)
            }
        }

        fun statusText(context: Context): String {
            val prefs = Prefs(context)
            val queue = Outbox.size(context)
            if (prefs.lastError.isNotEmpty() && queue > 0) return "待补发 $queue 条 · 稍后自动重试"
            if (prefs.lastReportAt <= 0L) return "守护中 · 等待首次同步"
            val clock = Instant.ofEpochMilli(prefs.lastReportAt)
                .atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("HH:mm"))
            val next = Alarms.nextAtClock(prefs)
            return "守护中 · 上次 $clock · 下次 $next"
        }

        fun publishStatus(context: Context, text: String) {
            if (!running || text == lastText) return
            lastText = text
            ensureChannel(context)
            context.getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(context, text))
        }

        private fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL) != null) return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "后台守护状态", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "保持 Phone Pulse 在后台低功耗定时同步"
                    setShowBadge(false)
                    enableLights(false)
                    enableVibration(false)
                }
            )
        }

        private fun buildNotification(context: Context, text: String): Notification {
            val intent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            return Notification.Builder(context, CHANNEL)
                .setContentTitle("Phone Pulse")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentIntent(intent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
        }
    }
}
