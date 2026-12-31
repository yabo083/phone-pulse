package miyakko.phonepulse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class CoreLogicTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun ms(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `failure backoff prevents 3 second retry loop`() {
        val now = ms(2026, 12, 31, 14, 0)
        val oldReport = ms(2026, 12, 31, 10, 0)

        val retry1 = Alarms.computeNextAt(60, oldReport, now, 1, 23, 7, now, zone)
        assertEquals(now + 2 * 60_000L, retry1)

        val retry2 = Alarms.computeNextAt(60, oldReport, now, 2, 23, 7, now, zone)
        assertEquals(now + 4 * 60_000L, retry2)

        val retry3 = Alarms.computeNextAt(60, oldReport, now, 3, 23, 7, now, zone)
        assertEquals(now + 8 * 60_000L, retry3)

        // Caps at intervalMinutes (60m)
        val retryCapped = Alarms.computeNextAt(60, oldReport, now, 8, 23, 7, now, zone)
        assertEquals(now + 60 * 60_000L, retryCapped)
    }

    @Test
    fun `quiet hours push wakeup to morning end`() {
        val now = ms(2026, 12, 31, 22, 30)
        val next = Alarms.computeNextAt(60, now, now, 0, 23, 7, now, zone)
        val expectedMorning = ms(2027, 1, 1, 7, 0) + 3_000L
        assertEquals(expectedMorning, next)
    }

    @Test
    fun `pairing parser supports deep link json and multiline paste`() {
        val link = PairingParser.buildShareLink("http://192.0.2.10:5028", "abc1234567890def1234")
        val parsedLink = PairingParser.parse(link)
        assertNotNull(parsedLink)
        assertEquals("http://192.0.2.10:5028", parsedLink!!.serverUrl)
        assertEquals("abc1234567890def1234", parsedLink.token)

        val parsedJson = PairingParser.parse("""{"server":"https://bot.example.com/","token":"mySecretToken123456"}""")
        assertNotNull(parsedJson)
        assertEquals("https://bot.example.com", parsedJson!!.serverUrl)
        assertEquals("mySecretToken123456", parsedJson.token)

        val parsedMultiline = PairingParser.parse("服务器: http://192.0.2.11:5028\n令牌: a1b2c3d4e5f6g7h8i9j0")
        assertNotNull(parsedMultiline)
        assertEquals("http://192.0.2.11:5028", parsedMultiline!!.serverUrl)
        assertEquals("a1b2c3d4e5f6g7h8i9j0", parsedMultiline.token)

        assertNull(PairingParser.parse("just random text"))
    }

    @Test
    fun `sleep gap detects longest overnight screen off`() {
        val off = ms(2026, 12, 30, 23, 40)
        val on = ms(2026, 12, 31, 7, 10)
        val gap = Signals.sleepGap(
            listOf(
                Signals.ScreenEvent(ms(2026, 12, 30, 22, 0), true),
                Signals.ScreenEvent(off, false),
                Signals.ScreenEvent(on, true)
            ),
            zone
        )
        assertNotNull(gap)
        assertEquals(off, gap!!.first)
        assertEquals(on, gap.second)
        assertTrue((gap.second - gap.first) == (7 * 60 + 30) * 60_000L)
    }

    @Test
    fun `updater semver comparison handles prefixes and prereleases`() {
        assertTrue(Updater.isNewerVersion("v0.3.1", "0.3.0"))
        assertTrue(Updater.isNewerVersion("0.4.0", "0.3.9"))
        assertTrue(Updater.isNewerVersion("1.0.0", "0.9.9"))
        assertTrue(Updater.isNewerVersion("0.3.1", "0.3.1-beta.1"))
        assertTrue(!Updater.isNewerVersion("0.3.0", "0.3.0"))
        assertTrue(!Updater.isNewerVersion("0.2.9", "0.3.0"))
        assertTrue(!Updater.isNewerVersion("0.3.1-rc.1", "0.3.1"))
        assertTrue(!Updater.isNewerVersion("invalid", "0.3.0"))
    }

    @Test
    fun `updater release parser picks https release apk and rejects http`() {
        val json = """
            {
              "tag_name": "v0.4.0",
              "html_url": "https://github.com/yabo083/phone-pulse/releases/tag/v0.4.0",
              "body": "Fix battery and add updater",
              "assets": [
                {"name": "PhonePulse-v0.4.0-ios-unsigned.ipa", "browser_download_url": "https://github.com/yabo083/phone-pulse/releases/download/v0.4.0/app.ipa", "size": 430000},
                {"name": "PhonePulse-v0.4.0-android-release.apk", "browser_download_url": "https://github.com/yabo083/phone-pulse/releases/download/v0.4.0/app-release.apk", "size": 1400000, "digest": "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"}
              ]
            }
        """.trimIndent()
        val res = Updater.parseReleaseJson(json, "0.3.1")
        assertTrue(res is Updater.CheckResult.Available)
        val release = (res as Updater.CheckResult.Available).release
        assertEquals("0.4.0", release.version)
        assertEquals("https://github.com/yabo083/phone-pulse/releases/download/v0.4.0/app-release.apk", release.apkUrl)
        assertEquals("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", release.sha256)
        assertEquals(1400000L, release.sizeBytes)

        val same = Updater.parseReleaseJson(json, "0.4.0")
        assertTrue(same is Updater.CheckResult.UpToDate)

        // Reject both http:// and untrusted https:// hosts
        val insecureJson = """
            {
              "tag_name": "v0.4.0",
              "html_url": "https://evil.example.com/phish",
              "assets": [
                {"name": "app-release.apk", "browser_download_url": "http://github.com/a/b.apk", "size": 1000},
                {"name": "app2-release.apk", "browser_download_url": "https://evil.example.com/app.apk", "size": 1000}
              ]
            }
        """.trimIndent()
        val insecure = Updater.parseReleaseJson(insecureJson, "0.3.1")
        assertTrue(insecure is Updater.CheckResult.Available)
        val insecureRel = (insecure as Updater.CheckResult.Available).release
        assertNull(insecureRel.apkUrl)
        assertEquals("https://github.com/yabo083/phone-pulse/releases", insecureRel.htmlUrl)
    }
}
