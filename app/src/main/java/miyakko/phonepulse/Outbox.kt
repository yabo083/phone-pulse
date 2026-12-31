package miyakko.phonepulse

import android.content.Context
import org.json.JSONArray
import java.io.File

/**
 * 离线待发队列：服务器不可达时暂存 payload，恢复后按顺序补发。
 * 内存缓存队列长度，避免 UI 重组时读取闪存；写入采用临时文件原子替换。
 */
object Outbox {
    private const val MAX_ENTRIES = 20
    private const val MAX_BYTES = 32 * 1024

    @Volatile
    private var cachedCount: Int = -1

    private fun file(context: Context) = File(context.filesDir, "outbox.json")

    @Synchronized
    fun read(context: Context): List<String> {
        val list = try {
            val f = file(context)
            if (!f.exists()) emptyList()
            else {
                val array = JSONArray(f.readText())
                (0 until array.length()).mapNotNull { index ->
                    array.optString(index).takeIf { it.isNotEmpty() }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
        cachedCount = list.size
        return list
    }

    @Synchronized
    fun write(context: Context, entries: List<String>) {
        val bounded = if (entries.size > MAX_ENTRIES) entries.takeLast(MAX_ENTRIES) else entries
        try {
            val target = file(context)
            if (bounded.isEmpty()) {
                if (target.exists()) target.delete()
            } else {
                val tmp = File(context.filesDir, "outbox.json.tmp")
                tmp.writeText(JSONArray(bounded).toString())
                if (!tmp.renameTo(target)) {
                    target.writeText(JSONArray(bounded).toString())
                    tmp.delete()
                }
            }
            cachedCount = bounded.size
        } catch (_: Exception) {
            // 队列仅作容灾缓存，写入失败不影响主流程
        }
    }

    @Synchronized
    fun add(context: Context, payload: String) {
        if (payload.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return
        val entries = read(context).toMutableList()
        entries.add(payload)
        while (entries.size > MAX_ENTRIES) entries.removeAt(0)
        write(context, entries)
    }

    @Synchronized
    fun clear(context: Context) {
        try {
            file(context).delete()
        } catch (_: Exception) {
        }
        cachedCount = 0
    }

    /** 优先返回内存缓存值，Compose 渲染零磁盘 I/O。 */
    fun size(context: Context): Int {
        val current = cachedCount
        return if (current >= 0) current else read(context).size
    }
}
