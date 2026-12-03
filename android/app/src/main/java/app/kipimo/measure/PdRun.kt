package app.kipimo.measure

import androidx.camera.view.PreviewView
import app.kipimo.core.*
import app.kipimo.data.Clinic
import app.kipimo.data.DiagStore
import app.kipimo.sensors.Obs
import app.kipimo.sensors.PdCapture
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pupillary distance run: find the face and card, hold the distance, then three trials with a pause and re-fixation between them.
 * Any lighting gate or a distance outside the window pauses the run and throws away the trial in progress.
 */
class PdRun(private val cap: PdCapture, private val useCard: Boolean, private val practice: Boolean, private val ageYears: Double, private val tier: String, private val device: String) :
    Run(listOf(Stage("Find your face and the card", 0.0), Stage("Measuring", 0.0))) {
    val preview: PreviewView get() = cap.preview
    @Volatile var overlay: Obs? = null
    @Volatile var guideText = ""
    @Volatile var distanceMm = 0.0

    private val cfg = Clinic.cfg
    private val trials = cfg.get("pd.trials").toInt()
    private val guide = Pd.Guide(cfg.get("pd.dist_min"), cfg.get("pd.dist_max"))
    private val all = ArrayList<Pd.Frame>(); private val buf = ArrayList<Obs>()
    private var k = 0; private var trialStart = -1.0; private var restUntil = 0.0; private var goodSince = -1.0; private var lastT = 0.0; private var started = false; private var lastHud = 0.0
    private var res: Pd.Result? = null
    init { hudBig = "…"; hudSmall = "find the card" }

    private fun toFrame(o: Obs, trial: Int) = Pd.Frame(o.t, Pd.P2(o.eyeR[0], o.eyeR[1]), Pd.P2(o.eyeL[0], o.eyeL[1]), o.irisR, o.irisL, o.arc.coerceIn(0.0, 1.0), (o.card ?: emptyList()).map { Pd.P2(it[0], it[1]) }.let { if (it.size == 4) it else List(4) { Pd.P2(0.0, 0.0) } },
        o.card != null, o.cardConf, o.light, o.sharp, o.motion, o.screen, trial, o.gates, o.eyesOk)

    override fun tick(now: Double) {
        if (!started) { started = true; goodSince = -1.0 }
        val o = cap.latest ?: return; val cam = cap.cam ?: return
        overlay = o
        if (o.t == lastT) return; lastT = o.t
        val c = cfg
        // distance from the same engine the measurement uses
        val frame = toFrame(o, 0)
        val card = if (useCard && o.card != null) o.card!!.map { Pd.undistort(cam, Pd.P2(it[0], it[1])) } else null
        val pdPx = Math.hypot(o.eyeL[0] - o.eyeR[0], o.eyeL[1] - o.eyeR[1])
        val d = Pd.fuseDistance(c, cam, card, (o.irisR + o.irisL) / 2, pdPx, 0.0)
        val de = d.mm + (if (useCard) c.get("pd.plane_offset") else 0.0)
        distanceMm = if (d.ok) de else 0.0
        guide.update(now, d.ok && o.eyesOk, de); guideText = guide.text()
        sqi = o.light
        // lighting gates: pause, show the fix, resume only after the light has been good for the configured time
        if (o.gates != 0) { gate = true; msg = Pd.gateText(o.gates); goodSince = -1.0 }
        else { if (goodSince < 0) goodSince = now; if (now - goodSince < c.get("pd.light_good_ms")) { gate = true; msg = "Hold still. Checking the light." } else { gate = guide.state != Pd.Guide.State.GOOD; msg = if (gate) guideText else "" } }
        val paused = gate
        if (now - lastHud > 250 && o.eyesOk && o.card != null && frame.cardOk) {
            lastHud = now
            val lm = 0.5 * (Math.hypot(o.card!![1][0] - o.card!![0][0], o.card!![1][1] - o.card!![0][1]) + Math.hypot(o.card!![2][0] - o.card!![3][0], o.card!![2][1] - o.card!![3][1]))
            if (lm > 4) { hudBig = String.format(java.util.Locale.US, "%.1f", pdPx * (Pd.CARD_W / lm)); hudSmall = "mm so far" }
        } else if (!useCard && o.eyesOk && now - lastHud > 250) { lastHud = now; hudBig = "…"; hudSmall = "estimate mode" }
        if (practice) sub = "Practice: nothing is saved"
        when {
            now < restUntil -> { sub = "Look away, then back at the dot"; value = 0.0 }
            trialStart < 0 -> { sub = if (k == 0) "Hold the phone at arm's length" else "Trial ${k + 1} of $trials"; if (!paused && guide.locked) { trialStart = now; buf.clear() } }
            else -> {
                if (paused) { trialStart = -1.0; buf.clear(); sub = "Paused. The trial restarts" }
                else {
                    buf.add(o); sub = "Trial ${k + 1} of $trials. Look at the dot"
                    val need = (c.get("pd.min_trial_s") + 0.6) * 1000
                    if (now - trialStart >= need) {
                        for (x in buf) all.add(toFrame(x, k)); buf.clear(); k++; trialStart = -1.0; restUntil = now + 1200
                        if (k >= trials) finish()
                    }
                }
            }
        }
        prog = min(1.0, (k + (if (trialStart >= 0) min(1.0, (now - trialStart) / ((c.get("pd.min_trial_s") + 0.6) * 1000)) else 0.0)) / trials)
        si = if (k == 0 && trialStart < 0) 0 else 1; stT = 0.0
    }

    private fun finish() {
        val cam = cap.cam ?: run { failed = Pd.refusalText("no_focal"); return }
        val r = Pd.measure(cfg, cam, all, Pd.Opts(if (useCard) "card" else "estimate", "live", practice, ageYears, false))
        res = r; finalSqi = r.sqi
        if (r.ok) done = true else { failed = r.text; DiagStore.failure("pd", r.code, practice) }
    }

    override fun finalize(): Result {
        val r = res!!; val cam = cap.cam!!
        val rot = cfg.get("pd.eyeball_r"); val dn = cfg.get("fit.near_dist")
        val readingPd = r.farPd - 2 * rot * Math.sin(Math.atan((r.farPd / 2) / (dn + rot)))
        fun f1(v: Double) = String.format(java.util.Locale.US, "%.1f", v)
        val rows = listOf("Far (distance) PD" to "${f1(r.farPd)} mm ± ${f1(r.unc)}", "Near (reading) PD" to "${f1(readingPd)} mm (model-derived)", "Right" to "${f1(r.right)} mm", "Left" to "${f1(r.left)} mm",
            "Quality" to "${(r.sqi * 100).roundToInt()}%", "Lighting" to "${(r.light * 100).roundToInt()}%", "Scale from" to r.scaleSource, "Distance" to "${r.distanceMm.roundToInt()} mm, ${r.distanceKind.lowercase()}",
            "Convergence correction" to "${f1(r.convCorr)} mm (model-derived)") + (if (r.flags.isNotEmpty()) listOf("Notes" to r.flags.joinToString(", ")) else emptyList())
        val res = Result(f1(r.farPd), "mm", "info", r.text,
            "Screening aid. It does not diagnose. PD is mainly useful for glasses, optical and VR fitting. A larger pupil on one side, or an abnormal reaction, belongs in the Pupil light reflex reading, not PD." + (if (r.estimate) " This is an estimate: no card was used, so the uncertainty is wider." else ""), rows)
        if (!practice) {
            val rec = HashMap(Pd.buildRecord(r, cam, cfg, device, System.currentTimeMillis(), tier)); val key = Integrity.key
            if (key != null) { rec["seal"] = Pd.seal(rec, key); res.meta = rec }
        }
        res.practice = practice
        return res
    }
    override fun close() { cap.stop() }
    @Suppress("unused") private fun unusedMax() = max(0, 0)
}
