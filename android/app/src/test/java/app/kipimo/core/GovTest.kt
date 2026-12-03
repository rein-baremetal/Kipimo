package app.kipimo.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Kotlin bundle manager must accept and reject exactly what the C++ one does, on the same signed fixtures. */
class GovTest {
    private fun res(n: String) = javaClass.classLoader!!.getResourceAsStream(n)!!.readBytes().toString(Charsets.UTF_8)
    private val defaults by lazy { res("clinic_defaults.json") }
    private val man by lazy { JSONObject(res("bundles/manifest.json")) }
    private fun b(n: String) = res("bundles/$n.json")
    private val today = 20000L
    private fun mgr() = Gov.ConfigManager(defaults, man.getString("k1"))

    @Test fun validBundleAppliesWithRealDiff() {
        val m = mgr(); val a = m.preview(b("v1_valid"), today)
        assertTrue(a.accepted && a.signatureOk && !a.expired); assertTrue(a.ignoredFitted.isEmpty())
        assertEquals(9.0, a.cfg.get("pd.plane_offset"), 0.0); assertEquals("clinic-approved", a.cfg.status("pd.plane_offset")); assertEquals(1.012, a.cfg.get("pd.fit_a"), 0.0)
        assertTrue(a.diff.any { it.key == "pd.plane_offset" && it.old == "10" && it.new == "9" && it.newStatus == "clinic-approved" })
        assertEquals(0L, m.version); assertEquals(null, m.apply(b("v1_valid"), today, "admin")); assertEquals(1L, m.version); assertTrue(m.signed); assertEquals(1, m.audit.size)
    }

    @Test fun untrustedBundlesNeverCarryPrivilegedItems() {
        for (n in listOf("v1_tampered", "v3_wrong_key", "v4_expired", "v1_unsigned_privileged")) {
            val m = mgr(); val a = m.preview(b(n), today)
            assertTrue(n, a.accepted); assertTrue(n, !(a.signatureOk && !a.expired)); assertTrue(n, a.notice.isNotEmpty())
            assertEquals(1.0, a.cfg.get("pd.fit_a"), 0.0); assertEquals("placeholder", a.cfg.status("pd.fit_a")); assertEquals(10.0, a.cfg.get("pd.plane_offset"), 0.0)
            m.apply(b(n), today, "admin"); assertTrue(!m.signed); assertTrue(m.unsignedBanner)
        }
        val m = mgr(); val a = m.preview(b("v1_unsigned_privileged"), today)
        assertEquals(2, a.ignoredFitted.size); assertEquals(13.0, a.cfg.get("cycle.luteal"), 0.0); assertTrue(a.tools["pd"]!!.enabled)
        m.apply(b("v1_unsigned_privileged"), today, "admin"); assertTrue(m.toolEnabled("pd"))
    }

    @Test fun noDowngradeRotationAndRollback() {
        val m = mgr(); assertEquals(null, m.apply(b("v2_valid_log"), today, "admin"))
        assertTrue(m.preview(b("v1_valid"), today).downgrade); assertTrue(m.apply(b("v2_valid_log"), today, "admin") != null)
        val r = mgr(); assertEquals(null, r.apply(b("v5_rotate"), today, "admin")); assertEquals(man.getString("k2"), r.trustedKey)
        assertTrue(r.preview(b("v6_signed_by_new_key"), today).signatureOk); assertEquals(15.0, r.preview(b("v6_signed_by_new_key"), today).cfg.get("cycle.luteal"), 0.0)
        assertTrue(!r.preview(b("v7_signed_by_old_key_after_rotation"), today).signatureOk)
        val rb = mgr(); rb.apply(b("v1_valid"), today, "a"); rb.apply(b("v2_valid_log"), today, "a"); assertEquals(null, rb.rollback(today, "admin")); assertEquals(1L, rb.version)
        assertEquals("rollback_config", rb.audit.last().action); assertTrue(rb.rollback(today, "admin") != null)
    }

    @Test fun killSwitchAndProtectedFeatures() {
        val m = mgr(); assertEquals(null, m.apply(b("v8_killswitch"), today, "admin"))
        assertTrue(!m.toolEnabled("pd")); assertTrue(m.toolEnabled("cycle")); assertTrue(m.toolEnabled("fit"))
        for (id in listOf("emergency", "danger_signs", "disclaimers", "about", "backup", "delete_data", "support")) assertTrue(id, m.toolEnabled(id))
        assertTrue(m.toolMessage("pd", "en").startsWith("Temporarily unavailable. Please update the app or try again later.")); assertTrue(m.toolMessage("pd", "sw").contains("Sasisho linakuja."))
        val g = mgr(); g.apply(b("v9_minapp"), today, "admin"); assertTrue(!g.toolEnabled("fit", "1.0.0")); assertTrue(g.toolEnabled("fit", "2.0.0"))
    }

