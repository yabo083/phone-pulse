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

/**
 * 常驻上报：vivo 等 OEM 会把后台 App 直接冻结（frozen package），WorkManager 的周期
 * 任务因此不跑。前台服务带一条低优先级常驻通知让进程保持活跃；真正决定「什么时候
 * 上报」的是 [Alarms] 的一次性唤醒，服务自己不复轮询。WorkManager 仍保留为兜底。
 *
 * 类型用 specialUse（Android 14+）：dataSync 在 Android 15 上每 24 小时只允许 6 小时，
 * 会被系统直接掐掉，而这里上报的是用户自选的手机状态，不是同步任务。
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
        if (!Prefs(this).paired) {
            Alarms.cancel(this)
            stopSelf()
            return START_NOT_STICKY
        }
        // 服务被系统拉起（START_STICKY）或设置变更后重进：按最新配置重排节拍。
        Alarms.scheduleNext(this)
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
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

        /** 最近一次写进通知栏的文案；内容没变就不重复 notify。 */
        @Volatile
        private var lastText: String? = null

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
            Alarms.cancel(context)
            context.stopService(Intent(context, PulseService::class.java))
        }

        /** 上报结果 → 一行通知文案。 */
        fun outcomeText(context: Context, outcome: Sync.Outcome): String = when {
            !outcome.ok && outcome.kind == "deferred" -> "本轮超时，${Outbox.size(context)} 条排队"
            !outcome.ok -> "上报失败：${outcome.kind}"
            outcome.kind == "quiet" -> "静默时段"
            else -> statusText(context)
        }

        fun statusText(context: Context): String {
            val prefs = Prefs(context)
            val queue = Outbox.size(context)
            if (prefs.lastError.isNotEmpty()) return "上报失败：${prefs.lastError.take(48)}"
            if (prefs.lastReportAt <= 0L) return "等待首次上报 · 队列 $queue"
            val minutes = ((System.currentTimeMillis() - prefs.lastReportAt) / 60_000L).coerceAtLeast(0)
            return "上次上报 ${minutes}m 前 · 队列 $queue"
        }

        /**
         * 只在文案变化且服务仍在运行时刷新通知：闹钟每轮都来，通知不必每次重写。
         * 服务已经不在了就什么都不做——不能让一条没有服务的「常驻」通知留在通知栏。
         */
        fun publishStatus(context: Context, text: String) {
            if (!running || text == lastText) return
            lastText = text
            ensureChannel(context)
            context.getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(context, text))
        }

        private fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "状态上报", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "保持 Phone Pulse 定时上报手机状态"
                    setShowBadge(false)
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
