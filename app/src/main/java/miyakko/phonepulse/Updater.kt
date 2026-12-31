package miyakko.phonepulse

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

/**
 * 极简低功耗应用内升级（基于 GitHub Releases）：
 * - 绝不在后台定时轮询；仅在前台打开时最多每 24 小时检查一次，或由用户在设置页手动触发。
 * - 严格校验 HTTPS + GitHub 域名白名单（含重定向每一跳）、50MB 体积上限、可选 SHA-256 摘要以及
 *   APK ZIP 结构（含 AndroidManifest.xml），校验通过才拉起系统安装器。
 */
object Updater {
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/yabo083/phone-pulse/releases/latest"
    private const val MAX_JSON_BYTES = 256 * 1024
    private const val MAX_APK_BYTES = 50L * 1024L * 1024L
    private const val MAX_REDIRECTS = 5
    private const val TIMEOUT_MS = 10_000
    const val AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

    private val ALLOWED_HOSTS = setOf(
        "github.com",
        "api.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com"
    )

    data class ReleaseInfo(
        val version: String,
        val tagName: String,
        val notes: String,
        val apkUrl: String?,
        val assetName: String?,
        val sha256: String?,
        val sizeBytes: Long,
        val htmlUrl: String
    )

    sealed class CheckResult {
        data class Available(val release: ReleaseInfo) : CheckResult()
        data class UpToDate(val latestVersion: String) : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    sealed class DownloadResult {
        data class Ready(val file: File) : DownloadResult()
        data class Error(val message: String) : DownloadResult()
    }

    sealed class InstallResult {
        data object Launched : InstallResult()
        data object NeedsPermission : InstallResult()
        data class Error(val message: String) : InstallResult()
    }

    fun isAllowedHttpsUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return false
        return try {
            val host = URL(trimmed).host.lowercase()
            host in ALLOWED_HOSTS
        } catch (_: Exception) {
            false
        }
    }

    /** 比较 SemVer 版本号（忽略前缀 v；正式版 > 同版本号预发布版；预发布段按字典序比较）。 */
    fun isNewerVersion(remoteRaw: String, currentRaw: String): Boolean {
        val remote = parseSemVer(remoteRaw) ?: return false
        val current = parseSemVer(currentRaw) ?: return false
        for (i in 0..2) {
            if (remote.nums[i] != current.nums[i]) return remote.nums[i] > current.nums[i]
        }
        if (remote.pre == current.pre) return false
        if (remote.pre.isEmpty() && current.pre.isNotEmpty()) return true
        if (remote.pre.isNotEmpty() && current.pre.isEmpty()) return false
        return remote.pre > current.pre
    }

    private data class SemVer(val nums: IntArray, val pre: String)

