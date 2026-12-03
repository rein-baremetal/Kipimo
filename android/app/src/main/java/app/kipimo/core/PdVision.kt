package app.kipimo.core

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Image routines for the PD tool. Pure Kotlin on a luma plane, no Android classes. NOT validated on real faces: every output still
 * goes through the engine, which refuses unreliable input. A weak detection gives a refusal, never a confident wrong number.
 */
object PdVision {
    /** Upright view of a sensor luma plane. rot is the clockwise rotation (0, 90, 180, 270) needed to make the image upright. */
    class Luma(private val buf: ByteBuffer, private val sw: Int, private val sh: Int, private val rowStride: Int, private val pixStride: Int, val rot: Int) {
        val w = if (rot == 90 || rot == 270) sh else sw
        val h = if (rot == 90 || rot == 270) sw else sh
        fun at(x: Int, y: Int): Int {
            val xx = x.coerceIn(0, w - 1); val yy = y.coerceIn(0, h - 1)
            val sx: Int; val sy: Int
            when (rot) { 90 -> { sx = yy; sy = sh - 1 - xx }; 180 -> { sx = sw - 1 - xx; sy = sh - 1 - yy }; 270 -> { sx = sw - 1 - yy; sy = xx }; else -> { sx = xx; sy = yy } }
            return buf.get(sy * rowStride + sx * pixStride).toInt() and 0xFF
        }
        companion object { fun of(bytes: ByteArray, w: Int, h: Int, rot: Int = 0) = Luma(ByteBuffer.wrap(bytes), w, h, w, 1, rot) }
    }

    class Circle(val cx: Double, val cy: Double, val r: Double, val inliers: Int, val coverage: Double, val rms: Double)

    /** Algebraic (Kåsa) circle fit. */
    fun fitCircle(p: List<DoubleArray>): Circle? {
        val n = p.size; if (n < 3) return null
        var sx = 0.0; var sy = 0.0; for (q in p) { sx += q[0]; sy += q[1] }
        val mx = sx / n; val my = sy / n
        var suu = 0.0; var suv = 0.0; var svv = 0.0; var suuu = 0.0; var svvv = 0.0; var suvv = 0.0; var svuu = 0.0
        for (q in p) { val u = q[0] - mx; val v = q[1] - my; suu += u * u; suv += u * v; svv += v * v; suuu += u * u * u; svvv += v * v * v; suvv += u * v * v; svuu += v * u * u }
        val det = suu * svv - suv * suv; if (abs(det) < 1e-9) return null
        val a = (suuu + suvv) / 2; val b = (svvv + svuu) / 2
        val uc = (a * svv - b * suv) / det; val vc = (suu * b - suv * a) / det
        val r = sqrt(uc * uc + vc * vc + (suu + svv) / n)
        if (!r.isFinite()) return null
        var ss = 0.0; for (q in p) { val d = hypot(q[0] - (uc + mx), q[1] - (vc + my)) - r; ss += d * d }
        return Circle(uc + mx, vc + my, r, n, 0.0, sqrt(ss / n))
    }

    private fun circle3(a: DoubleArray, b: DoubleArray, c: DoubleArray): Circle? {
        val d = 2 * (a[0] * (b[1] - c[1]) + b[0] * (c[1] - a[1]) + c[0] * (a[1] - b[1])); if (abs(d) < 1e-9) return null
        val a2 = a[0] * a[0] + a[1] * a[1]; val b2 = b[0] * b[0] + b[1] * b[1]; val c2 = c[0] * c[0] + c[1] * c[1]
        val ux = (a2 * (b[1] - c[1]) + b2 * (c[1] - a[1]) + c2 * (a[1] - b[1])) / d; val uy = (a2 * (c[0] - b[0]) + b2 * (a[0] - c[0]) + c2 * (b[0] - a[0])) / d
        return Circle(ux, uy, hypot(a[0] - ux, a[1] - uy), 3, 0.0, 0.0)
    }

    /** Robust circle fit: deterministic RANSAC, then least squares on the inliers. */
    fun ransacCircle(pts: List<DoubleArray>, rMin: Double, rMax: Double, tol: Double = 1.5, iters: Int = 200): Circle? {
        if (pts.size < 8) return null
        var seed = 12345L; fun rnd(n: Int): Int { seed = seed * 6364136223846793005L + 1442695040888963407L; return ((seed ushr 33) % n).toInt() }
        var best: List<DoubleArray> = emptyList()
        repeat(iters) {
            val c = circle3(pts[rnd(pts.size)], pts[rnd(pts.size)], pts[rnd(pts.size)])
            if (c != null && c.r in rMin..rMax) { val inl = pts.filter { abs(hypot(it[0] - c.cx, it[1] - c.cy) - c.r) <= tol }; if (inl.size > best.size) best = inl }
        }
        if (best.size < 8) return null
        val f = fitCircle(best) ?: return null
        if (f.r !in rMin..rMax) return null
        val inl = pts.filter { abs(hypot(it[0] - f.cx, it[1] - f.cy) - f.r) <= tol }
        return Circle(f.cx, f.cy, f.r, inl.size, 0.0, f.rms)
    }

