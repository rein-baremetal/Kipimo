package app.kipimo.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** The Kotlin engines must reproduce the C++ engines (which are tested against simulators and golden values) on the same inputs. */
class HealthGoldenTest {
    private fun res(n: String) = javaClass.classLoader!!.getResourceAsStream(n)!!.readBytes().toString(Charsets.UTF_8)
    private val cfg by lazy { ClinicCfg.defaults(res("clinic_defaults.json")) }
    private fun cases() = JSONArray(res("health_golden.json"))
    private fun near(name: String, got: Double, want: Double) = assertTrue("$name: $got vs $want", abs(got - want) <= max(1e-6, 1e-6 * abs(want)))
    private fun longs(a: JSONArray) = (0 until a.length()).map { a.getLong(it) }

    @Test fun datesMatchKnownValues() {
        assertEquals(0L, Civil.toDays(1970, 1, 1)); assertEquals(11017L, Civil.toDays(2000, 3, 1)); assertEquals(19782L, Civil.toDays(2024, 2, 29))
        assertEquals(2L, Civil.toDays(2024, 3, 1) - Civil.toDays(2024, 2, 28)); assertEquals(1L, Civil.toDays(2100, 3, 1) - Civil.toDays(2100, 2, 28)); assertEquals(1L, Civil.toDays(2027, 1, 1) - Civil.toDays(2026, 12, 31))
        for (d in -800000L..800000L step 997L) { val (y, m, dd) = Civil.fromDays(d); assertEquals(d, Civil.toDays(y, m, dd)) }
        assertEquals(4, Civil.weekday(0)); assertEquals(6, Civil.weekday(Civil.toDays(2026, 11, 21)))
    }

    @Test fun configLoadsAndFallsBackSafely() {
        val d = res("clinic_defaults.json")
        assertTrue(ClinicCfg.load(d, d).notice.isEmpty())
        for (bad in listOf("", "{", "[]", "{\"config_version\":\"1\"}", "{\"config_version\":\"1\",\"items\":{\"nope\":{\"value\":1,\"status\":\"placeholder\"}}}",
            "{\"config_version\":\"1\",\"items\":{\"cycle.luteal\":{\"value\":99,\"status\":\"placeholder\"}}}", "{\"config_version\":\"1\",\"items\":{\"cycle.luteal\":{\"value\":14,\"status\":\"validated\"}}}")) {
            val c = ClinicCfg.load(d, bad); assertTrue(bad, c.notice.isNotEmpty()); assertEquals(14.0, c.get("cycle.luteal"), 0.0)
        }
        assertTrue(cfg.items.all { it.status in ClinicCfg.STATUSES && it.source.isNotEmpty() })
        assertTrue(cfg.registerCsv().lines().size == cfg.items.size + 1)
    }

