package app.kipimo.core

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/** Port of backend/src/pd.hpp: pupillary distance and the shared distance engine. When in doubt it returns NO number and a reason. */
object Pd {
    const val CARD_W = 85.60; const val CARD_H = 53.98
    private fun rad(d: Double) = d * Math.PI / 180.0
    private fun deg(r: Double) = r * 180.0 / Math.PI
    private fun clampd(x: Double, a: Double, b: Double) = max(a, min(b, x))
    private fun median(v: List<Double>): Double { if (v.isEmpty()) return 0.0; val s = v.sorted(); val m = s.size / 2; return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2 }
    private fun sdOf(v: List<Double>): Double { if (v.size < 2) return 0.0; val m = v.sum() / v.size; return sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1)) }
    private fun madSd(v: List<Double>): Double { if (v.size < 2) return 0.0; val m = median(v); return 1.4826 * median(v.map { abs(it - m) }) }

    class P2(val x: Double, val y: Double)
    private fun dist2(a: P2, b: P2) = hypot(a.x - b.x, a.y - b.y)

    class Cam(var fx: Double = 0.0, var fy: Double = 0.0, var cx: Double = 0.0, var cy: Double = 0.0, var k1: Double = 0.0, var k2: Double = 0.0, var focalSource: String = "none",
              var trusted: Boolean = false, var calibResid: Double = 0.0, var calibExpired: Boolean = false, var mirrored: Boolean = false, var modeSig: String = "", var calibModeSig: String = "")

    fun undistort(c: Cam, p: P2): P2 {
        val xd = (p.x - c.cx) / c.fx; val yd = (p.y - c.cy) / c.fy; var x = xd; var y = yd
        repeat(12) { val r2 = x * x + y * y; val f = 1 + c.k1 * r2 + c.k2 * r2 * r2; x = xd / f; y = yd / f }
        return P2(x * c.fx + c.cx, y * c.fy + c.cy)
    }

    class DistSource(val name: String, val mm: Double, val sigma: Double)
    class Dist { var ok = false; var why = ""; var mm = 0.0; var sigma = 0.0; var measured = false; var conflict = false; val sources = ArrayList<DistSource>() }

    private fun calRel(cfg: ClinicCfg, cam: Cam): Double {
        val base = max(cam.calibResid, cfg.get("pd.calib_resid_frac")) * (if (cam.trusted) 1.0 else cfg.get("pd.calib_untrusted_mult"))
        return if (cam.calibExpired) max(base, 0.02) else base
    }

    fun fuseDistance(cfg: ClinicCfg, cam: Cam, card: List<P2>?, irisPx: Double, pdPx: Double, focusHint: Double): Dist {
        val d = Dist(); val es = cfg.get("pd.edge_sigma_px")
        if (cam.focalSource == "none" || cam.fx <= 0) { d.why = "no_focal"; return d }
        if (cam.modeSig.isNotEmpty() && cam.calibModeSig.isNotEmpty() && cam.modeSig != cam.calibModeSig) { d.why = "camera_mode_changed"; return d }
        val cal = calRel(cfg, cam)
        if (card != null && card.size == 4) {
            val l = 0.5 * (dist2(card[0], card[1]) + dist2(card[3], card[2]))
            if (l > 4) { val mm = cam.fx * CARD_W / l; val rel = sqrt(2 * es * es / (l * l) + cal * cal); d.sources.add(DistSource("card", mm, mm * rel)) }
        }
        if (irisPx > 4) { val mm = cam.fx * cfg.get("pd.iris_mm") / irisPx; val rel = sqrt(cfg.get("pd.iris_sd_frac").pow(2) + (es / irisPx).pow(2) + cal * cal); d.sources.add(DistSource("iris", mm, mm * rel)) }
        if (pdPx > 4) { val mm = cam.fx * 62.0 / pdPx; d.sources.add(DistSource("face", mm, mm * 0.12)) }
        val c = d.sources.firstOrNull { it.name == "card" }; val i = d.sources.firstOrNull { it.name == "iris" }
        if (c == null && i == null) { d.why = "no_distance"; return d }
        var sw = 0.0; var sx = 0.0
        for (s in d.sources) { if (s.name == "face") continue; val w = 1 / (s.sigma * s.sigma); sw += w; sx += w * s.mm }
        d.mm = sx / sw; d.sigma = sqrt(1 / sw)
        if (c != null && i != null) {
            val rel = abs(c.mm - i.mm) / c.mm
            if (rel > max(cfg.get("pd.scale_conflict"), 2.0 * i.sigma / i.mm)) { d.conflict = true; d.sigma = max(d.sigma, abs(c.mm - i.mm)) }
            d.mm = c.mm; d.sigma = max(d.sigma, c.sigma)
        }
        if (focusHint > 0 && abs(focusHint - d.mm) / d.mm > 0.25) d.conflict = true
        d.measured = c != null
        if (d.sigma > (if (d.measured) 15.0 else 20.0)) { d.why = "distance_unreliable"; return d }
        d.ok = true
        return d
    }

    /** Four guidance states with hysteresis, and a lock that needs the distance inside the window and steady. */
    class Guide(val lo: Double = 300.0, val hi: Double = 450.0) {
        enum class State { TOO_CLOSE, GOOD, TOO_FAR, NOT_RELIABLE }
        var state = State.NOT_RELIABLE; var locked = false
        private val hyst = 8.0; private val lockMs = 1500.0; private val steady = 10.0; private var ref = 0.0; private var since = -1.0
        fun text(): String = when (state) { State.TOO_CLOSE -> "Too close. Move back about 5 cm."; State.GOOD -> "Good distance. Hold still."; State.TOO_FAR -> "Too far. Move closer about 5 cm."; else -> "Distance not reliable. Show the card clearly." }
        fun update(t: Double, reliable: Boolean, mm: Double) {
            if (!reliable) { state = State.NOT_RELIABLE; since = -1.0; locked = false; return }
            if (state == State.GOOD) { if (mm < lo - hyst) state = State.TOO_CLOSE else if (mm > hi + hyst) state = State.TOO_FAR }
            else state = if (mm < lo) State.TOO_CLOSE else if (mm > hi) State.TOO_FAR else State.GOOD
            if (state == State.GOOD) {
                if (since < 0 || abs(mm - ref) > steady) { since = t; ref = mm; locked = false }
                if (t - since >= lockMs) locked = true
            } else { since = -1.0; locked = false }
        }
    }

    const val G_DARK = 1; const val G_BRIGHT = 2; const val G_BACKLIT = 4; const val G_UNEVEN = 8; const val G_GLARE = 16; const val G_TINT = 32
    fun gateText(g: Int): String = when {
        g and G_DARK != 0 -> "Too dark. Move to a window or turn on a light in front of you."
        g and G_BRIGHT != 0 -> "Too bright. Move out of direct sun."
        g and G_BACKLIT != 0 -> "The light is behind you. Turn around so it falls on your face."
        g and G_UNEVEN != 0 -> "One side of your face is in shadow. Face the light."
        g and G_GLARE != 0 -> "Glare on the eye. Take off glasses or tilt the phone slightly."
        g and G_TINT != 0 -> "The light looks tinted or flickering. Use daylight or a steady white lamp."
        else -> ""
    }

    class Frame(val t: Double, val eyeR: P2, val eyeL: P2, val irisR: Double, val irisL: Double, val arc: Double, val card: List<P2>, val cardOk: Boolean, val cardConf: Double,
                val light: Double, val sharp: Double, val motion: Double, val screen: Double, val trial: Int, val gates: Int = 0, val eyesOk: Boolean = true, val noseX: Double = Double.NaN, val noseY: Double = Double.NaN,
                val hasPupil: Boolean = false, val pupR: P2 = P2(0.0, 0.0), val pupL: P2 = P2(0.0, 0.0), val focusHint: Double = 0.0) {
        companion object {
            /** The 25-number row used by the API and the fixtures. */
            fun fromRow(r: DoubleArray, gates: Int = 0): Frame = Frame(r[0], P2(r[1], r[2]), P2(r[3], r[4]), r[5], r[6], r[7], listOf(P2(r[8], r[9]), P2(r[10], r[11]), P2(r[12], r[13]), P2(r[14], r[15])), r[22] != 0.0, r[16], r[17], r[18], r[19], r[20], r[21].toInt(), gates)
        }
    }

    fun refusalText(code: String): String = when (code) {
        "no_focal" -> "Calibrate your phone's distance."; "camera_mode_changed" -> "Camera mode changed. Hold still and try again."
        "no_distance", "distance_unreliable" -> if (code == "no_distance") "The distance could not be measured. Show the card clearly." else "Distance not reliable. Show the card clearly."
        "distance_out_of_window" -> "The distance left the allowed window. Move to the marked distance."
        "card_missing" -> "The card was not recognised. Hold it flat against your forehead with the full long edge visible."
        "card_position" -> "The card must be held flat against the forehead, above the brows."
        "sides_mismatch" -> "Left and right look swapped. Check the camera and try again."
        "too_few_frames" -> "Not enough clear frames. Hold still and face the light."; "too_short" -> "The run was too short. Hold still for the full time."
        "spread_too_large" -> "The eyes moved too much. Hold still."; "pose_too_large" -> "Keep the phone level and your face straight."
        "trials_disagree" -> "Results vary. Measure again"; "far_out_of_range" -> "The value is outside the possible range. Measure again."
        "mono_out_of_range" -> "One eye reads outside the possible range. Measure again."; "asymmetry" -> "The two sides differ too much. Measure again."
        "too_few_pixels" -> "The face is too small in the picture. Move closer within the marked distance."
        "spoof_static", "spoof_screen", "spoof_loop" -> "This looks like a picture or a screen. Please measure a real face."
        "glasses" -> "Take off your glasses and try again."; "age_gate" -> "PD changes as children grow. Ask an optician."
        "lighting" -> "The light is not good enough. Follow the message on screen."; "eye_centre_conflict" -> "The eyes could not be located reliably. Hold still."
        else -> "Could not measure reliably"
    }

    class Opts(val mode: String = "card", val source: String = "live", val practice: Boolean = false, val ageYears: Double = 30.0, val glasses: Boolean = false)
    class Terms(var scale: Double = 0.0, var plane: Double = 0.0, var calib: Double = 0.0, var loc: Double = 0.0, var pose: Double = 0.0, var conv: Double = 0.0, var light: Double = 0.0, var trial: Double = 0.0, var conflict: Double = 0.0, var total: Double = 0.0)

    class Result {
        var ok = false; var code = ""; var text = ""; val flags = ArrayList<String>()
        var farPd = 0.0; var farUncorrected = 0.0; var nearPd = 0.0; var right = 0.0; var left = 0.0; var unc = 0.0; var sqi = 0.0; var light = 0.0
        var convCorr = 0.0; var distanceMm = 0.0; var distanceSigma = 0.0; var planeOffset = 0.0; var scaleCorrected = 0.0; var scaleUncorrected = 0.0
        var yaw = 0.0; var pitch = 0.0; var roll = 0.0; var cardConf = 0.0
        var estimate = false; var fitApplied = false; var scaleConflict = false
        var scaleSource = ""; var distanceKind = ""; var distanceSources = ""; var traceDigest = ""; var source = "live"; var engine = "kipimo-pd-1.0.0"
        val trialValues = ArrayList<Double>(); var terms = Terms(); var goodFrames = 0
    }

    fun fixedFar(measured: Double, de: Double, r: Double): Double { var far = measured; repeat(20) { far = measured + 2 * r * sin(atan((far / 2) / (de + r))) }; return far }

    private class FC { var ok = false; var why = ""; var pdMm = 0.0; var scale = 0.0; var dist = 0.0; var dsig = 0.0; var yaw = 0.0; var pitch = 0.0; var roll = 0.0; var irisMean = 0.0; var scaleIris = 0.0
        var r = 0.0; var l = 0.0; var cardCx = 0.0; var cardCy = 0.0; var eyelineY = 0.0; var conf = 0.0; var ex = 0.0; var ey = 0.0; var conflict = false; var dsrc = "" }

    private fun calcFrame(cfg: ClinicCfg, cam: Cam, f: Frame, o: Opts): FC {
        val c = FC()
        if (!f.eyesOk || f.arc < 0.5) { c.why = "too_few_frames"; return c }
        if (f.gates != 0) { c.why = "lighting"; return c }
        val dx = f.eyeR.x - f.eyeL.x
        if (if (cam.mirrored) dx < 0 else dx > 0) { c.why = "sides_mismatch"; return c }
        var r = undistort(cam, f.eyeR); var l = undistort(cam, f.eyeL)
        val iris = (f.irisR + f.irisL) / 2; val pdPxRaw = dist2(r, l)
        val useCard = o.mode == "card"; val card = ArrayList<P2>()
        if (useCard) { if (!f.cardOk) { c.why = "card_missing"; return c }; for (i in 0 until 4) card.add(undistort(cam, f.card[i])) }
        val d = fuseDistance(cfg, cam, if (useCard) card else null, iris, pdPxRaw, f.focusHint)
        if (!d.ok) { c.why = d.why; return c }
        c.dist = d.mm; c.dsig = d.sigma; c.conflict = d.conflict
        for (s in d.sources) c.dsrc += s.name + ":" + Math.round(s.mm) + " "
        c.irisMean = iris; c.scaleIris = if (iris > 4) cfg.get("pd.iris_mm") / iris else 0.0
        val scaleEye: Double
        if (useCard) {
            val lt = dist2(card[0], card[1]); val lb = dist2(card[3], card[2]); val ll = dist2(card[0], card[3]); val lr = dist2(card[1], card[2])
            val lm = 0.5 * (lt + lb); val sm = 0.5 * (ll + lr)
            if (abs(lm / sm - CARD_W / CARD_H) / (CARD_W / CARD_H) > 0.12) { c.why = "card_missing"; return c }
            val dc = cam.fx * CARD_W / lm
            scaleEye = (CARD_W / lm) * (1 + cfg.get("pd.plane_offset") / dc)
            val rr = lr / ll; val rb = lb / lt
            c.yaw = deg(asin(clampd(dc * (1 - rr) / ((CARD_W / 2) * (1 + rr)), -1.0, 1.0)))
            c.pitch = deg(asin(clampd(dc * (1 - rb) / ((CARD_H / 2) * (1 + rb)), -1.0, 1.0)))
            c.roll = deg(atan2((card[1].y - card[0].y) + (card[2].y - card[3].y), (card[1].x - card[0].x) + (card[2].x - card[3].x)))
            c.cardCx = (card[0].x + card[1].x + card[2].x + card[3].x) / 4; c.cardCy = (card[0].y + card[1].y + card[2].y + card[3].y) / 4; c.conf = f.cardConf
        } else { scaleEye = c.scaleIris; c.roll = deg(atan2(l.y - r.y, l.x - r.x)); c.conf = 0.5 }
        c.scale = scaleEye; c.eyelineY = 0.5 * (r.y + l.y); c.ex = 0.5 * (r.x + l.x); c.ey = c.eyelineY
        val cy = max(cos(rad(c.yaw)), 0.5)
        c.pdMm = pdPxRaw / cy * scaleEye
        var ux = l.x - r.x; var uy = l.y - r.y; val un = hypot(ux, uy)
        if (un < 1e-9) { c.why = "too_few_frames"; return c }
        ux /= un; uy /= un
        var mid = P2(0.5 * (r.x + l.x), 0.5 * (r.y + l.y))
        if (f.noseX.isFinite()) mid = undistort(cam, P2(f.noseX, if (f.noseY.isFinite()) f.noseY else mid.y))
        c.r = ((mid.x - r.x) * ux + (mid.y - r.y) * uy) / cy * scaleEye
        c.l = ((l.x - mid.x) * ux + (l.y - mid.y) * uy) / cy * scaleEye
        c.ok = true
        return c
    }

    private fun liveness(cfg: ClinicCfg, fr: List<Frame>, cs: List<FC>): String {
        if (fr.size < 8) return ""
        val ex = cs.map { it.ex }; val ey = cs.map { it.ey }; val scr = fr.map { it.screen }
        val mot = hypot(sdOf(ex), sdOf(ey))
        if (mot < cfg.get("pd.liveness_min_motion_px")) return "spoof_static"
        if (median(scr) > cfg.get("pd.screen_score_max")) return "spoof_screen"
        val n = ex.size
        for (lag in 4..(n - 8)) {
            var same = true; var i = 0
            while (i + lag < n && same) { if (abs(ex[i] - ex[i + lag]) > 1e-6 || abs(ey[i] - ey[i + lag]) > 1e-6) same = false; i++ }
            if (same) return "spoof_loop"
        }
        return ""
    }

    fun traceDigest(fr: List<Frame>): String {
        val sb = StringBuilder()
        for (f in fr) sb.append(String.format(java.util.Locale.US, "%.2f,%.2f,%.2f,%.2f,%.2f,%d;", f.t, f.eyeR.x, f.eyeR.y, f.eyeL.x, f.eyeL.y, f.trial))
        return MessageDigest.getInstance("SHA-256").digest(sb.toString().toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun refuse(r: Result, code: String): Result { r.ok = false; r.code = code; r.text = refusalText(code); return r }

    fun measure(cfg: ClinicCfg, cam: Cam, frames: List<Frame>, o: Opts): Result {
        val R = Result(); R.source = o.source; R.estimate = o.mode != "card"; R.scaleSource = if (R.estimate) "iris estimate" else "card"; R.planeOffset = cfg.get("pd.plane_offset")
        if (o.ageYears < cfg.get("pd.min_age_years")) return refuse(R, "age_gate")
        if (o.glasses) return refuse(R, "glasses")
        if (cam.focalSource == "none" || cam.fx <= 0) return refuse(R, "no_focal")
        if (cam.modeSig.isNotEmpty() && cam.calibModeSig.isNotEmpty() && cam.modeSig != cam.calibModeSig) return refuse(R, "camera_mode_changed")
        if (cam.calibExpired) R.flags.add("calibration_expired")
        val byTrial = java.util.TreeMap<Int, ArrayList<Int>>(); val calcs = ArrayList<FC>(); val whyCount = HashMap<String, Int>()
        val dmin = cfg.get("pd.dist_min"); val dmax = cfg.get("pd.dist_max"); val tilt = cfg.get("pd.tilt_max")
        for (i in frames.indices) {
            val c = calcFrame(cfg, cam, frames[i], o)
            if (c.ok) {
                val de = c.dist + (if (o.mode == "card") cfg.get("pd.plane_offset") else 0.0)
                if (de < dmin || de > dmax) { c.ok = false; c.why = "distance_out_of_window" }
                else if (c.scale > cfg.get("pd.px_mm_max")) { c.ok = false; c.why = "too_few_pixels" }
                else if (o.mode == "card" && (abs(c.yaw) > tilt || abs(c.pitch) > tilt || abs(c.roll) > 3 * tilt)) { c.ok = false; c.why = "pose_too_large" }
                else if (o.mode == "card" && c.cardCy > c.eyelineY - 0.3 * (CARD_H / c.scale)) { c.ok = false; c.why = "card_position" }
                else if (frames[i].sharp < 0.4 || frames[i].motion > 4.0) { c.ok = false; c.why = "spread_too_large" }
            }
            calcs.add(c)
            if (c.ok) byTrial.getOrPut(frames[i].trial) { ArrayList() }.add(i) else whyCount[c.why] = (whyCount[c.why] ?: 0) + 1
        }
        fun topReason(): String { var best = "too_few_frames"; var bc = 0; for ((k, v) in whyCount.entries.sortedBy { it.key }) if (v > bc) { bc = v; best = k }; return best }
        val needFrames = cfg.get("pd.min_frames").toInt(); val needTrials = cfg.get("pd.trials").toInt()
        val tv = ArrayList<Double>(); val td = ArrayList<Double>(); val tr = ArrayList<Double>(); val tl = ArrayList<Double>()
        val good = ArrayList<Frame>(); val gc = ArrayList<FC>(); var conflicts = 0; var shortTrials = 0; var wideTrials = 0
        for ((_, idx) in byTrial) {
            if (idx.size < needFrames) continue
            val span = (frames[idx.last()].t - frames[idx.first()].t) / 1000.0
            if (span < cfg.get("pd.min_trial_s")) { shortTrials++; continue }
            val v = idx.map { calcs[it].pdMm }
            if (madSd(v) > cfg.get("pd.frame_spread_max")) { wideTrials++; continue }
            for (i in idx) { good.add(frames[i]); gc.add(calcs[i]); if (calcs[i].conflict) conflicts++ }
            tv.add(median(v)); td.add(median(idx.map { calcs[it].dist })); tr.add(median(idx.map { calcs[it].r })); tl.add(median(idx.map { calcs[it].l }))
        }
        R.goodFrames = good.size
        if (tv.size < needTrials) { if (wideTrials > 0) return refuse(R, "spread_too_large"); if (shortTrials > 0) return refuse(R, "too_short"); return refuse(R, topReason()) }
        R.trialValues.addAll(tv)
        if (tv.max() - tv.min() > cfg.get("pd.trial_agree")) return refuse(R, "trials_disagree")
        val live = liveness(cfg, good, gc); if (live.isNotEmpty()) return refuse(R, live)
        val measured = median(tv); val dc = median(td)
        val de = dc + (if (o.mode == "card") cfg.get("pd.plane_offset") else 0.0)
        val far = fixedFar(measured, de, cfg.get("pd.eyeball_r")); val corr = far - measured; val ratio = far / measured
        R.nearPd = measured; R.farUncorrected = far; R.convCorr = corr; R.distanceMm = de
        R.distanceSigma = median(gc.map { it.dsig }); R.distanceKind = if (o.mode == "card") "Measured" else "Distance estimate"
        R.distanceSources = gc[gc.size / 2].dsrc
        R.right = median(tr) * ratio; R.left = median(tl) * ratio
        R.yaw = median(gc.map { it.yaw }); R.pitch = median(gc.map { it.pitch }); R.roll = median(gc.map { it.roll })
        R.scaleCorrected = median(gc.map { it.scale })
        R.scaleUncorrected = if (o.mode == "card") R.scaleCorrected / (1 + cfg.get("pd.plane_offset") / dc) else R.scaleCorrected
        R.cardConf = median(gc.map { it.conf }); R.light = median(good.map { it.light }); R.traceDigest = traceDigest(good)
        if (far < cfg.get("pd.far_min") || far > cfg.get("pd.far_max")) return refuse(R, "far_out_of_range")
        val hmin = cfg.get("pd.far_min") / 2 - 5; val hmax = cfg.get("pd.far_max") / 2 + 5
        if (R.right < hmin || R.right > hmax || R.left < hmin || R.left > hmax) return refuse(R, "mono_out_of_range")
        if (abs(R.right - R.left) > cfg.get("pd.asym_max")) return refuse(R, "asymmetry")
        val sIris = median(gc.map { it.scaleIris })
        val gap = if (o.mode == "card" && sIris > 0) abs(R.scaleCorrected - sIris) / R.scaleCorrected else 0.0
        val confFrac = conflicts.toDouble() / max(1, good.size)
        val conflict = o.mode == "card" && (gap > max(cfg.get("pd.scale_conflict"), 2.0 * cfg.get("pd.iris_sd_frac")) || confFrac > 0.5)
        R.scaleConflict = conflict; if (conflict) R.flags.add("scale_conflict")
        val t = Terms(); val irisMean = median(gc.map { it.irisMean })
        val lpx = if (o.mode == "card") CARD_W / R.scaleUncorrected else 0.0
        val relScale = if (o.mode == "card") sqrt(2.0) * cfg.get("pd.edge_sigma_px") / max(lpx, 1.0) else sqrt(cfg.get("pd.iris_sd_frac").pow(2) + (cfg.get("pd.edge_sigma_px") / max(irisMean, 1.0)).pow(2))
        t.scale = far * relScale
        t.plane = if (o.mode == "card") far * (cfg.get("pd.plane_unc") / max(dc, 1.0)) else 0.0
        t.calib = far * calRel(cfg, cam)
        t.loc = madSd(gc.map { it.pdMm }) / sqrt(max(1.0, good.size / 4.0))
        val yawr = abs(R.yaw); val pitr = abs(R.pitch); val rolr = abs(R.roll)
        t.pose = far * (1 / cos(rad(yawr)) - 1) + 0.05 * (yawr + pitr + rolr)
        t.conv = sqrt((corr * cfg.get("pd.conv_unc_frac")).pow(2) + (corr * (R.distanceSigma / max(de, 1.0))).pow(2))
        t.light = (1 - R.light) * 0.8
        t.trial = sdOf(tv) / sqrt(tv.size.toDouble())
        t.conflict = if (conflict) max(0.5, far * gap) else 0.0
        val ss = listOf(t.scale, t.plane, t.calib, t.loc, t.pose, t.conv, t.light, t.trial, t.conflict).sumOf { it * it }
        t.total = sqrt(ss) * cfg.get("pd.coverage_inflation")
        R.terms = t; R.unc = t.total
        val sharp = good.sumOf { it.sharp } / good.size; val mot = good.sumOf { it.motion } / good.size
        val poseOk = 1 - clampd((yawr + pitr + rolr / 3) / (3 * tilt), 0.0, 1.0)
        val framesq = clampd(good.size.toDouble() / (needFrames * needTrials * 2).toDouble(), 0.0, 1.0)
        R.sqi = 0.25 * R.light + 0.15 * sharp + 0.15 * (1 - clampd(mot / 4.0, 0.0, 1.0)) + 0.15 * poseOk + 0.15 * R.cardConf + 0.15 * framesq
        if (R.estimate) R.sqi = min(R.sqi, 0.7)
        if (conflict) R.sqi = max(0.0, R.sqi - 0.25)
        if (R.light < cfg.get("pd.light_min")) R.flags.add("low_light")
        if (!cam.trusted) R.flags.add("low_accuracy_camera")
        if (R.sqi < cfg.get("pd.sqi_floor")) return refuse(R, "quality_low")
        if (R.unc > (if (R.estimate) cfg.get("pd.unc_max_estimate") else cfg.get("pd.unc_max"))) return refuse(R, "unc_too_large")
        R.farPd = far
        if (cfg.status("pd.fit_a") == "clinic-approved" && cfg.status("pd.fit_b") == "clinic-approved") { R.farPd = cfg.get("pd.fit_a") * far + cfg.get("pd.fit_b"); R.fitApplied = true }
        R.ok = true; R.code = "ok"; R.text = if (R.estimate) "Estimate" else "Recorded"
        return R
    }

    fun repeatOk(a: Double, b: Double, cfg: ClinicCfg) = abs(a - b) <= cfg.get("pd.repeat_diff")

    // ---------------- sealed records ----------------
    fun fmt(v: Double, d: Int = 3): String = String.format(java.util.Locale.US, "%.${d}f", v)

    fun canonical(f: Map<String, String>): String = f.toSortedMap().entries.joinToString("") { it.key + "=" + it.value + "\n" }
    fun seal(f: Map<String, String>, key: ByteArray): String { val m = Mac.getInstance("HmacSHA256"); m.init(SecretKeySpec(key, "HmacSHA256")); return m.doFinal(canonical(f).toByteArray()).joinToString("") { "%02x".format(it) } }
    fun sealOk(f: Map<String, String>, s: String, key: ByteArray): Boolean = MessageDigest.isEqual(seal(f, key).toByteArray(), s.toByteArray())

    fun buildRecord(r: Result, cam: Cam, cfg: ClinicCfg, device: String, tsMs: Long, tier: String): Map<String, String> {
        val f = HashMap<String, String>()
        f["tool"] = "pd"; f["far_pd"] = fmt(r.farPd); f["far_pd_uncorrected"] = fmt(r.farUncorrected); f["near_pd"] = fmt(r.nearPd); f["right"] = fmt(r.right); f["left"] = fmt(r.left)
        f["unc"] = fmt(r.unc); f["sqi"] = fmt(r.sqi); f["lighting"] = fmt(r.light); f["scale_source"] = r.scaleSource; f["card_conf"] = fmt(r.cardConf)
        f["distance_mm"] = fmt(r.distanceMm, 1); f["distance_sigma_mm"] = fmt(r.distanceSigma, 2); f["distance_kind"] = r.distanceKind; f["distance_sources"] = r.distanceSources
        f["camera"] = device; f["focal_source"] = cam.focalSource; f["calib_resid"] = fmt(cam.calibResid, 4); f["camera_mode"] = cam.modeSig
        f["convergence_model"] = "rotation-centre-1"; f["convergence_corr"] = fmt(r.convCorr); f["plane_offset"] = fmt(r.planeOffset, 1)
        f["roll"] = fmt(r.roll, 2); f["yaw"] = fmt(r.yaw, 2); f["pitch"] = fmt(r.pitch, 2)
        val t = r.terms
        f["term_scale"] = fmt(t.scale); f["term_plane"] = fmt(t.plane); f["term_calib"] = fmt(t.calib); f["term_loc"] = fmt(t.loc); f["term_pose"] = fmt(t.pose)
        f["term_conv"] = fmt(t.conv); f["term_light"] = fmt(t.light); f["term_trial"] = fmt(t.trial); f["term_conflict"] = fmt(t.conflict)
        f["trials"] = r.trialValues.joinToString("") { fmt(it) + ";" }; f["flags"] = r.flags.joinToString("") { "$it;" }
        f["source"] = r.source; f["engine"] = r.engine; f["config_version"] = cfg.version; f["fit_applied"] = if (r.fitApplied) "1" else "0"; f["tier"] = tier
        f["fit_a"] = fmt(cfg.get("pd.fit_a"), 5); f["fit_b"] = fmt(cfg.get("pd.fit_b"), 5); f["fit_status"] = cfg.status("pd.fit_a"); f["trace_digest"] = r.traceDigest; f["ts"] = tsMs.toString()
        return f
    }

    @Suppress("unused") private fun unusedRound(v: Double) = v.roundToLong()
}
