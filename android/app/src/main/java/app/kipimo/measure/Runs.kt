package app.kipimo.measure

import app.kipimo.core.Dsp
import app.kipimo.core.PF
import app.kipimo.core.Pupil
import app.kipimo.core.Tool
import app.kipimo.core.Tier
import app.kipimo.sensors.CamFrame
import app.kipimo.sensors.CamSource
import app.kipimo.sensors.ImuSource
import app.kipimo.sensors.MicSource
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class Stage(val t: String, val ms: Double)
class Result(val big: String, val unit: String, val lvl: String, val lab: String, val note: String, val rows: List<Pair<String, String>>, val commit: (() -> Unit)? = null) { var q: Int? = null; var meta: Map<String, String>? = null; var practice = false }

class RunOpts(val u5: Boolean, val age: Int, val fast: Boolean, val best: Double?, val low: Boolean)

/** Verdict rules, kept pure so they can be unit tested. */
object Verdict {
    fun crt(v: Double): Pair<String, String> = Pair(if (v <= 2) "ok" else if (v <= 3) "warn" else "bad", if (v <= 2) "Normal" else if (v <= 3) "Borderline" else "Prolonged")
    fun rr(rate: Int, cut: Int, u5: Boolean, fast: Boolean): Pair<String, String> = if (fast || !u5) Pair("info", "Recorded") else if (rate >= cut) Pair("bad", "Fast breathing") else Pair("ok", "Not fast")
    fun gait(sc: Int): Pair<String, String> = Pair(if (sc < 45) "ok" else if (sc < 60) "warn" else "bad", if (sc < 45) "Steady" else if (sc < 60) "Some sway" else "Raised sway")
    fun blow(pct: Int, hasBest: Boolean): Pair<String, String> = Pair(if (pct >= 80) "ok" else if (pct >= 70) "warn" else "bad",
        if (!hasBest) "Saved as your best" else if (pct >= 80) "Near your best" else if (pct >= 70) "Below your best" else "Well below your best")
}

abstract class Run(val stages: List<Stage>) {
    var si = 0
    var stT = 0.0
    var prog = 0.0
    var sqi = 0.0
    var gate = false
    var msg = ""
    var value = 0.0           // waveform sample, -1..1
    var value2 = 0.0          // second axis for the sway dot
    var hudBig = "…"
    var hudSmall = ""
    var sub = ""
    var done = false
    var failed: String? = null
    var finalSqi = 0.0
    var flash = false         // true for a moment when the stimulus fires, so the screen can mirror it
    abstract fun tick(now: Double)
    abstract fun finalize(): Result
    open fun close() {}
    val totalMs: Double get() = stages.sumOf { it.ms }
}

private fun fmt1(d: Double) = String.format(java.util.Locale.US, "%.1f", d)
private fun fmt2(d: Double) = String.format(java.util.Locale.US, "%.2f", d)
private fun fmt3(d: Double) = String.format(java.util.Locale.US, "%.3f", d)

// ---------------------------------------------------------------- windowed motion runs
class WinCfg<E>(
    val title: String, val firstMs: Double, val judge: Double, val reset: Double,
    val analyse: (ImuSource.Snap) -> E, val sqiOf: (E) -> Double, val validOf: (E) -> Boolean,
    val gateMsg: (E) -> String, val failMsg: (E) -> String,
    val display: (Run, ImuSource) -> Unit, val hud: (Run, E, Double) -> Unit,
    val finalizeFn: (E, Double) -> Result,
)

class WindowRun<E>(private val imu: ImuSource, private val W: Double, private val cfg: WinCfg<E>) : Run(listOf(Stage(cfg.title, W))) {
    private var t0 = 0.0; private var next = 0.0; private var resets = 0; private var gated = 0.0; private var started = false; private var noteUntil = 0.0
    var est: E? = null
    private var out: E? = null
    init { hudBig = "…"; hudSmall = "settling" }