    @Test fun cycleAndPregnancyMatchTheCppEngine() {
        val all = cases(); var nc = 0; var np = 0
        for (i in 0 until all.length()) {
            val c = all.getJSONObject(i); val kind = c.getString("kind"); val name = c.getString("name"); val o = c.getJSONObject("out"); val inp = c.getJSONObject("in")
            if (kind == "cycle") {
                nc++
                val bbt = inp.getJSONArray("bbt"); val temps = (0 until bbt.length()).map { Temp(bbt.getJSONArray(it).getLong(0), bbt.getJSONArray(it).getDouble(1)) }
                val r = Cycle.predict(CycleIn(longs(inp.getJSONArray("starts")), inp.getLong("today"), longs(inp.getJSONArray("lh")), longs(inp.getJSONArray("egg")), temps, inp.getInt("ctx"), inp.getInt("max_bleed"), inp.getBoolean("heavy"), inp.getBoolean("pain")), cfg)
                assertEquals(name, o.getString("status"), r.status); assertEquals(name, o.getString("reason"), r.reason); assertEquals(name, o.getString("confidence"), r.confidence)
                assertEquals(name, o.getInt("n_cycles"), r.nCycles); near("$name median", r.median, o.getDouble("median")); near("$name sd", r.sd, o.getDouble("sd"))
                assertEquals(name, o.getBoolean("has_next"), r.hasNext); assertEquals(name, o.getBoolean("has_ov"), r.hasOv); assertEquals(name, o.getBoolean("has_fw"), r.hasFw)
                if (r.hasNext) { assertEquals(name, o.getLong("next_lo"), r.nextLo); assertEquals(name, o.getLong("next_hi"), r.nextHi); assertEquals(name, o.getLong("next_c"), r.nextC) }
                if (r.hasFw) { assertEquals(name, o.getLong("ov_lo"), r.ovLo); assertEquals(name, o.getLong("ov_hi"), r.ovHi); assertEquals(name, o.getLong("fw_lo"), r.fwLo); assertEquals(name, o.getLong("fw_hi"), r.fwHi) }
                assertEquals(name, o.getBoolean("late"), r.late); assertEquals(name, o.getBoolean("ov_confirmed"), r.ovConfirmed); if (r.ovConfirmed) assertEquals(name, o.getLong("ov_day"), r.ovDay)
                near("$name luteal", r.lutealUsed, o.getDouble("luteal")); assertEquals(name, o.getString("luteal_source"), r.lutealSource)
                assertEquals(name, o.getBoolean("lh_sign"), r.lhSign); assertEquals(name, o.getBoolean("mucus"), r.mucusSign)
                val fl = o.getJSONArray("flags"); assertEquals(name, (0 until fl.length()).map { fl.getString(it) }, r.flags.toList()); near("$name completeness", r.completeness, o.getDouble("completeness"))
            } else if (kind == "preg") {
                np++
                val r = Preg.calc(PregIn(inp.getLong("today"), lmp = inp.getLong("lmp")), cfg)
                assertEquals(name, o.getLong("due"), r.due); assertEquals(name, o.getInt("weeks"), r.weeks); assertEquals(name, o.getInt("days"), r.days); assertEquals(name, o.getInt("month"), r.month)
                assertEquals(name, o.getInt("tri"), r.trimester); assertEquals(name, o.getInt("anc"), r.nextAncWeek); assertEquals(name, o.getString("method"), r.method)
            }
        }
        assertTrue(nc >= 15); assertEquals(1, np)
    }

    @Test fun pregnancyEdgesAndDangerSigns() {
        val lmp = Civil.toDays(2026, 1, 5)
        for ((ga, tri, mo) in listOf(Triple(97, 1, 4), Triple(98, 2, 4), Triple(195, 2, 7), Triple(196, 3, 7), Triple(0, 1, 1), Triple(30, 1, 1), Triple(31, 1, 2), Triple(279, 3, 10))) { val r = Preg.calc(PregIn(lmp + ga, lmp = lmp), cfg); assertEquals(tri, r.trimester); assertEquals(mo, r.month) }
        assertEquals(4, Preg.calc(PregIn(lmp + 105, lmp = lmp), cfg).month)                                 // 15 weeks is month 4
        assertTrue(Preg.calc(PregIn(lmp + 80, lmp = lmp, scanDay = lmp + 70, scanGaDays = 78), cfg).redated)     // 8 days apart at 10 weeks: use the scan
        assertEquals("lmp", Preg.calc(PregIn(lmp + 80, lmp = lmp, scanDay = lmp + 70, scanGaDays = 74), cfg).method)
        assertTrue(!Preg.calc(PregIn(lmp - 1, lmp = lmp), cfg).valid); assertTrue(!Preg.calc(PregIn(lmp + 400, lmp = lmp), cfg).valid)
        val danger = cfg.list("preg.danger_signs")
        assertTrue(Preg.dangerAny(listOf("bleeding"), danger)); assertTrue(Preg.dangerAny(listOf("baby_moving_less"), danger)); assertTrue(!Preg.dangerAny(emptyList(), danger)); assertTrue(!Preg.dangerAny(listOf("tired"), danger))
        assertTrue(Preg.dangerAny(listOf("foul_discharge"), cfg.list("post.danger_signs"))); assertTrue(!Preg.dangerAny(listOf("foul_discharge"), danger))
    }

