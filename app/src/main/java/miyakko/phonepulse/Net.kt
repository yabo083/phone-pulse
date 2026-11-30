package miyakko.phonepulse

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * 只发一种请求：JSON。响应按上限读取，避免服务端异常时把大响应读进内存。
 * 错误分类保留在消息里（证书 / 超时 / 401 / 5xx），配对页要直接给用户看。
 */
object Net {
    sealed class Result {
        data class Ok(val body: String) : Result()
        data class Failure(val kind: String, val message: String) : Result()
    }

    suspend fun get(url: String, token: String): Result = call("GET", url, token, null)

    suspend fun post(url: String, token: String, body: String): Result = call("POST", url, token, body)

    private suspend fun call(method: String, url: String, token: String, body: String?): Result =
        withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = 8_000
                    readTimeout = 10_000
                    setRequestProperty("authorization", "Bearer $token")
                    if (body != null) {
                        doOutput = true
                        setRequestProperty("content-type", "application/json; charset=utf-8")
                    }
                }
                if (body != null) {
                    connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val text = stream?.bufferedReader()?.use { reader ->
                    val buffer = CharArray(4096)
                    val out = StringBuilder()
                    while (out.length < 16_384) {
                        val read = reader.read(buffer)
                        if (read < 0) break
                        out.append(buffer, 0, read)
                    }
                    out.toString()
                } ?: ""
                if (status in 200..299) Result.Ok(text)
                else Result.Failure(errorKind(status), "HTTP $status ${text.take(300)}")
            } catch (error: javax.net.ssl.SSLException) {
                Result.Failure("tls", error.message ?: "证书不受信任")
            } catch (error: java.net.SocketTimeoutException) {
                Result.Failure("timeout", "连接或读取超时")
            } catch (error: java.net.UnknownHostException) {
                Result.Failure("dns", "解析不了服务器地址")
            } catch (error: Exception) {
                Result.Failure("network", error.message ?: error.javaClass.simpleName)
            } finally {
                connection?.disconnect()
            }
        }

    private fun errorKind(status: Int): String = when (status) {
        401, 403 -> "auth"
        413 -> "size"
        429 -> "rate"
        in 500..599 -> "server"
        else -> "http"
    }
}