    private fun parseSemVer(raw: String): SemVer? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        if (cleaned.isEmpty()) return null
        val dashIdx = cleaned.indexOf('-')
        val core = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
        val pre = if (dashIdx >= 0) cleaned.substring(dashIdx + 1) else ""
        val parts = core.split('.')
        if (parts.isEmpty() || parts.size > 3) return null
        val nums = IntArray(3)
        for (i in parts.indices) {
            val n = parts[i].toIntOrNull() ?: return null
            if (n < 0) return null
            nums[i] = n
        }
        return SemVer(nums, pre)
    }

    /** 解析 GitHub Release JSON；若非新版本或 JSON 无效返回对应结果。 */
    fun parseReleaseJson(jsonText: String, currentVersion: String): CheckResult {
        return try {
            val obj = JSONObject(jsonText)
            if (obj.optBoolean("draft", false)) {
                return CheckResult.UpToDate(currentVersion)
            }
            val tag = obj.optString("tag_name").trim()
            val version = tag.removePrefix("v").removePrefix("V")
            if (version.isEmpty()) return CheckResult.Error("版本信息格式异常")
            if (!isNewerVersion(version, currentVersion)) {
                return CheckResult.UpToDate(version)
            }
            val htmlUrl = obj.optString("html_url").trim().takeIf { isAllowedHttpsUrl(it) }
                ?: "https://github.com/yabo083/phone-pulse/releases"
            val notes = obj.optString("body").trim().ifEmpty { "常规优化与问题修复" }
            val assets = obj.optJSONArray("assets")

            var bestUrl: String? = null
            var bestName: String? = null
            var bestSha256: String? = null
            var bestSize = 0L
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val item = assets.optJSONObject(i) ?: continue
                    val name = item.optString("name").trim()
                    val url = item.optString("browser_download_url").trim()
                    if (!name.endsWith(".apk", ignoreCase = true)) continue
                    if (!isAllowedHttpsUrl(url)) continue
                    val size = item.optLong("size", 0L).coerceAtLeast(0L)
                    val digest = item.optString("digest").trim()
                    val sha = if (digest.startsWith("sha256:", ignoreCase = true)) {
                        digest.substring(7).lowercase().takeIf { it.matches(Regex("[0-9a-f]{64}")) }
                    } else {
                        null
                    }
                    if (bestUrl == null || name.contains("release", ignoreCase = true)) {
                        bestUrl = url
                        bestName = name
                        bestSha256 = sha
                        bestSize = size
                    }
                }
            }
            CheckResult.Available(
                ReleaseInfo(
                    version = version,
                    tagName = tag,
                    notes = notes.take(2_000),
                    apkUrl = bestUrl,
                    assetName = bestName,
                    sha256 = bestSha256,
                    sizeBytes = bestSize,
                    htmlUrl = htmlUrl
                )
            )
        } catch (_: Exception) {
            CheckResult.Error("无法解析更新信息")
        }
    }

    suspend fun checkLatest(currentVersion: String = BuildConfig.VERSION_NAME): CheckResult =
        withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = openAllowedHttps(
                    startUrl = LATEST_RELEASE_API,
                    userAgent = "PhonePulse-Android/$currentVersion",
                    accept = "application/vnd.github+json",
                    readTimeoutMs = TIMEOUT_MS
                )
                val code = conn.responseCode
                if (code == 404) return@withContext CheckResult.UpToDate(currentVersion)
                if (code == 403 || code == 429) return@withContext CheckResult.Error("检查频率受限，请稍后再试")
                if (code !in 200..299) return@withContext CheckResult.Error("检查更新失败（HTTP $code）")
                val raw = conn.inputStream
                val stream = if ("gzip".equals(conn.contentEncoding, ignoreCase = true)) GZIPInputStream(raw) else raw
                val text = stream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buf = CharArray(4096)
                    val out = StringBuilder()
                    while (out.length < MAX_JSON_BYTES) {
                        coroutineContext.ensureActive()
                        val n = reader.read(buf)
                        if (n < 0) break
                        out.append(buf, 0, n)
                    }
                    out.toString()
                }
                parseReleaseJson(text, currentVersion)
            } catch (e: CancellationException) {
                throw e
            } catch (_: java.net.SocketTimeoutException) {
                CheckResult.Error("连接 GitHub 超时，请检查网络")
            } catch (_: java.net.UnknownHostException) {
                CheckResult.Error("无法访问 GitHub，请检查网络连接")
            } catch (_: Exception) {
                CheckResult.Error("检查更新失败，请稍后重试")
            } finally {
                conn?.disconnect()
            }
        }

    suspend fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (Float) -> Unit
    ): DownloadResult = withContext(Dispatchers.IO) {
        val initialUrl = release.apkUrl
            ?.takeIf { isAllowedHttpsUrl(it) }
            ?: return@withContext DownloadResult.Error("该版本未提供受信任的 Android 安装包")

        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { old -> runCatching { old.delete() } }

        val safeVer = release.version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val targetFile = File(dir, "PhonePulse-$safeVer.apk")
        val tmpFile = File(dir, "PhonePulse-$safeVer.apk.tmp")

        var conn: HttpURLConnection? = null
        try {
            conn = openAllowedHttps(
                startUrl = initialUrl,
                userAgent = "PhonePulse-Android/${BuildConfig.VERSION_NAME}",
                accept = null,
                readTimeoutMs = 20_000
            )
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext DownloadResult.Error("下载失败（HTTP $code）")
            }
            val expectedTotal = conn.contentLengthLong.takeIf { it > 0 } ?: release.sizeBytes
            if (expectedTotal > MAX_APK_BYTES) {
                return@withContext DownloadResult.Error("安装包体积异常，已中止下载")
            }

            val shaDigest = if (release.sha256 != null) MessageDigest.getInstance("SHA-256") else null
            var downloaded = 0L
            var lastReportedPct = -1
            var lastReportMs = 0L

            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > MAX_APK_BYTES) {
                            throw IllegalStateException("APK exceeds max size")
                        }
                        output.write(buffer, 0, read)
                        shaDigest?.update(buffer, 0, read)
                        if (expectedTotal > 0L) {
                            val fraction = (downloaded.toFloat() / expectedTotal.toFloat()).coerceIn(0f, 1f)
                            val pct = (fraction * 100).toInt()
                            val nowMs = System.currentTimeMillis()
                            if (pct > lastReportedPct && nowMs - lastReportMs >= 80L) {
                                lastReportedPct = pct
                                lastReportMs = nowMs
                                withContext(Dispatchers.Main) { onProgress(fraction) }
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (shaDigest != null) {
                val actualHex = shaDigest.digest().joinToString("") { "%02x".format(it) }
                if (!actualHex.equals(release.sha256, ignoreCase = true)) {
                    tmpFile.delete()
                    return@withContext DownloadResult.Error("安装包 SHA-256 校验失败，请重试")
                }
            }
            if (!isValidApkArchive(tmpFile)) {
                tmpFile.delete()
                return@withContext DownloadResult.Error("安装包结构校验失败，请重试")
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            withContext(Dispatchers.Main) { onProgress(1f) }
            DownloadResult.Ready(targetFile)
        } catch (e: CancellationException) {
            tmpFile.delete()
            throw e
        } catch (_: Exception) {
            tmpFile.delete()
            DownloadResult.Error("下载中断或网络超时，请重试")
        } finally {
            conn?.disconnect()
        }
    }

    private fun openAllowedHttps(
        startUrl: String,
        userAgent: String,
        accept: String?,
        readTimeoutMs: Int
    ): HttpURLConnection {
        var current = startUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!isAllowedHttpsUrl(current)) {
                throw SecurityException("Untrusted update host or non-HTTPS URL blocked")
            }
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = TIMEOUT_MS
                readTimeout = readTimeoutMs
                useCaches = false
                setRequestProperty("User-Agent", userAgent)
                if (accept != null) {
                    setRequestProperty("Accept", accept)
                    setRequestProperty("Accept-Encoding", "gzip")
                }
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Empty redirect location")
                current = URL(URL(current), loc).toString()
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun isValidApkArchive(file: File): Boolean {
        if (!file.exists() || file.length() < 64) return false
        return try {
            ZipFile(file).use { zip ->
                zip.getEntry("AndroidManifest.xml") != null
            }
        } catch (_: Exception) {
            false
        }
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
    }

    fun installApk(context: Context, apkFile: File): InstallResult {
        if (!apkFile.exists()) return InstallResult.Error("安装包已失效，请重新下载")
        if (!canInstallPackages(context)) return InstallResult.NeedsPermission
        return try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            InstallResult.Launched
        } catch (_: Exception) {
            InstallResult.Error("无法拉起系统安装器，请前往 GitHub 下载")
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format(java.util.Locale.US, "%.1f MB", mb)
        else "${(bytes / 1024L).coerceAtLeast(1L)} KB"
    }
}
