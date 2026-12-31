package miyakko.phonepulse

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import org.json.JSONObject

/**
 * 傻瓜化配对解析器：支持从剪贴板或深链一次性提取服务器地址和令牌。
 * 兼容以下格式：
 * 1) phonepulse://pair?url=http://192.168.0.107:5028&token=xxxx
 * 2) {"url":"...","token":"..."} 或 {"server":"...","token":"..."}
 * 3) 多行或空格分隔的任意文本（同时包含 http(s):// 地址与令牌）
 */
object PairingParser {
    data class Credentials(val serverUrl: String, val token: String)

    private val URL_REGEX = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val TOKEN_REGEX = Regex("""[A-Za-z0-9._-]{16,}""")

    fun parse(raw: String): Credentials? {
        val text = raw.trim()
        if (text.isEmpty()) return null

        if (text.startsWith("phonepulse://", ignoreCase = true)) {
            return parseDeepLink(text)
        }

        if (text.startsWith("{") && text.endsWith("}")) {
            try {
                val obj = JSONObject(text)
                val url = obj.optString("url").ifBlank { obj.optString("server") }.trim()
                val token = obj.optString("token").trim()
                if (url.isNotEmpty() && token.isNotEmpty()) {
                    return Credentials(Prefs.normalizeUrl(url), token)
                }
            } catch (_: Exception) {
                // fallback to plain text extraction
            }
        }

        val urlMatch = URL_REGEX.find(text) ?: return null
        val url = urlMatch.value.trimEnd('/', ',', ';', ')')
        val rest = text.removeRange(urlMatch.range)
        val labeledToken = Regex("""(?:token|令牌)\s*[:=：]\s*([A-Za-z0-9._-]{8,})""", RegexOption.IGNORE_CASE)
            .find(rest)?.groupValues?.getOrNull(1)
        val token = labeledToken ?: TOKEN_REGEX.find(rest)?.value
        if (token.isNullOrBlank()) return null
        return Credentials(Prefs.normalizeUrl(url), token.trim())
    }

    fun parseDeepLink(uriString: String): Credentials? {
        return try {
            val uri = URI(uriString.trim())
            val query = uri.rawQuery ?: return null
            val params = query.split("&").mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                    URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            }.toMap()
            val url = (params["url"] ?: params["server"])?.trim().orEmpty()
            val token = params["token"]?.trim().orEmpty()
            if (url.isEmpty() || token.isEmpty()) null
            else Credentials(Prefs.normalizeUrl(url), token)
        } catch (_: Exception) {
            null
        }
    }

    fun buildShareLink(serverUrl: String, token: String): String {
        val u = URLEncoder.encode(serverUrl.trim().trimEnd('/'), "UTF-8")
        val t = URLEncoder.encode(token.trim(), "UTF-8")
        return "phonepulse://pair?url=$u&token=$t"
    }
}