    override fun tick(now: Double) {
        if (!started) { started = true; t0 = now; next = now + cfg.firstMs; imu.clear() }
        val el = now - t0
        stT = min(W, el); prog = min(1.0, el / W)
        sub = if (now < noteUntil) "Restarted the count" else "${max(0, Math.ceil((W - el) / 1000).toInt())} s left"
        cfg.display(this, imu)
        if (now >= next && el < W) {
            next = now + 1000
            val e = cfg.analyse(imu.snapshot()); est = e; sqi = cfg.sqiOf(e); cfg.hud(this, e, el)
            gate = el >= cfg.judge && sqi < .6
            msg = if (gate) cfg.gateMsg(e) else ""
            if (gate) {
                gated += 1000
                if (gated >= cfg.reset) {
                    imu.clear(); t0 = now; next = now + cfg.firstMs; resets++; gated = 0.0; noteUntil = now + 3000; gate = false
                    if (resets >= 3) failed = cfg.failMsg(e)
                }
            } else gated = 0.0
        }
        if (el >= W && !done && failed == null) {
            val e = cfg.analyse(imu.snapshot()); finalSqi = cfg.sqiOf(e)
            if (finalSqi < .6 || !cfg.validOf(e)) failed = cfg.failMsg(e) else { out = e; done = true }
        }
    }
    override fun finalize(): Result = cfg.finalizeFn(out!!, W)
    override fun close() { imu.stop() }
}

object Runs {
    fun rr(imu: ImuSource, tool: Tool, tier: Tier, o: RunOpts): Run {
        val W = if (o.fast) 20000.0 else 60000.0
        var proj: Dsp.BpStream? = null; var ix = 0; var mu = DoubleArray(3); var sc = .01; var lastD = 0.0
        return WindowRun(imu, W, WinCfg<Dsp.RR>(
            "Counting breaths", 4000.0, 12000.0, 4000.0,
            analyse = { s -> Dsp.analyseRR(s.ts, s.ax, s.ay, s.az, if (s.gyro) s.gx else null, if (s.gyro) s.gy else null, if (s.gyro) s.gz else null, tier.acc.toDouble(), tier.unc) },
            sqiOf = { it.sqi }, validOf = { it.rate >= 8 && it.rate <= 100 },
            gateMsg = { e -> if (e.why == "short") "Collecting signal" else if (e.ampQ < .4) "No breathing motion seen. Rest the phone flat on the chest" else tool.fix },
            failMsg = { e -> "The breathing pattern was not clear for a full count (signal quality ${(e.sqi * 100).roundToInt()}%)" },
            display = { run, im ->
                val e = (run as WindowRun<*>).est as Dsp.RR?
                if (e?.axis != null) {
                    val sn = im.snapshot()
                    if (proj == null) { proj = Dsp.BpStream(max(20.0, if (e.hz > 0) e.hz else 50.0), .1, 1.5); ix = sn.ts.size - 1; mu = doubleArrayOf(sn.ax[ix], sn.ay[ix], sn.az[ix]) }
                    if (ix > sn.ts.size) ix = sn.ts.size
                    while (ix < sn.ts.size) {
                        val a = doubleArrayOf(sn.ax[ix], sn.ay[ix], sn.az[ix])
                        for (i in 0..2) mu[i] += (a[i] - mu[i]) * .01
                        val y = proj!!.step((a[0] - mu[0]) * e.axis[0] + (a[1] - mu[1]) * e.axis[1] + (a[2] - mu[2]) * e.axis[2])
                        sc += (abs(y) - sc) * .002; lastD = y; ix++
                    }
                    run.value = Dsp.clamp(lastD / (3.2 * max(sc, 1e-4)), -1.0, 1.0)
                } else run.value = 0.0
            },
            hud = { run, e, el -> if (el > 8000 && e.rate > 0) { run.hudBig = e.rate.roundToInt().toString(); run.hudSmall = "/min so far" } else { run.hudBig = "…"; run.hudSmall = "settling" } },
            finalizeFn = { e, wm ->
                val rate = e.rate.roundToInt(); val cut = o.age; val u = e.unc
                val near = o.u5 && abs(rate - cut) <= e.unc
                val v = Verdict.rr(rate, cut, o.u5, o.fast)
                val note = (if (o.fast) "Short test window, so this is a rehearsal and no verdict is given. The WHO method counts for a full minute. " else if (o.u5) "The WHO IMCI cut-off for this age is $cut a minute or more. " else "These cut-offs are made for children under 5, so no verdict is given for this person. ") +
                    (if (near && !o.fast) "The result is within the measurement uncertainty of the cut-off, so count again. " else "") + "Count again if the child was crying or moving."
                Result(rate.toString(), "/min", v.first, v.second, note, listOf(
                    "Counted over" to "${(wm / 1000).roundToInt()} s", "Cut-off used" to (if (o.u5) "$cut a minute" else "None"), "Uncertainty" to "± ${fmt1(u)} /min",
                    "Method" to "Chest motion, ${e.from}", "Agreement" to "spectrum ${fmt1(e.rate)}, autocorrelation ${fmt1(e.ac)}, peaks ${fmt1(e.peaks)}",
                    "Sensor rate" to "${e.hz.roundToInt()} Hz" + (if (imu.hasGyro) " with gyro" else "")))
            }))
    }

