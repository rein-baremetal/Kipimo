package app.kipimo.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One analysed camera frame: pupil diameter in pixels, mean brightness of the eye region, and whether a round pupil was found. */
class PF(val t: Double, val d: Double, val lum: Double, val ok: Boolean)

/**
 * Pupil light reflex. Pure Kotlin, a port of the reference pipeline that the C++ engine also reproduces.
 * Step 1 (segment): find the pupil in a frame. Step 2 (analyse): time the constriction after the flash.
 */
object Pupil {
    class Seg(val ok: Boolean, val why: String?, val d: Double, val lum: Double, val contrast: Double)

    const val STEP = 2

    fun gridX0(w: Int) = Math.floor(w * .15).toInt()
    fun gridY0(h: Int) = Math.floor(h * .15).toInt()
    fun gridW(w: Int) = Math.floor((Math.floor(w * .85) - gridX0(w)) / STEP.toDouble()).toInt()
    fun gridH(h: Int) = Math.floor((Math.floor(h * .85) - gridY0(h)) / STEP.toDouble()).toInt()

    /** luma: w*h values 0..255 in row-major order. */
    fun segment(luma: IntArray, w: Int, h: Int): Seg {
        val x0 = gridX0(w); val y0 = gridY0(h); val gw = gridW(w); val gh = gridH(h)
        val g = IntArray(gw * gh)
        for (j in 0 until gh) for (i in 0 until gw) g[j * gw + i] = luma[(y0 + j * STEP) * w + x0 + i * STEP]
        return segmentGrid(g, gw, gh)
    }

    private fun otsu(hist: IntArray, lo: Int, hi: Int): Int {
        var tot = 0.0; var sumAll = 0.0
        for (k in lo..hi) { tot += hist[k]; sumAll += k.toDouble() * hist[k] }
        var wB = 0.0; var sB = 0.0; var best = -1.0; var t = lo
        for (k in lo..hi) {
            wB += hist[k]; if (wB == 0.0) continue
            val wF = tot - wB; if (wF == 0.0) break
            sB += k.toDouble() * hist[k]
            val mB = sB / wB; val mF = (sumAll - sB) / wF
            val v = wB * wF * (mB - mF) * (mB - mF)
            if (v > best) { best = v; t = k }
        }
        return t
    }

    /** g is the sub-sampled region of interest (gw x gh, values 0..255). Two-stage Otsu: eye vs skin, then pupil vs iris. */
    fun segmentGrid(g: IntArray, gw: Int, gh: Int): Seg {
        val n = gw * gh
        if (gw < 3 || gh < 3) return Seg(false, "no image", 0.0, 0.0, 0.0)
        var sum = 0L; val hist = IntArray(256)
        for (v in g) { sum += v; hist[v.coerceIn(0, 255)]++ }
        val lum = sum.toDouble() / n
        val thr1 = otsu(hist, 0, 255)
        val thr = otsu(hist, 0, thr1)
        var seed = -1; var sv = Double.MAX_VALUE
        for (j in 1 until gh - 1) for (i in 1 until gw - 1) {
            var s = 0.0
            for (dj in -1..1) for (di in -1..1) s += g[(j + dj) * gw + i + di]
            if (s < sv) { sv = s; seed = j * gw + i }
        }
        fun fail(why: String) = Seg(false, why, 0.0, lum, 0.0)
        if (seed < 0) return fail("no image")
        if (g[seed] > thr) return fail("no dark region")
        val mask = BooleanArray(n); val stack = IntArray(n); var sp = 0
        stack[sp++] = seed; mask[seed] = true
        var area = 0; var bx0 = gw; var bx1 = 0; var by0 = gh; var by1 = 0
        val cap = Math.floor(n * .5).toInt()
        while (sp > 0) {
            val p = stack[--sp]; area++
            val i = p % gw; val j = p / gw
            if (i < bx0) bx0 = i; if (i > bx1) bx1 = i; if (j < by0) by0 = j; if (j > by1) by1 = j
            if (area > cap) return fail("region too large")
            if (i > 0 && !mask[p - 1] && g[p - 1] <= thr) { mask[p - 1] = true; stack[sp++] = p - 1 }
            if (i < gw - 1 && !mask[p + 1] && g[p + 1] <= thr) { mask[p + 1] = true; stack[sp++] = p + 1 }
            if (j > 0 && !mask[p - gw] && g[p - gw] <= thr) { mask[p - gw] = true; stack[sp++] = p - gw }
            if (j < gh - 1 && !mask[p + gw] && g[p + gw] <= thr) { mask[p + gw] = true; stack[sp++] = p + gw }
        }
        val bw = bx1 - bx0 + 1; val bh = by1 - by0 + 1
        val asp = bw.toDouble() / bh; val fill = area.toDouble() / (bw * bh); val frac = area.toDouble() / n
        var inS = 0.0; var inN = 0; var rS = 0.0; var rN = 0
        val pad = max(2, (max(bw, bh) * .35).roundToInt())
        for (j in max(0, by0 - pad)..min(gh - 1, by1 + pad)) for (i in max(0, bx0 - pad)..min(gw - 1, bx1 + pad)) {
            val p = j * gw + i
            if (mask[p]) { inS += g[p]; inN++ } else if (i < bx0 || i > bx1 || j < by0 || j > by1) { rS += g[p]; rN++ }
        }
        val contrast = if (inN > 0 && rN > 0) (rS / rN + 1) / (inS / inN + 1) else 0.0
        val d = (bw + bh) / 2.0 * STEP
        fun no(why: String) = Seg(false, why, d, lum, contrast)
        if (frac < .003) return no("too small")
        if (frac > .3) return no("too large")
        if (asp < .7 || asp > 1.43) return no("not round")
        if (fill < .5) return no("ragged shape")
        if (contrast < 1.35) return no("low contrast")
        return Seg(true, null, d, lum, contrast)
    }