    @Test fun antiMisuseChecks() {
        val today = Civil.toDays(2026, 11, 21)
        assertEquals("future_ignored", Cycle.checkEntry(today + 1, today, today, emptyList(), cfg)); assertEquals("backdated_flag", Cycle.checkEntry(today - 70, today, today, emptyList(), cfg))
        assertEquals("clock_backwards", Cycle.checkEntry(today - 5, today - 3, today, emptyList(), cfg)); assertEquals("duplicate", Cycle.checkEntry(today - 5, today, today, listOf(today - 5), cfg))
        assertTrue(Cycle.tempPlausible(36.5, cfg)); assertTrue(!Cycle.tempPlausible(42.0, cfg)); assertTrue(!Cycle.tempPlausible(30.0, cfg))
    }

    @Test fun pdEngineMatchesTheCppEngine() {
        val all = cases(); var n = 0
        for (i in 0 until all.length()) {
            val c = all.getJSONObject(i); if (c.getString("kind") != "pd") continue
            val name = c.getString("name"); val inp = c.getJSONObject("in"); val o = c.getJSONObject("out"); n++
            val rows = inp.getJSONArray("frames"); val gates = inp.optInt("gates", 0)
            val frames = (0 until rows.length()).map { k -> val r = rows.getJSONArray(k); Pd.Frame.fromRow(DoubleArray(25) { r.getDouble(it) }, gates) }
            val cam = Pd.Cam(inp.getDouble("fx"), inp.getDouble("fx"), 960.0, 540.0, inp.getDouble("k1"), 0.0, "intrinsics", true, 0.003, false, false, "front|1920x1080|1.0|0", "front|1920x1080|1.0|0")
            val r = Pd.measure(cfg, cam, frames, Pd.Opts(inp.getString("mode")))
            assertEquals(name, o.getBoolean("ok"), r.ok); assertEquals(name, o.getString("code"), r.code)
            if (r.ok) {
                near("$name far", Math.round(r.farPd * 10) / 10.0, o.getDouble("far_pd")); near("$name near", Math.round(r.nearPd * 10) / 10.0, o.getDouble("near_pd"))
                near("$name right", Math.round(r.right * 10) / 10.0, o.getDouble("right")); near("$name left", Math.round(r.left * 10) / 10.0, o.getDouble("left"))
                near("$name unc", Math.round(r.unc * 100) / 100.0, o.getDouble("uncertainty")); near("$name sqi", Math.round(r.sqi * 1000) / 1000.0, o.getDouble("sqi")); assertEquals(name, o.getString("text"), r.text)
                assertEquals(name, o.getBoolean("estimate"), r.estimate); near("$name conv", Math.round(r.convCorr * 100) / 100.0, o.getDouble("convergence_correction"))
            } else assertEquals(name, 0.0, r.farPd, 0.0)
        }
        assertEquals(5, n)
    }

    @Test fun guideAndSeal() {
        val g = Pd.Guide(300.0, 450.0)
        g.update(0.0, false, 0.0); assertEquals("Distance not reliable. Show the card clearly.", g.text()); g.update(100.0, true, 280.0); assertEquals("Too close. Move back about 5 cm.", g.text())
        g.update(300.0, true, 445.0); g.update(1000.0, true, 446.0); assertTrue(!g.locked); g.update(1900.0, true, 447.0); assertTrue(g.locked)
        g.update(2000.0, true, 455.0); assertEquals(Pd.Guide.State.GOOD, g.state); assertTrue(g.locked); g.update(2100.0, true, 462.0); assertEquals(Pd.Guide.State.TOO_FAR, g.state); assertTrue(!g.locked)
        val key = ByteArray(32) { it.toByte() }; val rec = mapOf("tool" to "pd", "source" to "live", "far_pd" to "62.000"); val s = Pd.seal(rec, key)
        assertTrue(Pd.sealOk(rec, s, key)); assertTrue(!Pd.sealOk(rec + ("source" to "demo"), s, key)); assertTrue(!Pd.sealOk(rec + ("far_pd" to "62.001"), s, key)); assertTrue(!Pd.sealOk(rec, s, ByteArray(32)))
        assertEquals(64, s.length); assertEquals(s, Pd.seal(rec, key))
    }
}
