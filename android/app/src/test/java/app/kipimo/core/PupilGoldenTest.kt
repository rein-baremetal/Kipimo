package app.kipimo.core

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** The Kotlin pupil pipeline must reproduce the reference implementation (also matched by the C++ engine) on the same pixels and frame streams. */
class PupilGoldenTest {
    private fun cases(): JSONArray = JSONArray(javaClass.classLoader!!.getResourceAsStream("pupil_golden.json")!!.readBytes().toString(Charsets.UTF_8))
    private fun near(name: String, got: Double, want: Double) = assertTrue("$name: $got vs $want", abs(got - want) <= max(1e-7, 1e-5 * abs(want)))

    @Test fun segmentationMatchesReferenceOnImages() {
        val all = cases(); var n = 0
        for (i in 0 until all.length()) {
            val c = all.getJSONObject(i); if (c.getString("kind") != "segment") continue
            val w = c.getInt("w"); val h = c.getInt("h"); val a = c.getJSONArray("luma")
            val luma = IntArray(a.length()) { a.getInt(it) }
            val r = Pupil.segment(luma, w, h); val out = c.getJSONObject("out"); val name = c.getString("name"); n++
            assertEquals(name, out.getBoolean("ok"), r.ok)
            near("$name d", r.d, out.getDouble("d")); near("$name lum", r.lum, out.getDouble("lum")); near("$name contrast", r.contrast, out.getDouble("contrast"))
            if (!out.getBoolean("ok")) assertEquals(name, out.getString("why"), r.why)
        }
        assertEquals(5, n)
    }

    @Test fun timingMatchesReferenceOnFrameStreams() {
        val all = cases(); var n = 0; var valid = 0
        for (i in 0 until all.length()) {
            val c = all.getJSONObject(i); if (c.getString("kind") != "pupil") continue
            val fr = c.getJSONArray("frames"); val name = c.getString("name")
            val frames = List(fr.length()) { k -> val f = fr.getJSONArray(k); PF(f.getDouble(0), f.getDouble(1), f.getDouble(2), f.getInt(3) != 0) }
            val r = Pupil.analyse(frames, c.getDouble("tCmd"), c.getDouble("fpsT")); val out = c.getJSONObject("out"); n++
            assertEquals(name, out.getBoolean("valid"), r.valid); near("$name fps", r.fps, out.getDouble("fps"))
            if (out.getBoolean("valid")) {
                valid++
                near("$name latency", r.latency, out.getDouble("latency")); near("$name constr", r.constr, out.getDouble("constr")); near("$name base", r.base, out.getDouble("base"))
                near("$name sqi", r.sqi, out.getDouble("sqi")); near("$name unc", r.unc, out.getDouble("unc"))
            } else assertEquals(name, out.getString("why"), r.why)
        }
        assertEquals(8, n); assertEquals(5, valid)
    }

    @Test fun neverReportsAResponseWithoutAFlash() {
        val frames = List(120) { PF(it * 33.0, 40.0, 100.0, true) }       // a perfectly steady pupil and no brightness change
        val r = Pupil.analyse(frames, 2000.0, 30.0)
        assertTrue(!r.valid); assertEquals("flash not seen", r.why)
    }
}