    fun tremor(imu: ImuSource, tool: Tool, tier: Tier, o: RunOpts): Run {
        val W = if (o.fast) 5000.0 else 8000.0
        var ix = 0; var em = 0.0; var sc = .05
        return WindowRun(imu, W, WinCfg<Dsp.Tremor>(
            "Recording", 2500.0, 3500.0, 3500.0,
            analyse = { s -> Dsp.analyseTremor(s.ts, s.ax, s.ay, s.az, tier.acc.toDouble(), tier.unc) },
            sqiOf = { it.sqi }, validOf = { it.sqi >= .6 },
            gateMsg = { e -> if (e.hz > 0 && e.hz < 25) "This phone senses motion too slowly for tremor" else "Rest the forearm and keep the phone on the hand" },
            failMsg = { "The recording was too unsteady or too slow to read a tremor" },
            display = { run, im ->
                val sn = im.snapshot()
                if (ix > sn.ts.size) ix = sn.ts.size
                while (ix < sn.ts.size) { val m = Math.sqrt(sn.ax[ix] * sn.ax[ix] + sn.ay[ix] * sn.ay[ix] + sn.az[ix] * sn.az[ix]); em += (m - em) * .15; val y = m - em; sc += (abs(y) - sc) * .01; run.value = Dsp.clamp(y / (4 * max(sc, .01)), -1.0, 1.0); ix++ }
            },
            hud = { run, e, _ -> if (e.f > 0) { run.hudBig = if (e.present) fmt1(e.f) else "–"; run.hudSmall = if (e.present) "Hz so far" else "no shake yet" } else { run.hudBig = "…"; run.hudSmall = "settling" } },
            finalizeFn = { e, _ ->
                if (e.present) Result(fmt1(e.f), "Hz", "info", "Recorded", "Frequency and size are worth tracking over weeks. They cannot say what causes a tremor.",
                    listOf("Size (RMS)" to "${fmt3(e.rmsG)} g", "Peak share" to "${(e.share * 100).roundToInt()}% of band power", "Sensor rate" to "${e.hz.roundToInt()} Hz", "Uncertainty" to "± ${fmt2(e.unc)} Hz"))
                else Result("–", "", "info", "No tremor seen", "The motion was below what this phone can sense, so no frequency is reported. This is not proof that there is no tremor.",
                    listOf("Size (RMS)" to "${String.format(java.util.Locale.US, "%.4f", e.rmsG)} g", "Sensor rate" to "${e.hz.roundToInt()} Hz"))
            }))
    }