    /** Limbus (iris edge) from rays on the side arcs, which eyelids do not cover. Edge = strongest dark-to-bright step going outward. */
    fun limbus(l: Luma, cx: Double, cy: Double, rMin: Double, rMax: Double): Circle? {
        val pts = ArrayList<DoubleArray>(); var rays = 0
        val arcs = listOf(-55..55, 125..235)
        for (arc in arcs) for (deg in arc step 4) {
            rays++
            val th = deg * PI / 180; val ct = cos(th); val st = sin(th)
            var bestG = 10; var bestR = -1
            var r = rMin.toInt()
            while (r <= rMax.toInt()) {
                val inner = l.at((cx + (r - 2) * ct).roundToInt(), (cy + (r - 2) * st).roundToInt()); val outer = l.at((cx + (r + 2) * ct).roundToInt(), (cy + (r + 2) * st).roundToInt())
                val g = outer - inner; if (g > bestG) { bestG = g; bestR = r }
                r++
            }
            if (bestR > 0) pts.add(doubleArrayOf(cx + bestR * ct, cy + bestR * st))
        }
        val c = ransacCircle(pts, rMin, rMax) ?: return null
        return Circle(c.cx, c.cy, c.r, c.inliers, c.inliers.toDouble() / max(1, rays), c.rms)
    }

    // ---------------- card ----------------
    class Quad(val corners: List<DoubleArray>, val conf: Double)

    private fun otsu(h: IntArray): Int {
        var tot = 0.0; var sum = 0.0; for (k in 0..255) { tot += h[k]; sum += k.toDouble() * h[k] }
        var wB = 0.0; var sB = 0.0; var best = -1.0; var t = 128
        for (k in 0..255) { wB += h[k]; if (wB == 0.0) continue; val wF = tot - wB; if (wF == 0.0) break; sB += k.toDouble() * h[k]; val mB = sB / wB; val mF = (sum - sB) / wF; val v = wB * wF * (mB - mF) * (mB - mF); if (v > best) { best = v; t = k } }
        return t
    }

    /** Finds a card-shaped region in a box. Tries both polarities (dark card on light skin, light card on dark skin). */
    fun findCard(l: Luma, x0: Int, y0: Int, x1: Int, y1: Int, step: Int = 3): Quad? {
        val gw = (x1 - x0) / step; val gh = (y1 - y0) / step; if (gw < 20 || gh < 12) return null
        val g = IntArray(gw * gh); val hist = IntArray(256)
        for (j in 0 until gh) for (i in 0 until gw) { val v = l.at(x0 + i * step, y0 + j * step); g[j * gw + i] = v; hist[v]++ }
        val t = otsu(hist); var best: Quad? = null
        for (dark in listOf(true, false)) {
            val seen = BooleanArray(gw * gh); val stack = IntArray(gw * gh)
            for (s in 0 until gw * gh) {
                val inside = if (dark) g[s] <= t else g[s] > t
                if (seen[s] || !inside) continue
                var sp = 0; stack[sp++] = s; seen[s] = true
                val comp = ArrayList<Int>()
                while (sp > 0) {
                    val p = stack[--sp]; comp.add(p); val i = p % gw; val j = p / gw
                    for ((di, dj) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) { val ni = i + di; val nj = j + dj; if (ni in 0 until gw && nj in 0 until gh) { val q = nj * gw + ni; if (!seen[q] && (if (dark) g[q] <= t else g[q] > t)) { seen[q] = true; stack[sp++] = q } } }
                }
                if (comp.size < gw * gh / 60 || comp.size > gw * gh * 6 / 10) continue
                var tl = comp[0]; var tr = comp[0]; var br = comp[0]; var bl = comp[0]
                for (p in comp) { val x = p % gw; val y = p / gw
                    if (x + y < tl % gw + tl / gw) tl = p; if (x - y > tr % gw - tr / gw) tr = p; if (x + y > br % gw + br / gw) br = p; if (x - y < bl % gw - bl / gw) bl = p }
                fun pt(p: Int) = doubleArrayOf(x0 + (p % gw) * step.toDouble(), y0 + (p / gw) * step.toDouble())
                val c = listOf(pt(tl), pt(tr), pt(br), pt(bl))
                val top = hypot(c[1][0] - c[0][0], c[1][1] - c[0][1]); val bot = hypot(c[2][0] - c[3][0], c[2][1] - c[3][1]); val lef = hypot(c[3][0] - c[0][0], c[3][1] - c[0][1]); val rig = hypot(c[2][0] - c[1][0], c[2][1] - c[1][1])
                val longE = (top + bot) / 2; val shortE = (lef + rig) / 2; if (shortE < 1) continue
                val aspect = longE / shortE
                if (aspect < 1.35 || aspect > 1.85) continue
                var area = 0.0; for (k in 0 until 4) { val a = c[k]; val b = c[(k + 1) % 4]; area += a[0] * b[1] - b[0] * a[1] }; area = abs(area) / 2
                val fill = comp.size.toDouble() * step * step / max(area, 1.0)
                if (fill < 0.8 || fill > 1.15) continue
                val conf = min(1.0, fill) * (1 - min(1.0, abs(aspect - 1.586) / 1.586))
                if (best == null || conf > best.conf) best = Quad(c, conf)
            }
        }
        return best
    }