    @Test fun invalidInputNeverAppliesOrCrashes() {
        val m = mgr()
        for (n in listOf("bad_range", "bad_status", "v2_forged_log")) assertTrue(n, !m.preview(b(n), today).accepted)
        for (s in listOf("", "{", "[]", "{\"format\":\"x\"}")) assertTrue(!m.preview(s, today).accepted)
        val t = b("v1_valid").toCharArray(); t[t.size / 2] = if (t[t.size / 2] == 'a') 'b' else 'a'; assertTrue(!m.preview(String(t), today).let { it.accepted && it.signatureOk })
        assertEquals(0L, m.version)
    }

    @Test fun changeLogChainAndDisclaimers() {
        val log = Gov.logFrom(org.json.JSONArray(res("changelog.json")))
        assertTrue(Gov.verifyChain(log).ok)
        for (i in log.indices) { val del = log.toMutableList(); del.removeAt(i); val r = Gov.verifyChain(del); if (i + 1 < log.size) assertFalse(r.ok) else assertEquals(Gov.verifyChain(log).head != r.head, true) }
        val edited = log.toMutableList(); edited[2] = Gov.LogEntry(log[2].seq, log[2].item, log[2].old, log[2].new, log[2].stOld, log[2].stNew, log[2].proposedBy, log[2].approvedBy, log[2].date, log[2].reason + "x", log[2].studyId, log[2].configVersion, log[2].prev, log[2].hash)
        assertEquals(2, Gov.verifyChain(edited).badIndex)
        val S = JSONObject(res("clinical_strings.json")); val texts = HashMap<String, String>()
        for (k in S.getJSONObject("disclaimers").keys()) { val d = S.getJSONObject("disclaimers").getJSONObject(k); texts[k] = d.getString("en"); for (l in listOf("sw", "fr", "pt", "hi")) texts[k + "_" + l] = d.getString(l) }
        assertTrue(Gov.unapprovedDisclaimers(texts, log).isEmpty()); texts["pd"] = texts["pd"] + " Really."; assertEquals(listOf("pd"), Gov.unapprovedDisclaimers(texts, log))
        assertEquals("Not proven yet. Please consult your nearest medical facility.", S.getJSONObject("disclaimers").getJSONObject("pd").getString("en"))
        assertEquals("Estimate only. Not a contraceptive and not a diagnosis. Please consult your nearest medical facility.", S.getJSONObject("disclaimers").getJSONObject("cycle").getString("en"))
        assertEquals("Makadirio tu. Si njia ya kuzuia mimba wala utambuzi. Tafadhali wasiliana na kituo cha afya kilicho karibu nawe.", S.getJSONObject("disclaimers").getJSONObject("cycle").getString("sw"))
    }

    @Test fun wordingLintAndSwahiliKeys() {
        val S = JSONObject(res("clinical_strings.json")); val banned = (0 until S.getJSONArray("banned").length()).map { S.getJSONArray("banned").getString(it) }
        val strings = S.getJSONObject("strings"); var n = 0
        for (k in strings.keys()) { assertTrue(k, Gov.bannedHits(k, banned).isEmpty()); assertTrue(k, Gov.bannedHits(strings.getString(k), banned).isEmpty()); assertTrue(k, strings.getString(k).isNotEmpty()); n++ }
        assertTrue(n > 60); assertEquals("needs native-speaker and clinician review", S.getJSONObject("meta").getString("sw_review"))
        for (bad in listOf("These are SAFE DAYS", "Low chance today", "Guaranteed", "You can't get pregnant now", "You are pregnant", "Clinically proven", "Certified", "Medical grade", "accurate to 0.1 mm", "This PD is validated")) assertTrue(bad, Gov.bannedHits(bad, banned).isNotEmpty())
        assertTrue(Gov.bannedHits("A high chance of getting pregnant", banned).isNotEmpty()); assertTrue(Gov.bannedHits("Prototype. Not clinically validated.", banned).isEmpty()); assertTrue(Gov.bannedHits("Validated for clinics", banned).isNotEmpty())
        val req = S.getJSONObject("required"); val sw = HashMap<String, String>()
        for (k in req.keys()) sw[k] = req.getJSONObject(k).getString("sw"); for (k in S.getJSONObject("disclaimers").keys()) sw["disclaimer_$k"] = S.getJSONObject("disclaimers").getJSONObject(k).getString("sw")
        assertTrue(Gov.packComplete(Gov.LangPack("sw", "Kiswahili", "needs review", "", sw))); assertTrue(!Gov.packSelectable(Gov.LangPack("sw", "Kiswahili", "needs review", "", sw)))
        assertTrue(Gov.packSelectable(Gov.LangPack("sw", "Kiswahili", "reviewed", "Named reviewer", sw))); assertTrue(!Gov.packSelectable(Gov.LangPack("xx", "Empty", "reviewed", "R", emptyMap())))
    }
}
