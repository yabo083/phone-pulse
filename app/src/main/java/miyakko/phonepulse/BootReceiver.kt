package miyakko.phonepulse

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** 开机与覆盖安装后自动恢复守护调度。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        val prefs = Prefs(app)
        if (!prefs.paired) return
        Scheduler.apply(app)
        Alarms.scheduleNext(app)
        if (prefs.keepAliveService) {
            try {
                PulseService.start(app)
            } catch (error: Exception) {
                Log.w(TAG, "cannot start foreground service after $action", error)
            }
        }
    }

    companion object {
        private const val TAG = "PhonePulseBoot"
    }
}
