package miyakko.phonepulse

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * 开机与升级后的接续：把 WorkManager 节拍排回去、把下一次闹钟排好、再拉起前台服务。
 * Manifest 一直申请着 RECEIVE_BOOT_COMPLETED，但之前没有接收者，所以手机重启或
 * 覆盖安装之后，服务与周期任务都不会自己回来。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        if (!Prefs(app).paired) return
        Scheduler.apply(app)
        Alarms.scheduleNext(app)
        try {
            PulseService.start(app)
        } catch (error: Exception) {
            // Android 12+ 限制后台启动前台服务；BOOT_COMPLETED / MY_PACKAGE_REPLACED 在豁免名单里，
            // 万一被拦下来也不该崩：闹钟与 WorkManager 已经接管上报。
            Log.w(TAG, "cannot start foreground service after $action", error)
        }
    }

    companion object {
        private const val TAG = "PhonePulseBoot"
    }
}
