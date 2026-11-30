package miyakko.phonepulse

import android.content.Context
import org.json.JSONArray
import java.io.File

/**
 * 离线待发队列：服务器不可达时把整条 payload 原样存下来，下次成功前按顺序补发。
 * 上限 20 条、单条 32KB，超出丢最旧的——手机端不能因为服务器长期不可达而无限长胖。
 */
object Outbox {
    private const val MAX_ENTRIES = 20
    private const val MAX_BYTES = 32 * 1024

    private fun file(context: Context) = File(context.filesDir, "outbox.json")

    fun read(context: Context): List<String> {
        return try {
            val f = file(context)
            if (!f.exists()) return emptyList()
            val array = JSONArray(f.readText())
            (0 until array.length()).mapNotNull { index -> array.optString(index).takeIf { it.isNotEmpty() } }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun write(context: Context, entries: List<String>) {
        try {
            file(context).writeText(JSONArray(entries).toString())
        } catch (_: Exception) {
            // 写不进去就算了：主流程已经成功过一次，队列不是真相源。
        }
    }

    fun add(context: Context, payload: String) {
        if (payload.toByteArray().size > MAX_BYTES) return
        val entries = read(context).toMutableList()
        entries.add(payload)
        while (entries.size > MAX_ENTRIES) entries.removeAt(0)
        write(context, entries)
    }

    fun clear(context: Context) {
        try {
            file(context).delete()
        } catch (_: Exception) {
        }
    }

    fun size(context: Context): Int = read(context).size
}
