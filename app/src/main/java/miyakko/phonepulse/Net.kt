package miyakko.phonepulse

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * 极简低开销 HTTP 客户端（无额外第三方网络库依赖，减少 APK 体积与常驻内存）。
 * 提供清晰的中文诊断文案，让普通用户一眼看懂连接失败原因。
 */
object Net {
    sealed class Result {
        data class Ok(val body: String) : Result()
        data class Failure(val kind: String, val message: String) : Result()
    }

    const val DEFAULT_TIMEOUT_MS = 8_000

    suspend fun get(url: String, token: String, timeoutMs: Int = DEFAULT_TIMEOUT_MS): Result =
        call("GET", url, token, null, timeoutMs)

    suspend fun post(url: String, token: String, body: String, timeoutMs: Int = DEFAULT_TIMEOUT_MS): Result =
        call("POST", url, token, body, timeoutMs)

    fun humanHint(kind: String, raw: String = ""): String = when (kind) {
        "offline" -> "手机当前无网络连接，已暂存，联网后自动补发"
        "auth" -> "令牌校验失败，请检查是否复制完整"
        "dns" -> "找不到服务器，请检查地址或确认已连上家庭网络 / 组网"
        "tls" -> "HTTPS 证书不受信任，内网可改用 http:// 地址"
        "timeout" -> "连接超时，请确认服务器正在运行且网络可达"
        "size" -> "单次上报数据过大，已自动跳过"
        "rate" -> "上报过于频繁，稍后会自动恢复"
        "server" -> "服务端暂时异常，稍后会自动重试"
        "deferred" -> "本次同步超时，剩余数据已排队等待下次补发"
        "cleartext" -> "系统拦截了明文 HTTP 连接，请检查网络安全配置或改用 HTTPS 地址"
        else -> raw.ifBlank { "网络暂时不可用，稍后将自动重试" }
    }

    private suspend fun call(method: String, url: String, token: String, body: String?, timeoutMs: Int): Result =
        withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = minOf(timeoutMs, 6_000).coerceAtLeast(500)
                    readTimeout = timeoutMs.coerceAtLeast(500)
                    useCaches = false
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept-Encoding", "gzip")
                    if (body != null) {
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    }
                }
                if (body != null) {
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                }
                val status = connection.responseCode
                val rawStream: InputStream? = if (status in 200..299) connection.inputStream else connection.errorStream
                val stream = if (rawStream != null && "gzip".equals(connection.contentEncoding, ignoreCase = true)) {
                    GZIPInputStream(rawStream)
                } else {
                    rawStream
                }
                val text = stream?.bufferedReader()?.use { reader ->
                    val buffer = CharArray(2048)
                    val out = StringBuilder()
                    while (out.length < 16_384) {
                        val read = reader.read(buffer)
                        if (read < 0) break
                        out.append(buffer, 0, read)
                    }
                    out.toString()
                } ?: ""
                if (status in 200..299) Result.Ok(text)
                else Result.Failure(errorKind(status), "HTTP $status ${text.take(200)}".trim())
            } catch (error: javax.net.ssl.SSLException) {
                Result.Failure("tls", error.message ?: "证书不受信任")
            } catch (_: java.net.SocketTimeoutException) {
                Result.Failure("timeout", "连接或读取超时")
            } catch (_: java.net.UnknownHostException) {
                Result.Failure("dns", "解析不了服务器地址")
            } catch (error: java.io.IOException) {
                if (isCleartextBlocked(error.message)) {
                    Result.Failure("cleartext", error.message ?: "cleartext blocked")
                } else {
                    Result.Failure("network", error.message ?: error.javaClass.simpleName)
                }
            } catch (error: SecurityException) {
                if (isCleartextBlocked(error.message)) {
                    Result.Failure("cleartext", error.message ?: "cleartext blocked")
                } else {
                    Result.Failure("network", error.message ?: error.javaClass.simpleName)
                }
            } catch (error: Exception) {
                Result.Failure("network", error.message ?: error.javaClass.simpleName)
            } finally {
                connection?.disconnect()
            }
        }

    /** Android 网络安全策略拦截明文 HTTP 时，异常消息通常是 "CLEARTEXT communication ... not permitted"。 */
    private fun isCleartextBlocked(message: String?): Boolean =
        message != null && message.contains("cleartext", ignoreCase = true)

    private fun errorKind(status: Int): String = when (status) {
        401, 403 -> "auth"
        413 -> "size"
        429 -> "rate"
        in 500..599 -> "server"
        else -> "http"
    }
}
