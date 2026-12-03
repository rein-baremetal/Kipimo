package app.kipimo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportTest {
    private val env = Diag.Env("1.0.0", AppCfg.ENGINE_VERSION, "1", "Android 14 (API 34)", "Pixel 8", "1080x2400", "en", "system", false, false, false)

    @Test fun addressAndSubjectTags() {
        assertEquals("reindev.official@gmail.com", AppCfg.SUPPORT_EMAIL)
        assertEquals("[Kipimo help]", Support.subject(SupportKind.HELP)); assertEquals("[Kipimo feature]", Support.subject(SupportKind.FEATURE)); assertEquals("[Kipimo bug]", Support.subject(SupportKind.BUG))
        assertEquals("[Kipimo crash]", Support.subject(SupportKind.CRASH)); assertEquals("[Kipimo custom feature, private]", Support.subject(SupportKind.CUSTOM))
        assertEquals("[Calendar help]", Support.subject(SupportKind.HELP, "Calendar"))
        for (k in SupportKind.values()) assertTrue(Support.template(k).isNotEmpty())
        assertTrue(Support.template(SupportKind.CUSTOM).contains("How urgent"))
    }

    @Test fun mailtoEncodingSurvivesAccentsAmpersandsAndSwahili() {
        val text = "Café & crème = 100%?\nSwali: Tafadhali nisaidie — kipimo kimeacha kufanya kazi.\r\nline 3 #tag +plus"
        val url = Support.mailto(AppCfg.SUPPORT_EMAIL, "[Kipimo bug]", text)
        assertTrue(url.startsWith("mailto:reindev.official@gmail.com?subject=%5BKipimo%20bug%5D&body="))
        val body = url.substringAfter("&body="); assertFalse(body.contains(" ")); assertFalse(body.contains("&")); assertFalse(body.contains("\n")); assertFalse(body.contains("+")); assertTrue(body.contains("%0D%0A"))
        assertEquals(text.replace("\r\n", "\n"), Support.decode(body)); assertEquals("[Kipimo bug]", Support.decode(url.substringAfter("subject=").substringBefore("&body=")))
        assertEquals("%C3%A9", Support.encode("é")); assertEquals("%26", Support.encode("&")); assertEquals("Aa09-_.~", Support.encode("Aa09-_.~"))
    }

    @Test fun diagnosticsAreAllowListedAndNeverCarryPrivateData() {
        val secrets = listOf("Wanjiru Kamau", "Amoxicillin 500mg", "PIN 4821", "0712345678", "Kijabe Hospital", "period started", "pregnant 12 weeks", "62.3 mm", "diabetes note")
        // an attacker-style attempt: private text offered as a tool id, a reason code and an exception message
        val bad = Diag.failure(1, "Wanjiru Kamau", "PIN 4821", false); assertEquals(null, bad)
        assertEquals(null, Diag.failure(1, "pd", "Amoxicillin 500mg", false)); assertEquals(null, Diag.failure(1, "pd", "gate_dark", true))      // practice sessions are never recorded
        val ok = Diag.failure(5, "pd", "gate_dark", false)!!; assertEquals("pd", ok.tool)
        val crash = Diag.crash(9, IllegalStateException("Wanjiru Kamau took Amoxicillin 500mg, call 0712345678"))
        assertEquals("java.lang.IllegalStateException", crash.errorName)
        val entries = listOf(ok, Diag.failure(6, "cycle", "decrypt_failed", false)!!, crash)
        val text = Diag.lines(env, entries, true).joinToString("\n")
        for (s in secrets) assertFalse("leaked: $s", text.contains(s))
        assertTrue(text.contains("failure: pd: gate_dark")); assertTrue(text.contains("crash: java.lang.IllegalStateException")); assertTrue(text.contains("app_version=1.0.0")); assertTrue(text.contains("device_model=Pixel 8"))
        assertFalse(text.lowercase().contains("wanjiru")); assertFalse(Diag.lines(env, entries, false).joinToString("\n").contains("crash:"))
        val hostileEnv = Diag.Env("1.0.0 <script>", "e", "1", "Android", "Pixel \"8\"\nWanjiru Kamau\u0000", "1x1", "en", "system", false, false, true)
        val hostile = Diag.lines(hostileEnv, emptyList(), false).joinToString("\n"); assertFalse(hostile.contains("<")); assertFalse(hostile.contains("\"")); assertFalse(hostile.contains("\u0000")); assertTrue(hostile.lines().none { it.startsWith("Wanjiru") })
    }

    @Test fun ringBufferKeepsFiftyAndRoundTrips() {
        var list = emptyList<DiagEntry>()
        for (i in 1..80) list = Diag.push(list, Diag.failure(i.toLong(), "pd", "gate_dark", false)!!)
        assertEquals(50, list.size); assertEquals(31L, list.first().ts); assertEquals(80L, list.last().ts)
        val back = Diag.decodeAll(Diag.encodeAll(list)); assertEquals(50, back.size); assertEquals(list.map { it.ts }, back.map { it.ts }); assertEquals(emptyList<DiagEntry>(), Diag.decodeAll("garbage"))
        assertEquals(emptyList<String>().size, Diag.lines(env, emptyList(), false).count { it.startsWith("failure") })
    }

    @Test fun previewEqualsWhatIsSentAndToggleDefaultsOff() {
        val lines = Diag.lines(env, listOf(Diag.failure(5, "pd", "gate_dark", false)!!), false)
        val user = "The app is slow."
        assertEquals(user, Support.composeBody(user, false, lines))                       // off: nothing is added
        val on = Support.composeBody(user, true, lines); assertTrue(on.startsWith(user)); assertTrue(on.contains("failure: pd: gate_dark")); assertTrue(on.endsWith(Support.FULL_LOG_NOTE))
        val url = Support.mailto(AppCfg.SUPPORT_EMAIL, "[Kipimo bug]", on); assertEquals(on, Support.decode(url.substringAfter("&body=")))      // the preview is exactly the body
        val many = (1..300).map { "failure: pd: gate_dark_$it" }; val trimmed = Support.composeBody(user, true, many)
        assertTrue(Support.encode(trimmed).length <= Support.MAX_URL_BODY + 100); assertTrue(trimmed.contains("older lines left out")); assertTrue(trimmed.contains("gate_dark_1\n"))
    }

    @Test fun discreetModeStripsSensitiveWords() {
        for (k in SupportKind.values()) { assertTrue(Support.discreetSafe(Support.template(k))); assertTrue(Support.discreetSafe(Support.subject(k, "Calendar"))) }
        assertTrue(Support.discreetSafe(Diag.lines(env, listOf(Diag.failure(1, "cycle", "decrypt_failed", false)!!), false).joinToString("\n").replace("cycle", "x")))
        assertFalse(Support.discreetSafe("Your period is late"))
    }
}
