package miyakko.phonepulse

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Health Connect 读取：只取生成早晚安需要的两项——昨夜睡眠与今日步数。
 * 权限没给齐就返回 null，由上方决定不发送该事件。
 */
object HealthRead {
    private const val TAG = "PhonePulseHealth"

    val permissions: Set<String> = setOf(
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class)
    )

    fun available(context: Context): Boolean =
        HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE

    private fun client(context: Context): HealthConnectClient = HealthConnectClient.getOrCreate(context)

    suspend fun granted(context: Context): Boolean {
        if (!available(context)) {
            Log.i(TAG, "health connect unavailable")
            return false
        }
        return try {
            val granted = client(context).permissionController.getGrantedPermissions()
            val ok = granted.containsAll(permissions)
            Log.i(TAG, "granted=${granted.size} needed=${permissions.size} ok=$ok missing=${permissions - granted}")
            ok
        } catch (error: Exception) {
            Log.w(TAG, "permission check failed", error)
            false
        }
    }

    /** 最近 36 小时里最长的一段睡眠；醒来时间太早的（超过 20 小时前）不算昨夜。 */
    suspend fun lastSleep(context: Context): JSONObject? {
        if (!granted(context)) return null
        return try {
            val end = Instant.now()
            val start = end.minus(36, ChronoUnit.HOURS)
            val response = client(context).readRecords(
                ReadRecordsRequest(
                    recordType = SleepSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(start, end)
                )
            )
            val cutoff = end.minus(20, ChronoUnit.HOURS)
            val best = response.records
                .filter { it.endTime.isAfter(cutoff) && it.endTime.isAfter(it.startTime) }
                .maxByOrNull { Duration.between(it.startTime, it.endTime).toMinutes() }
                ?: return null
            val minutes = Duration.between(best.startTime, best.endTime).toMinutes().coerceIn(0, 1440)
            JSONObject()
                .put("start", best.startTime.toString())
                .put("end", best.endTime.toString())
                .put("minutes", minutes)
        } catch (error: Exception) {
            Log.w(TAG, "read sleep failed", error)
            null
        }
    }

    suspend fun stepsToday(context: Context): Long? {
        if (!granted(context)) return null
        return try {
            val zone = ZoneId.systemDefault()
            val start = LocalDate.now(zone).atStartOfDay(zone).toInstant()
            val response = client(context).aggregate(
                AggregateRequest(
                    metrics = setOf(StepsRecord.COUNT_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(start, Instant.now())
                )
            )
            response[StepsRecord.COUNT_TOTAL]?.coerceIn(0, 200_000)
        } catch (error: Exception) {
            Log.w(TAG, "read steps failed", error)
            null
        }
    }
}
