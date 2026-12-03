package app.kipimo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdCalTest {
    private val mode = "front|1920x1080|1.0|0"
    private fun cardPx(f: Double, d: Double, k1: Double = 0.0, rn: Double = 0.0) = f * Pd.CARD_W / d * (1 + k1 * rn * rn)

    @Test fun recoversFocalLengthAndMatchesTheBackend() {
        val s = ArrayList<PdCal.Sample>()
        for (d in PdCal.TARGETS_MM) for (rn in listOf(0.0, 0.15, 0.3)) s.add(PdCal.Sample(d, cardPx(1500.0, d, 0.05, rn), Pd.CARD_W, rn))
        val p = PdCal.calibrate("Pixel-test", mode, s, 0.02, 20000, 90)
        assertTrue(Math.abs(p.fPx - 1500) / 1500 < 0.01); assertTrue(Math.abs(p.k1 - 0.05) < 0.03); assertTrue(p.resid < 0.01); assertFalse(p.lowAccuracy)
    }

    @Test fun validityExpiryAndModeChange() {
        val p = PdCal.fit("x", mode, PdCal.TARGETS_MM.map { Triple(it, cardPx(1500.0, it), 0.0) }, 20000)
        assertTrue(PdCal.usable(p, mode, 20050)); assertFalse(PdCal.usable(p, mode, 20100)); assertFalse(PdCal.usable(p, "front|1280x720|1.0|0", 20010)); assertFalse(PdCal.usable(null, mode, 1))
    }

    @Test fun tapeMistakesAreFlaggedNotHidden() {
        val noisy = PdCal.fit("x", mode, PdCal.TARGETS_MM.mapIndexed { i, d -> Triple(d, cardPx(1500.0, d) * (if (i % 2 == 0) 1.08 else 0.93), 0.0) }, 1)
        assertTrue(noisy.lowAccuracy); assertFalse(PdCal.usable(noisy, mode, 1))
        assertTrue(PdCal.calibrate("x", mode, emptyList(), 0.02, 1, 90).lowAccuracy)
    }

    @Test fun storedTextRoundTripsAndRejectsJunk() {
        val p = PdCal.fit("Pixel; 8", mode, PdCal.TARGETS_MM.map { Triple(it, cardPx(1500.0, it), 12.0) }, 20000)
        val q = PdCal.decode(PdCal.encode(p))!!
        assertEquals(p.modeSig, q.modeSig); assertEquals(p.day, q.day); assertTrue(Math.abs(p.fPx - q.fPx) < 1e-9)
        assertEquals(null, PdCal.decode("")); assertEquals(null, PdCal.decode("a;b;c")); assertEquals(null, PdCal.decode("x;m;NaN;0;0;false;1;90"))
    }
}
