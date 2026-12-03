package app.kipimo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferralTest {
    private val now = 1_800_000_000_000L
    private fun data(vararg r: Reading): AppData = AppData.fresh().let { it.copy(readings = r.toList(), prefs = it.prefs.copy(fac = Facility("Test Clinic", "0700000000"))) }

    @Test fun listsLatestPerTestAndFlagsConcern() {
        val d = data(
            Reading(1, 1, "rr", "40", "/min", "ok", "Not fast", now - 3 * DAY_MS),
            Reading(2, 1, "rr", "58", "/min", "bad", "Fast breathing", now - 3_600_000L, sym = listOf("Fever", "Cough")),
            Reading(3, 1, "crt", "2.0", "s", "ok", "Normal", now - 2 * DAY_MS))
        val t = Referral.build(d, 1, Referral.Opts("Fast breathing for 2 days", "Nurse A"), { it }, now)
        val s = t.joinToString("\n")
        assertEquals("Kipimo referral note", t[0])
        assertTrue(s.contains("Reason for referral: Fast breathing for 2 days")); assertTrue(s.contains("Prepared by: Nurse A")); assertTrue(s.contains("Clinic: Test Clinic, 0700000000"))
        assertTrue(s.contains("58 /min, Fast breathing")); assertFalse(s.contains("40 /min"))          // only the latest rr
        assertTrue(s.contains("Flagged readings: 1")); assertTrue(s.contains("Symptoms reported: Fever, Cough"))
        assertTrue(s.contains("not a diagnosis"))
        assertTrue(t.indexOf(t.first { it.startsWith("- ") }) < t.indexOfFirst { it.contains("Normal") })   // flagged one first
    }

    @Test fun emptyAndOldReadings() {
        val d = data(Reading(1, 1, "rr", "40", "/min", "ok", "Not fast", now - 40 * DAY_MS), Reading(2, 1, "crt", "", "", "fail", "No reading", now - DAY_MS))
        val s = Referral.text(d, 1, Referral.Opts(), { it }, now)
        assertTrue(s.contains("No screening readings in the last days.")); assertFalse(s.contains("Reason for referral"))
    }

    @Test fun translatorIsApplied() {
        val d = data(Reading(1, 1, "rr", "40", "/min", "ok", "Not fast", now - DAY_MS))
        val s = Referral.text(d, 1, Referral.Opts(), { if (it == "Kipimo referral note") "Note de référence Kipimo" else it }, now)
        assertTrue(s.startsWith("Note de référence Kipimo"))
    }
}