    fun gait(imu: ImuSource, tool: Tool, tier: Tier, o: RunOpts): Run {
        val W = if (o.fast) 6000.0 else 10000.0
        var ix = 0; var bas: Dsp.Basis? = null; val em = doubleArrayOf(0.0, 0.0)
        return WindowRun(imu, W, WinCfg<Dsp.Sway>(
            "Standing still", 2500.0, 3500.0, 4000.0,
            analyse = { s -> Dsp.analyseSway(s.ts, s.ax, s.ay, s.az, tier.acc.toDouble()) },
            sqiOf = { it.sqi }, validOf = { it.sqi >= .6 },
            gateMsg = { e -> if (e.rms > .8) "Too much movement. Stand still with feet together" else "Keep the phone snug in the pocket or belt" },
            failMsg = { "There was too much movement or the phone kept shifting" },
            display = { run, im ->
                val sn = im.snapshot()
                if (bas == null && sn.ts.size > 25) bas = Dsp.horizBasis(doubleArrayOf(Dsp.mean(sn.ax), Dsp.mean(sn.ay), Dsp.mean(sn.az)))
                val b = bas
                if (b != null) {
                    if (ix > sn.ts.size) ix = sn.ts.size
                    while (ix < sn.ts.size) {
                        val x = sn.ax[ix] * b.e1[0] + sn.ay[ix] * b.e1[1] + sn.az[ix] * b.e1[2]; val y = sn.ax[ix] * b.e2[0] + sn.ay[ix] * b.e2[1] + sn.az[ix] * b.e2[2]
                        em[0] += (x - em[0]) * .04; em[1] += (y - em[1]) * .04
                        run.value = Dsp.clamp((x - em[0]) / .5, -1.0, 1.0) * .8; run.value2 = Dsp.clamp((y - em[1]) / .5, -1.0, 1.0) * .8; ix++
                    }
                }
            },
            hud = { run, _, el -> run.hudBig = max(0, Math.ceil((W - el) / 1000).toInt()).toString(); run.hudSmall = "s left" },
            finalizeFn = { e, _ ->
                val v = Verdict.gait(e.score)
                Result(e.score.toString(), "/100", v.first, v.second, "Lower is steadier. The scale is a placeholder until it is checked against a balance test. Test again on a firm floor, shoes off.",
                    listOf("Horizontal sway (RMS)" to "${fmt3(e.rms)} m/s²", "Main sway rate" to "${fmt2(e.f)} Hz", "Sensor rate" to "${e.hz.roundToInt()} Hz"))
            }))
    }

    // ---------------------------------------------------------------- audio runs
    private class AudioCfg(val title: String, val W: Double, val disp: (Double) -> Double, val hud: (List<Dsp.Env>, Floor, Double) -> Pair<String, String>,
                           val finish: (List<Dsp.Env>, Floor, Double) -> Any, val finalizeFn: (Any) -> Result)
    private class Floor(val lin: Double, val db: Double)
    private class Fail(val why: String)

    private class AudioRun(private val mic: MicSource, private val cfg: AudioCfg) : Run(listOf(Stage("Checking the room", 1500.0), Stage(cfg.title, cfg.W))) {
        private var t0 = 0.0; private var t1 = 0.0; private var floor: Floor? = null; private var noisyFor = 0.0; private var started = false
        private var out: Any? = null
        init { hudBig = "…"; hudSmall = "checking room" }
        override fun tick(now: Double) {
            if (!started) { started = true; t0 = now }
            val e1 = mic.last(); value = if (e1 != null) cfg.disp(e1.v) else 0.0
            if (si == 0) {
                val w = mic.slice(t0); val st = Dsp.envStats(w); val q = Dsp.floorQuality(st.floorDb)
                sqi = q; stT = now - t0; prog = min(1.0, (now - t0) / (cfg.W + 1500)) * .25; sub = "Stay quiet for a moment"
                if (now - t0 >= 1500) {
                    if (q >= .6) { floor = Floor(max(.0008, Dsp.median(w.map { it.v })), st.floorDb); si = 1; t1 = now; gate = false; msg = "" }
                    else { gate = true; msg = "The room is too noisy. Move somewhere quieter"; noisyFor += 16; t0 = now - 1000; if (noisyFor > 9000) failed = "The room stayed too noisy for a clean recording" }
                }
            } else {
                val el = now - t1; val w = mic.slice(t1); val f = floor!!
                stT = el; prog = .25 + .75 * min(1.0, el / cfg.W); sub = "${max(0, Math.ceil((cfg.W - el) / 1000).toInt())} s left"
                sqi = min(Dsp.floorQuality(f.db), 1 - Dsp.clamp((mic.clipShare(t1) - .02) / .1, 0.0, 1.0)); gate = false
                val h = cfg.hud(w, f, el); hudBig = h.first; hudSmall = h.second
                if (el >= cfg.W && !done && failed == null) {
                    val r = cfg.finish(w, f, mic.clipShare(t1)); finalSqi = sqi
                    if (r is Fail) failed = r.why else { out = r; done = true }
                }
            }
        }
        override fun finalize(): Result = cfg.finalizeFn(out!!)
        override fun close() { mic.stop() }
    }

