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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 常驻上报：vivo 等 OEM 会把后台 App 直接冻结（frozen package），WorkManager 的周期
 * 任务因此不跑。前台服务带一条低优先级常驻通知，让进程保持活跃，再按用户配置的节拍
 * 自己驱动 Sync.run；WorkManager 仍保留，负责服务被系统杀掉后的兜底。
 */
class PulseService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForegroundCompat(buildNotification("等待首次上报"))
        scope.launch { loop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Prefs(this).paired) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private suspend fun loop() {
        var lastAttempt = 0L
        while (scope.isActive) {
            val prefs = Prefs(this)
            if (!prefs.paired) {
                stopSelf()
                return
            }
            val intervalMs = prefs.intervalMinutes * 60_000L
            val due = System.currentTimeMillis() - maxOf(prefs.lastReportAt, lastAttempt) >= intervalMs
            if (due) {
                lastAttempt = System.currentTimeMillis()
                val outcome = Sync.run(this, manual = false)
                updateNotification(
                    when {
                        outcome.ok && outcome.kind == "quiet" -> "静默时段"
                        outcome.ok -> "上次上报 刚刚 · 队列 ${Outbox.size(this)}"
                        else -> "上报失败：${outcome.kind}"
                    }
                )
            } else {
                val minutes = ((System.currentTimeMillis() - prefs.lastReportAt) / 60_000).toInt()
                updateNotification("上次上报 ${minutes}m 前 · 队列 ${Outbox.size(this)}")
            }
            delay(60_000L)
        }
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL, "状态上报", NotificationManager.IMPORTANCE_LOW).apply {
            description = "保持 Phone Pulse 定时上报手机状态"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val intent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Phone Pulse")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(intent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        private const val CHANNEL = "phone-pulse-sync"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context) {
            if (!Prefs(context).paired) return
            val intent = Intent(context, PulseService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PulseService::class.java))
        }
    }
}
