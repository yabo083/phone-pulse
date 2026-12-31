package miyakko.phonepulse

import android.content.Context
import android.os.Build

/** 服务器地址、令牌、上报节拍与退避状态。仅存应用私有目录。 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("phone-pulse", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = sp.getString("server", "") ?: ""
        set(value) = sp.edit().putString("server", normalizeUrl(value)).apply()

    var token: String
        get() = sp.getString("token", "") ?: ""
        set(value) = sp.edit().putString("token", value.trim()).apply()

    var intervalMinutes: Int
        get() = sp.getInt("interval", 60)
        set(value) = sp.edit().putInt("interval", value.coerceIn(15, 360)).apply()

    var quietStart: Int
        get() = sp.getInt("quietStart", 23)
        set(value) = sp.edit().putInt("quietStart", value.coerceIn(0, 23)).apply()

    var quietEnd: Int
        get() = sp.getInt("quietEnd", 7)
        set(value) = sp.edit().putInt("quietEnd", value.coerceIn(0, 23)).apply()

    var lastReportAt: Long
        get() = sp.getLong("lastReportAt", 0L)
        set(value) = sp.edit().putLong("lastReportAt", value).apply()

    var lastAttemptAt: Long
        get() = sp.getLong("lastAttemptAt", 0L)
        set(value) = sp.edit().putLong("lastAttemptAt", value).apply()

    /** 下一次主闹钟应触发的时间（0 表示未排），供 WorkManager 判断主闹钟是否已过期。 */
    var nextAlarmAt: Long
        get() = sp.getLong("nextAlarmAt", 0L)
        set(value) = sp.edit().putLong("nextAlarmAt", value).apply()

    var consecutiveFailures: Int
        get() = sp.getInt("consecutiveFailures", 0)
        set(value) = sp.edit().putInt("consecutiveFailures", value.coerceAtLeast(0)).apply()

    var stepDay: String
        get() = sp.getString("stepDay", "") ?: ""
        set(value) = sp.edit().putString("stepDay", value).apply()

    var stepLastTotal: Long
        get() = sp.getLong("stepLastTotal", -1L)
        set(value) = sp.edit().putLong("stepLastTotal", value).apply()

    var stepAccum: Long
        get() = sp.getLong("stepAccum", 0L)
        set(value) = sp.edit().putLong("stepAccum", value).apply()

    var lastError: String
        get() = sp.getString("lastError", "") ?: ""
        set(value) = sp.edit().putString("lastError", value).apply()

    var lastErrorKind: String
        get() = sp.getString("lastErrorKind", "") ?: ""
        set(value) = sp.edit().putString("lastErrorKind", value).apply()

    /** 最近一次前台检查应用更新的时间，限制自动检查最多 24 小时一次。 */
    var lastUpdateCheckAt: Long
        get() = sp.getLong("lastUpdateCheckAt", 0L)
        set(value) = sp.edit().putLong("lastUpdateCheckAt", value).apply()

    /** 国产强冻结 ROM 默认开启常驻低功耗前台服务；类原生 ROM 可按需关闭进一步省电。 */
    var keepAliveService: Boolean
        get() = if (sp.contains("keepAliveService")) {
            sp.getBoolean("keepAliveService", true)
        } else {
            isAggressiveOem()
        }
        set(value) = sp.edit().putBoolean("keepAliveService", value).apply()

    val paired: Boolean get() = serverUrl.isNotEmpty() && token.isNotEmpty()

    fun quiet(nowHour: Int): Boolean {
        if (quietStart == quietEnd) return false
        return if (quietStart < quietEnd) {
            nowHour in quietStart until quietEnd
        } else {
            nowHour >= quietStart || nowHour < quietEnd
        }
    }

    fun recordSuccess(now: Long) {
        sp.edit()
            .putLong("lastReportAt", now)
            .putLong("lastAttemptAt", now)
            .putInt("consecutiveFailures", 0)
            .putString("lastError", "")
            .putString("lastErrorKind", "")
            .apply()
    }

    fun recordFailure(now: Long, kind: String, message: String) {
        sp.edit()
            .putLong("lastAttemptAt", now)
            .putInt("consecutiveFailures", (consecutiveFailures + 1).coerceAtMost(10))
            .putString("lastErrorKind", kind)
            .putString("lastError", message)
            .apply()
    }

    fun clearPairing() {
        sp.edit()
            .putString("server", "")
            .putString("token", "")
            .putLong("lastReportAt", 0L)
            .putLong("lastAttemptAt", 0L)
            .putLong("nextAlarmAt", 0L)
            .putInt("consecutiveFailures", 0)
            .putString("lastError", "")
            .putString("lastErrorKind", "")
            .putString("stepDay", "")
            .putLong("stepLastTotal", -1L)
            .putLong("stepAccum", 0L)
            .apply()
    }

    companion object {
        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            return if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                "http://$trimmed"
            }
        }

        fun isAggressiveOem(): Boolean {
            val m = Build.MANUFACTURER.lowercase()
            return m.contains("vivo") || m.contains("iqoo") ||
                m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ||
                m.contains("oppo") || m.contains("oneplus") || m.contains("realme") ||
                m.contains("huawei") || m.contains("honor") || m.contains("meizu")
        }
    }
}
