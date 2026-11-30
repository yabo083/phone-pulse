package miyakko.phonepulse

import android.content.Context

/** 服务器地址、令牌与上报节奏。只存应用私有目录，随卸载一起消失。 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("phone-pulse", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = sp.getString("server", "") ?: ""
        set(value) = sp.edit().putString("server", value.trim().trimEnd('/')).apply()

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

    val paired: Boolean get() = serverUrl.isNotEmpty() && token.isNotEmpty()

    fun quiet(nowHour: Int): Boolean {
        if (quietStart == quietEnd) return false
        return if (quietStart < quietEnd) nowHour in quietStart until quietEnd else nowHour >= quietStart || nowHour < quietEnd
    }
}