    private class CoughOut(val list: List<Dsp.Cough>, val floorDb: Double, val clip: Double)
    fun cough(mic: MicSource): Run = AudioRun(mic, AudioCfg("Listening", 6000.0, { Math.min(1.0, it / .25) },
        { w, f, _ -> Pair(Dsp.detectCoughs(w, f.lin).size.toString(), "coughs") },
        { w, f, clip -> CoughOut(Dsp.detectCoughs(w, f.lin), f.db, clip) },
        { any ->
            val r = any as CoughOut; val n = r.list.size; val len = if (n > 0) Dsp.mean(r.list.map { it.len }) / 1000 else 0.0
            Result(n.toString(), if (n == 1) "cough" else "coughs", "info", if (n > 0) "Recorded" else "None heard",
                if (n > 0) "Counts and timing are kept for a clinician. The app does not name a disease from a cough." else "No cough was heard in 6 seconds. Try again and cough 3 times, with a pause between.",
                listOf("Average length" to (if (n > 0) fmt2(len) + " s" else "–"), "Room noise" to "${r.floorDb.roundToInt()} dBFS",
                    "Mic level" to (if (r.clip > .02) "Clipping, hold the phone further away" else "Good, no clipping"), "Mic sample rate" to "${mic.sr / 1000} kHz, on-device only"))
        }))

    private class BlowOut(val b: Dsp.Blow, val floorDb: Double, val clip: Double)
    fun blow(mic: MicSource, best: Double?, onBest: (Double) -> Unit): Run = AudioRun(mic, AudioCfg("Blow now", 5000.0, { Dsp.clamp(it * 3 - .9, -1.0, 1.0) },
        { w, f, _ -> val b = Dsp.blowIndex(w, f.lin); Pair((Dsp.clamp(b.dur / 2.5, 0.0, 1.0) * 100).roundToInt().toString(), "% of effort window") },
        { w, f, clip -> val b = Dsp.blowIndex(w, f.lin); if (b.pk < max(.03, f.lin * 5)) Fail("No blow was heard. Hold the phone 5 cm from your lips and blow once, hard and long") else BlowOut(b, f.db, clip) },
        { any ->
            val r = any as BlowOut; val idx = r.b.area
            var pct = if (best != null && best > 0) (idx / best * 100).roundToInt() else 100
            val nb = best == null || idx > best
            if (pct > 100) pct = 100
            val v = Verdict.blow(pct, best != null)
            Result(pct.toString(), "% of best", v.first, v.second,
                if (best != null) "A phone mic cannot measure litres. This compares with your own best blow, so it shows change over time." else "This first blow becomes this person’s best. Later blows are compared with it. A phone mic cannot measure litres.",
                listOf("Effort index" to fmt2(idx), "Blow length" to "${fmt1(r.b.dur)} s", "Mic level" to (if (r.clip > .05) "Clipping, hold it a little further away" else "Good"), "Room noise" to "${r.floorDb.roundToInt()} dBFS"),
                commit = { if (nb) onBest(idx) })
        }))


