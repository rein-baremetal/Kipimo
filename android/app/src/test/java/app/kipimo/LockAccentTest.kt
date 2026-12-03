package app.kipimo

import app.kipimo.core.Accent
import app.kipimo.core.LockPolicy
import org.junit.Assert.*
import org.junit.Test

class LockAccentTest {
    @Test fun everyHueIsReadableInBothModes() {
        for (h in 0 until 360) {
            assertTrue("light $h", Accent.contrast(Accent.rgb(h, false), 0xFFFFFF) >= 4.5)
            assertTrue("dark $h", Accent.contrast(Accent.rgb(h, true), 0x000000) >= 4.5)
        }
    }
    @Test fun recoveryWordRules() {
        assertEquals(LockPolicy.normWord("  É Ca  Va "), LockPolicy.normWord("é ca va"))
        assertNotNull(LockPolicy.wordProblem("abc", null)); assertNotNull(LockPolicy.wordProblem("password", null)); assertNotNull(LockPolicy.wordProblem("aaaaaaa", null))
        assertNull(LockPolicy.wordProblem("mango river", "4827")); assertNotNull(LockPolicy.wordProblem("482761", "482761"))
    }
    @Test fun pinRules() {
        assertNotNull(LockPolicy.pinProblem("1234")); assertNotNull(LockPolicy.pinProblem("1111")); assertNotNull(LockPolicy.pinProblem("12")); assertNull(LockPolicy.pinProblem("4827"))
    }
    @Test fun lockoutAndTimeout() {
        assertEquals(0L, LockPolicy.delayFor(2)); assertEquals(30_000L, LockPolicy.delayFor(3)); assertEquals(3_600_000L, LockPolicy.delayFor(9))
        assertFalse(LockPolicy.mustLock(false, 99999, 0)); assertTrue(LockPolicy.mustLock(true, 0, 0)); assertFalse(LockPolicy.mustLock(true, 29_000, 30)); assertTrue(LockPolicy.mustLock(true, 30_000, 30))
    }
}