    class Result(val valid: Boolean, val why: String?, val latency: Double, val constr: Double, val base: Double, val sqi: Double, val unc: Double, val fps: Double, val flashAt: Double)

    private fun clamp(x: Double, a: Double, b: Double) = max(a, min(b, x))
    private fun fail(why: String, fps: Double = 0.0, base: Double = 0.0, flashAt: Double = 0.0, constr: Double = 0.0) = Result(false, why, 0.0, constr, base, 0.0, 0.0, fps, flashAt)

    /** frames ascending in time. tCmd is when the torch was switched on, on the same clock as the frames. */
    fun analyse(fr: List<PF>, tCmd: Double, fpsT: Double): Result {
        if (fr.size < 20) return fail("too few frames")
        val dts = DoubleArray(fr.size - 1) { fr[it + 1].t - fr[it].t }
        val md = Dsp.median(dts)
        if (!(md > 0)) return fail("bad timing")
        val fps = 1000 / md
        val pre = fr.filter { it.t < tCmd - 30 && it.t >= tCmd - 1500 }.map { it.lum }
        if (pre.size < 8) return fail("no baseline", fps)
        val bl = Dsp.median(pre)
        val flashF = fr.firstOrNull { it.t >= tCmd - 30 && it.lum > bl * 1.15 + 3 } ?: return fail("flash not seen", fps)
        val tFlash = flashF.t
        val bw = fr.filter { it.ok && it.t >= tFlash - 1200 && it.t < tFlash - 30 }.map { it.d }.toDoubleArray()
        if (bw.size < fps * 1.17 * .6) return fail("pupil not visible before the flash", fps, 0.0, tFlash)
        val d0 = Dsp.median(bw); val sb = Dsp.std(bw)
        val stab = clamp(1 - (sb / d0 - .02) / .06, 0.0, 1.0)
        if (sb / d0 > .08) return fail("eye moved before the flash", fps, d0, tFlash)
        val okp = fr.filter { it.ok && it.t >= tFlash && it.t <= tFlash + 2000 }
        if (okp.size < fps * 2 * .5) return fail("pupil lost after the flash", fps, d0, tFlash)
        val smT = DoubleArray(okp.size) { okp[it].t }
        val smD = DoubleArray(okp.size) { i -> Dsp.median(doubleArrayOf(okp[max(0, i - 1)].d, okp[i].d, okp[min(okp.size - 1, i + 1)].d)) }
        val th = max(2.5 * sb, .04 * d0)
        var cross = -1
        for (i in 0 until smD.size - 2) if (smD[i] <= d0 - th && smD[i + 1] <= d0 - th && smD[i + 2] <= d0 - th) { cross = i; break }
        val mn = smD.min()
        val constr = (d0 - mn) / d0
        if (constr < .08) return fail("no constriction seen", fps, d0, tFlash, constr)
        if (cross < 0) return fail("no clear constriction", fps, d0, tFlash, constr)
        val tc = if (cross == 0) smT[0] else {
            val aT = smT[cross - 1]; val aD = smD[cross - 1]; val bT = smT[cross]; val bD = smD[cross]
            aT + (bT - aT) * clamp((aD - (d0 - th)) / max(1e-9, aD - bD), 0.0, 1.0)
        }
        val latency = max(0.0, tc - tFlash)
        val rq = clamp(fps / (fpsT * .8), 0.0, 1.0); val vq = clamp(okp.size / (fps * 2), 0.0, 1.0)
        val sqi = clamp(.35 * stab + .3 * vq + .35 * rq, 0.0, 1.0)
        val gap = if (cross > 0) smT[cross] - smT[cross - 1] else 1000 / fps
        val unc = max(1000 / fps, gap) + 10
        return if (sqi >= .6) Result(true, null, latency, constr, d0, sqi, unc, fps, tFlash) else Result(false, "signal quality too low", latency, constr, d0, sqi, unc, fps, tFlash)
    }

    /** Friendly wording for each failure reason. */
    fun explain(why: String?): String = when (why) {
        "flash not seen" -> "The flash was not seen by the camera. Hold the phone closer, with the torch pointing at the face"
        "pupil not visible before the flash", "no baseline" -> "The pupil was not clearly visible. Try a room with some light on the face, or a different angle"
        "eye moved before the flash", "pupil lost after the flash" -> "The eye or the phone moved. Rest your elbow on a table and look straight ahead"
        "no constriction seen" -> "No change in pupil size was measured. This does not mean there is no reflex. Try a dimmer room so the pupil starts wider"
        "no clear constriction" -> "The pupil size changed too unevenly to time the response"
        "signal quality too low" -> "The camera signal was too uneven for a reliable timing"
        else -> "The recording could not be read reliably"
    }

    @Suppress("unused") private fun unusedAbs(x: Double) = abs(x)
}
