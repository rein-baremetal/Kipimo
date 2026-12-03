package app.kipimo.core

import app.kipimo.data.Codec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCycleTest {
    private val d = AppData.fresh().let { it.copy(readings = listOf(Reading(1, 1, "rr", "40", "/min", "ok", "Not fast", 1_800_000_000_000L))) }
    private val cyc = "{\"v\":1,\"people\":{\"1\":{\"ctx\":0}}}"

    @Test fun cycleDataTravelsOnlyInTheFullBackup() {
        val full = Codec.parseBackup(Codec.backup(d, cycle = cyc))
        assertEquals(cyc, full.cycle); assertEquals(1, full.readings.size)
        assertEquals(null, Codec.parseBackup(Codec.backup(d)).cycle)                            // older or cycle-free backups still open
        assertEquals(null, Codec.parseBackup(Codec.backup(d, who = 1, cycle = cyc)).cycle)      // a transfer to someone else never carries it
        assertFalse(Codec.backup(d, hide = true, cycle = cyc).contains("cycle"))                // nor does a research export
    }
}
