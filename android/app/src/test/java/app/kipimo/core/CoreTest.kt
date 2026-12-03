package app.kipimo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class CoreTest {
    private fun ok(s: String): List<Dose> { val r = RxParser.parse(s); assertTrue("$s -> $r", r is Rx.Ok); return (r as Rx.Ok).doses }

    @Test fun parsesCommonPrescriptions() {
        assertEquals(listOf("08:00", "14:00", "20:00"), ok("1×3").map { it.t })
        assertEquals(1, ok("2x1").size); assertEquals(2.0, ok("2x1")[0].u, 0.0)
        assertEquals(listOf("08:00", "20:00"), ok("1-0-1").map { it.t })
        assertEquals(2, ok("BD").size); assertEquals(3, ok("tds").size); assertEquals(4, ok("QID").size)
        assertEquals(listOf("21:00"), ok("nocte").map { it.t })
        assertEquals(0.5, ok("½ BD")[0].u, 0.0)
    }

    @Test fun rejectsBadPrescriptions() {
        assertTrue(RxParser.parse("") is Rx.Empty)
        assertTrue(RxParser.parse("1x9") is Rx.Err)
        assertTrue(RxParser.parse("0-0-0") is Rx.Err)
        assertTrue(RxParser.parse("take some") is Rx.Err)
        assertTrue(RxParser.parse("0x3") is Rx.Err)
    }

    @Test fun verdictsFollowTheCutoffs() {
        assertEquals("ok", app.kipimo.measure.Verdict.crt(2.0).first); assertEquals("warn", app.kipimo.measure.Verdict.crt(2.1).first); assertEquals("bad", app.kipimo.measure.Verdict.crt(3.1).first)
        assertEquals("bad", app.kipimo.measure.Verdict.rr(50, 50, true, false).first)      // at the cut-off counts as fast, like WHO IMCI
        assertEquals("ok", app.kipimo.measure.Verdict.rr(49, 50, true, false).first)
        assertEquals("info", app.kipimo.measure.Verdict.rr(60, 40, false, false).first)    // not under 5: recorded only
        assertEquals("info", app.kipimo.measure.Verdict.rr(60, 40, true, true).first)      // rehearsal: no verdict
        assertEquals("ok", app.kipimo.measure.Verdict.gait(44).first); assertEquals("bad", app.kipimo.measure.Verdict.gait(60).first)
    }

    @Test fun courseDaysAndRollOver() {
        val now = Calendar.getInstance().also { it.set(2026, Calendar.NOVEMBER, 21, 10, 0, 0) }.timeInMillis
        val prev = now - DAY_MS
        val med = Med(1, 1, "Amox", "1x1", listOf(Dose("08:00", 1.0)), 5, 1, dayStart(prev))
        assertEquals(2, medDay(med, now)); assertTrue(medActive(med, now)); assertTrue(!medActive(med, now + 5 * DAY_MS))
        val d = AppData.fresh().copy(meds = listOf(med), taken = mapOf("1|08:00" to true), takenDay = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(prev)))
        val r = rollDay(d, now)
        assertTrue(r.taken.isEmpty())
        assertEquals(1, r.dlog[dayStart(prev)]!!["1|08:00"])
        assertEquals(r, rollDay(r, now))                       // idempotent for the same day
    }

    @Test fun agreementStatistics() {
        val a = agreement(listOf(2.2 to 2.0, 1.8 to 2.0, 2.4 to 2.0, 1.6 to 2.0))
        assertEquals(4, a.n); assertEquals(0.0, a.bias, 1e-9); assertEquals(0.3, a.mae, 1e-9)
        assertTrue(a.lo < 0 && a.hi > 0)
    }

    @Test fun biquadAndPeak() {
        val fs = 50.0; val x = DoubleArray(500) { Math.sin(2 * Math.PI * 5.0 * it / fs) }
        val pk = Dsp.peak(x, fs, 3.0, 12.0, 0.05)
        assertEquals(5.0, pk.f, 0.1); assertTrue(pk.share > 0.5)
        val low = Dsp.bandpass(DoubleArray(500) { Math.sin(2 * Math.PI * 0.05 * it / fs) }, fs, 1.5, 14.0)
        assertTrue(Dsp.rms(low) < 0.05)                      // a very slow drift is rejected
    }

    @Test fun spectrumFindsAMosquitoTone() {
        val sr = 48000; val n = 4096; val f = 480.0
        val sig = FloatArray(n) { (0.1 * Math.sin(2 * Math.PI * f * it / sr)).toFloat() }
        val spec = Dsp.spectrumDb(sig, n)
        val hit = Dsp.mzPeak(spec, sr.toDouble() / n, null)
        assertTrue(hit != null); assertEquals(f, hit!!.f, 12.0)
    }
}