    // ---------------------------------------------------------------- pupil light reflex
    private class PupilRun(private val cam: CamSource, private val fpsT: Double) :
        Run(listOf(Stage("Find the eye", 4000.0), Stage("Hold still", 1500.0), Stage("Watching", 2300.0))) {
        private var t0 = 0.0; private var t1 = 0.0; private var tFlash = 0.0; private var tCmd = 0.0
        private var started = false; private var restarts = 0; private var lastGood = 0.0; private var base = 1.0
        private var res: Pupil.Result? = null
        init { hudBig = "…"; hudSmall = "find the eye" }

        private fun stable(w: List<PF>): Boolean {
            val ok = w.filter { it.ok }
            if (w.size < 8 || ok.size < w.size * .8) return false
            val d = ok.map { it.d }.toDoubleArray(); val m = Dsp.mean(d)
            return m > 0 && Dsp.std(d) / m < .06
        }

        override fun tick(now: Double) {
            if (!started) { started = true; t0 = now }
            if (!cam.info.torch) { failed = "This phone has no torch to use as the flash"; return }
            val fr = cam.pupilFrames()
            val recent = fr.filter { it.t >= now - 1100 }
            val okShare = if (recent.isEmpty()) 0.0 else recent.count { it.ok }.toDouble() / recent.size
            sqi = Dsp.clamp(okShare, 0.0, 1.0)
            flash = si == 2 && now - tFlash < 160
            when (si) {
                0 -> {
                    stT = now - t0; prog = min(1.0, stT / 8000) * .3; sub = "Hold the phone about 15 cm from the eye"
                    val last = recent.lastOrNull()
                    value = if (last != null && last.ok) .5 else 0.0
                    if (stable(recent)) { si = 1; t1 = now; gate = false; msg = ""; cam.lock() }
                    else { gate = fr.size > 10; msg = "Find the pupil: a clear dark circle in the middle. Use some light on the face"; if (now - t0 > 15000) failed = Pupil.explain("pupil not visible before the flash") }
                }
                1 -> {
                    stT = now - t1; prog = .3 + .4 * min(1.0, stT / 1500); sub = "Keep still and look straight ahead"
                    val last = recent.lastOrNull(); if (last != null && last.ok) base = Dsp.median(recent.filter { it.ok }.map { it.d }); value = .5
                    hudBig = "…"; hudSmall = "baseline"
                    if (!stable(recent)) { restarts++; si = 0; t0 = now; if (restarts >= 3) failed = Pupil.explain("eye moved before the flash"); return }
                    if (stT >= 1500) { tCmd = cam.flash(); tFlash = now; si = 2 }
                }
                else -> {
                    stT = now - tFlash; prog = .7 + .3 * min(1.0, stT / 2300); sub = "Watching the pupil"
                    val last = fr.lastOrNull(); if (last != null && last.ok && base > 0) { value = Dsp.clamp(.5 * last.d / base, .1, .75); hudBig = (100 * last.d / base).roundToInt().toString(); hudSmall = "% of resting size" }
                    if (stT >= 2300 && !done && failed == null) {
                        val r = Pupil.analyse(cam.pupilFrames(), tCmd, fpsT); res = r; finalSqi = r.sqi
                        if (r.valid) done = true else failed = Pupil.explain(r.why)
                    }
                }
            }
        }

        override fun finalize(): Result {
            val r = res!!; val ms = r.latency.roundToInt(); val slow = r.latency > 300
            return Result(ms.toString(), "ms", if (slow) "warn" else "info", if (slow) "Slow response" else "Response seen",
                "Latency here is the time from the flash to a sustained 4% drop in pupil size, read from phone video. A response being seen does not rule out an eye or head injury, and a slow one is not a diagnosis. The 300 ms line is a placeholder with no clinical source yet.",
                listOf("Constriction" to "${(r.constr * 100).roundToInt()}% of resting size", "Definition" to "Flash to a 4% drop", "Uncertainty" to "± ${r.unc.roundToInt()} ms", "Frame rate" to "${r.fps.roundToInt()} fps measured",
                    "Resting size" to "${r.base.roundToInt()} px", "Exposure lock" to (if (cam.info.ae) "Locked" else "Not available")))
        }
        override fun close() { cam.stop() }
    }
    fun pupil(cam: CamSource, fpsT: Int): Run = PupilRun(cam, fpsT.toDouble())