    // ---------------- lighting, sharpness, screen pattern ----------------
    class LightInfo(val gates: Int, val score: Double, val face: Double)

    fun lighting(l: Luma, fx: Int, fy: Int, fw: Int, fh: Int, frameBrightnessHistory: List<Double>): LightInfo {
        var sum = 0.0; var n = 0; var sat = 0; var left = 0.0; var nl = 0; var right = 0.0; var nr = 0
        var j = fy; while (j < fy + fh) { var i = fx; while (i < fx + fw) { val v = l.at(i, j); sum += v; n++; if (v >= 250) sat++; if (i < fx + fw / 2) { left += v; nl++ } else { right += v; nr++ }; i += 6 }; j += 6 }
        val face = if (n > 0) sum / n else 0.0
        var bs = 0.0; var bn = 0; var x = 0; while (x < l.w) { bs += l.at(x, 2) + l.at(x, l.h - 3); bn += 2; x += 40 }
        val border = if (bn > 0) bs / bn else face
        var g = 0
        if (face < 60) g = g or Pd.G_DARK
        if (face > 215 || sat.toDouble() / max(1, n) > 0.05) g = g or Pd.G_BRIGHT
        if (border - face > 45) g = g or Pd.G_BACKLIT
        val lm = if (nl > 0) left / nl else face; val rm = if (nr > 0) right / nr else face
        if (face > 1 && abs(lm - rm) / face > 0.35) g = g or Pd.G_UNEVEN
        if (frameBrightnessHistory.size >= 8) { val m = frameBrightnessHistory.average(); val sd = sqrt(frameBrightnessHistory.sumOf { (it - m) * (it - m) } / frameBrightnessHistory.size); if (m > 1 && sd / m > 0.06) g = g or Pd.G_TINT }
        val score = (1 - min(1.0, abs(face - 140) / 120.0)).coerceIn(0.0, 1.0) * (1 - min(1.0, abs(lm - rm) / max(face, 1.0)))
        return LightInfo(g, score.coerceIn(0.0, 1.0), face)
    }

    /** Variance of the Laplacian in a window, scaled to 0..1. */
    fun sharpness(l: Luma, x0: Int, y0: Int, w: Int, h: Int): Double {
        var s = 0.0; var s2 = 0.0; var n = 0
        var y = y0 + 1; while (y < y0 + h - 1) { var x = x0 + 1; while (x < x0 + w - 1) { val v = 4 * l.at(x, y) - l.at(x - 1, y) - l.at(x + 1, y) - l.at(x, y - 1) - l.at(x, y + 1); s += v; s2 += v.toDouble() * v; n++; x += 2 }; y += 2 }
        if (n == 0) return 0.0; val m = s / n; return ((s2 / n - m * m) / 120.0).coerceIn(0.0, 1.0)
    }

    /** A repeating pattern along a row of a flat region suggests a screen. Peak of the normalised autocorrelation at lags 3 to 12 px. */
    fun screenScore(l: Luma, x0: Int, y: Int, len: Int): Double {
        val v = DoubleArray(len) { l.at(x0 + it, y).toDouble() }; val m = v.average(); for (i in v.indices) v[i] -= m
        val e = v.sumOf { it * it }; if (e < 1e-6) return 0.0
        var best = 0.0
        for (lag in 3..12) { var s = 0.0; for (i in 0 until len - lag) s += v[i] * v[i + lag]; best = max(best, s / e) }
        return best.coerceIn(0.0, 1.0)
    }

    @Suppress("unused") private fun unusedAtan(a: Double, b: Double) = atan2(a, b)
}
