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
        val link = PairingParser.buildShareLink("http://192.168.0.107:5028", "abc1234567890def1234")
        val parsedLink = PairingParser.parse(link)
        assertNotNull(parsedLink)
        assertEquals("http://192.168.0.107:5028", parsedLink!!.serverUrl)
        assertEquals("abc1234567890def1234", parsedLink.token)

        val parsedJson = PairingParser.parse("""{"server":"https://bot.example.com/","token":"mySecretToken123456"}""")
        assertNotNull(parsedJson)
        assertEquals("https://bot.example.com", parsedJson!!.serverUrl)
        assertEquals("mySecretToken123456", parsedJson.token)

        val parsedMultiline = PairingParser.parse("服务器: http://10.0.0.5:5028\n令牌: a1b2c3d4e5f6g7h8i9j0")
        assertNotNull(parsedMultiline)
        assertEquals("http://10.0.0.5:5028", parsedMultiline!!.serverUrl)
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
}