    // ---------------------------------------------------------------- capillary refill
    private fun isFinger(f: CamFrame) = f.r > 70 && f.r > 1.35 * f.g && f.clip < .25

    private class CrtRun(private val cam: CamSource, private val tool: Tool, private val tier: Tier, private val fps: Int) :
        Run(listOf(Stage("Rest your fingertip on the camera, lightly", 2500.0), Stage("Press firmly", 3000.0), Stage("Release now", 6000.0))) {
        private var base = 0.0; private var t0 = 0.0; private var tPress = 0.0; private var dev = 0.0; private var tCue = 0.0; private var tOn = 0.0; private var hi = 0.0
        private var lowRun = 0; private var lowT = 0.0; private var stab = 1.0; private var offT = 0.0; private var onset = false; private var started = false
        private var restarts = 0; private var lastT = 0.0; private var lastSi = -1
        private val sm = ArrayList<Double>()
        private var crt = 0.0; private var fpsMeas = 0.0; private var unc = 0.0
        init { hudBig = "…"; hudSmall = "rest lightly" }

        private fun resetRun(why: String, now: Double) { si = 0; stT = 0.0; t0 = now; sm.clear(); onset = false; stab = 1.0; sub = why; restarts++; if (restarts >= 3) failed = "The fingertip kept lifting or moving, so the timing could not be trusted" }
        private fun uncert(): Double { val tm = Dsp.timing(cam.last(40).map { it.t }.toDoubleArray(), fps.toDouble()); val dt = if (tm.hz > 0) 1000 / tm.hz else 70.0; return (2 * dt / 1000 + .1) * tier.unc }

        override fun tick(now: Double) {
            val fr = cam.frames()
            if (!started) { started = true; t0 = now; lastT = fr.lastOrNull()?.t ?: now }
            val recent = fr.filter { it.t >= now - 1000 }
            val cov = if (recent.isNotEmpty()) recent.count { isFinger(it) }.toDouble() / recent.size else 0.0
            val tm = Dsp.timing(fr.takeLast(45).map { it.t }.toDoubleArray(), fps.toDouble())
            val clipQ = if (recent.isNotEmpty()) Dsp.clamp(1 - (Dsp.mean(recent.map { it.clip }) - .05) / .25, 0.0, 1.0) else 0.0
            sqi = Dsp.clamp(cov * (.3 * clipQ + .25 * tm.jq + .3 * stab + .15 * tm.rq) * (if (cam.info.torch) 1.0 else .5) * (if (cam.info.ae) 1.0 else .95), 0.0, 1.0)
            gate = false; msg = ""
            if (!cam.info.torch) { gate = true; msg = "The torch could not be switched on" }
            else if (cov < .7 && fr.size > 5) { gate = true; msg = "Cover the camera and flash fully with the fingertip" }
            else if (sqi < .6 && si == 0 && now - t0 > 1500) { gate = true; msg = "Hold still. " + tool.fix }

            var i = fr.indexOfFirst { it.t > lastT }
            if (i < 0) i = fr.size
            while (i < fr.size) {
                val f = fr[i]; lastT = f.t
                val on = isFinger(f)
                sm.add(f.r); if (sm.size > 3) sm.removeAt(0)
                val rs = Dsp.mean(sm)
                if (si == 0) {
                    if (!on) t0 = f.t
                    else {
                        val win = fr.subList(max(0, i - 30), i + 1).map { it.r }.toDoubleArray()
                        val cv = Dsp.std(win) / max(1.0, Dsp.mean(win)); stab = Dsp.clamp(1 - (cv - .02) / .06, 0.0, 1.0)
                        value = Dsp.clamp((f.r - Dsp.mean(win)) / (.1 * max(1.0, Dsp.mean(win))) * .7, -1.0, 1.0)
                        if (f.t - t0 >= 2500 && cv < .04 && win.size >= 20) { base = Dsp.mean(win); si = 1; tPress = f.t }
                    }
                } else if (si == 1) {
                    value = Dsp.clamp((rs / base - 1) / .12 * .7, -1.0, 1.0); val el = f.t - tPress
                    if (el >= 3000) {
                        val last = fr.subList(max(0, i - 12), i + 1).map { it.r }
                        dev = Dsp.mean(last) / base - 1
                        if (abs(dev) >= .03) { si = 2; tCue = f.t; hi = f.t; onset = false; lowRun = 0 }
                        else if (el > 9000) failed = "No change in the signal was seen when pressing. Press until the fingertip goes pale"
                        else { gate = true; msg = "Press a little harder, until the tip goes pale" }
                    }
                } else {
                    value = Dsp.clamp((rs / base - 1) / .12 * .7, -1.0, 1.0)
                    if (!on) { if (offT == 0.0) offT = f.t; if (f.t - offT > 1500) { offT = 0.0; resetRun("Fingertip lifted. Starting again", f.t); lastT = f.t; break } } else offT = 0.0
                    val u = (rs / base - 1) / dev
                    if (!onset) {
                        if (u >= .95) hi = f.t
                        if (u < .85 && f.t - hi < 1500) { onset = true; tOn = hi } else if (f.t - tCue > 9000) failed = "The release was not seen in the signal"
                    } else {
                        if (u <= .1) {
                            lowRun++; if (lowRun == 1) lowT = f.t
                            if (lowRun >= 2 && !done) { crt = (lowT - tOn) / 1000; fpsMeas = tm.hz; unc = uncert(); finalSqi = sqi; done = true }
                        } else lowRun = 0
                        if (f.t - tOn > 8000 && !done) failed = "The signal did not come back within 8 seconds"
                    }
                }
                i++
            }
            stT = if (si == 0) max(0.0, now - t0) else if (si == 1) now - tPress else now - tCue
            prog = if (si == 0) min(1.0, stT / 2500) * .3 else if (si == 1) .3 + .4 * min(1.0, stT / 3000) else .7 + .3 * min(1.0, stT / 3000)
            if (si == 0) { hudBig = "…"; hudSmall = "rest lightly" } else if (si == 1) { hudBig = max(0, Math.ceil((3000 - stT) / 1000).toInt()).toString(); hudSmall = "s to release" }
            else { hudBig = if (onset && fr.isNotEmpty()) fmt1((fr.last().t - tOn) / 1000) else "0.0"; hudSmall = "s since release" }
            if (sub.isEmpty() || si != lastSi) { sub = if (si == 0) "Taking a baseline" else if (si == 1) "Keep pressing" else "Let go and keep the tip on the camera"; lastSi = si }
            if (si == 1 && !cam.info.ae && !lockedOnce) { cam.lock(); lockedOnce = true }
        }
        private var lockedOnce = false

        override fun finalize(): Result {
            val v = crt; val u = unc
            val near = abs(v - 2) <= u || abs(v - 3) <= u
            val c = Verdict.crt(v)
            return Result(fmt1(v), "s", c.first, c.second,
                "Two seconds or less is normal. Cold hands and dim rooms make it longer, so re-test somewhere warm before acting." + (if (near) " The result is within the measurement uncertainty of a cut-off, so test again." else ""),
                listOf("Method" to "Signal back to 90% of the pre-press level", "Uncertainty" to "± ${fmt2(u)} s", "Press depth" to "${fmt1(abs(dev * 100))}% change",
                    "Frame rate" to "${fpsMeas.roundToInt()} fps measured", "Exposure lock" to (if (cam.info.ae) "Locked" else "Not available")))
        }
        override fun close() { cam.stop() }
    }
    fun crt(cam: CamSource, tool: Tool, tier: Tier, fps: Int): Run = CrtRun(cam, tool, tier, fps)
}
