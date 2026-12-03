package app.kipimo.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** Runs the same recordings that the C++ engine and the prototype's JavaScript were checked against. All three must agree. */
class GoldenTest {
    private fun cases(): JSONArray = JSONArray(javaClass.classLoader!!.getResourceAsStream("golden.json")!!.readBytes().toString(Charsets.UTF_8))
    private fun arr(a: JSONArray): DoubleArray = DoubleArray(a.length()) { a.getDouble(it) }
    private fun near(name: String, got: Double, want: Double) = assertTrue("$name: $got vs $want", abs(got - want) <= max(1e-7, 1e-5 * abs(want)))

    @Test fun matchesPrototypeOnEveryCase() {
        val all = cases(); var n = 0
        for (i in 0 until all.length()) {
            val c = all.getJSONObject(i); val kind = c.getString("kind"); val name = c.getString("name"); val out = c.getJSONObject("out"); n++
            val tier = Tools.tier(if (c.has("tier")) c.getString("tier") else "entry")
            when (kind) {
                "rr", "tremor", "sway" -> {
                    val inp = c.getJSONObject("in")
                    val ts = arr(inp.getJSONArray("ts")); val ax = arr(inp.getJSONArray("ax")); val ay = arr(inp.getJSONArray("ay")); val az = arr(inp.getJSONArray("az"))
                    when (kind) {
                        "rr" -> {
                            val g = c.getBoolean("gyro")
                            val r = Dsp.analyseRR(ts, ax, ay, az, if (g) arr(inp.getJSONArray("gx")) else null, if (g) arr(inp.getJSONArray("gy")) else null, if (g) arr(inp.getJSONArray("gz")) else null, tier.acc.toDouble(), tier.unc)
                            near("$name rate", r.rate, out.getDouble("rate")); near("$name unc", r.unc, out.getDouble("unc")); near("$name sqi", r.sqi, out.getDouble("sqi"))
                        }
                        "tremor" -> {
                            val r = Dsp.analyseTremor(ts, ax, ay, az, tier.acc.toDouble(), tier.unc)
                            near("$name f", r.f, out.getDouble("f")); near("$name rms", r.rmsG, out.getDouble("rmsG")); near("$name sqi", r.sqi, out.getDouble("sqi")); assertEquals(name, out.getBoolean("present"), r.present)
                        }
                        else -> {
                            val r = Dsp.analyseSway(ts, ax, ay, az, tier.acc.toDouble())
                            near("$name rms", r.rms, out.getDouble("rms")); near("$name sqi", r.sqi, out.getDouble("sqi")); assertEquals(name, out.getInt("score"), r.score)
                        }
                    }
                }
                else -> {
                    val e = c.getJSONArray("env"); val env = List(e.length()) { k -> Dsp.Env(e.getJSONArray(k).getDouble(0), e.getJSONArray(k).getDouble(1)) }
                    if (kind == "cough") {
                        val cs = Dsp.detectCoughs(env, c.getDouble("floor")); assertEquals(name, out.getInt("n"), cs.size)
                        val lens = out.getJSONArray("lens"); for (k in cs.indices) near("$name len", cs[k].len, lens.getDouble(k))
                    } else {
                        val b = Dsp.blowIndex(env, c.getDouble("floor")); near("$name area", b.area, out.getDouble("area")); near("$name peak", b.pk, out.getDouble("pk")); near("$name dur", b.dur, out.getDouble("dur"))
                    }
                }
            }
        }
        assertEquals(11, n)
    }
}
