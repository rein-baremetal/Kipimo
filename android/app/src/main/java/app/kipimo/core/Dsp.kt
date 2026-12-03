package app.kipimo.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Pure Kotlin signal processing, a line-by-line port of the prototype's DSP block. No Android imports, so it unit-tests on the JVM. */
object Dsp {
    fun clamp(x: Double, a: Double, b: Double): Double = max(a, min(b, x))
    fun mean(a: DoubleArray): Double { if (a.isEmpty()) return 0.0; var s = 0.0; for (v in a) s += v; return s / a.size }
    fun mean(a: List<Double>): Double { if (a.isEmpty()) return 0.0; var s = 0.0; for (v in a) s += v; return s / a.size }
    fun std(a: DoubleArray): Double {
        if (a.size < 2) return 0.0
        val m = mean(a); var s = 0.0
        for (v in a) s += (v - m) * (v - m)
        return sqrt(s / (a.size - 1))
    }
    fun rms(a: DoubleArray): Double { if (a.isEmpty()) return 0.0; var s = 0.0; for (v in a) s += v * v; return sqrt(s / a.size) }
    fun median(a: DoubleArray): Double {
        if (a.isEmpty()) return 0.0
        val b = a.copyOf(); b.sort()
        val m = b.size shr 1
        return if (b.size % 2 == 1) b[m] else (b[m - 1] + b[m]) / 2
    }
    fun median(a: List<Double>): Double = median(a.toDoubleArray())

    /** RBJ biquad, 2nd order. type is "lp" or "hp". */
    class Biquad(type: String, fs: Double, f0: Double, q: Double = Math.sqrt(0.5)) {
        val b0: Double; val b1: Double; val b2: Double; val a1: Double; val a2: Double
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        init {
            val w = 2 * PI * f0 / fs; val c = cos(w); val s = sin(w); val al = s / (2 * q)
            val nb0: Double; val nb1: Double
            if (type == "lp") { nb0 = (1 - c) / 2; nb1 = 1 - c } else { nb0 = (1 + c) / 2; nb1 = -(1 + c) }
            val a0 = 1 + al
            b0 = nb0 / a0; b1 = nb1 / a0; b2 = nb0 / a0; a1 = -2 * c / a0; a2 = (1 - al) / a0
        }
        fun step(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }
    }

    /** Causal band-pass (two HP + two LP) for live display. */
    class BpStream(fs: Double, f1: Double, f2: Double) {
        private val hp = arrayOf(Biquad("hp", fs, f1), Biquad("hp", fs, f1))
        private val lp = arrayOf(Biquad("lp", fs, f2), Biquad("lp", fs, f2))
        fun step(x: Double): Double {
            var y = x
            for (k in hp) y = k.step(y)
            for (k in lp) y = k.step(y)
            return y
        }
    }

    /** Zero-phase band-pass for the final estimate. */
    fun bandpass(x: DoubleArray, fs: Double, f1: Double, f2: Double): DoubleArray {
        val m = mean(x)
        val z = DoubleArray(x.size) { x[it] - m }
        fun run(a: DoubleArray): DoubleArray { val f = BpStream(fs, f1, f2); return DoubleArray(a.size) { f.step(a[it]) } }
        val y = run(z)
        y.reverse()
        val r = run(y)
        r.reverse()
        return r
    }

    fun resample(ts: DoubleArray, v: DoubleArray, fs: Double): DoubleArray {
        val n = ts.size
        if (n < 2) return DoubleArray(0)
        val dt = 1000.0 / fs
        val out = ArrayList<Double>()
        var j = 0
        var t = ts[0]
        while (t <= ts[n - 1]) {
            while (j < n - 2 && ts[j + 1] < t) j++
            val a = ts[j]; val b = ts[j + 1]
            val u = if (b > a) (t - a) / (b - a) else 0.0
            out.add(v[j] + (v[j + 1] - v[j]) * clamp(u, 0.0, 1.0))
            t += dt
        }
        return out.toDoubleArray()
    }

    class Peak(val f: Double, val share: Double, val p: Double, val pw: Double)

    /** Spectral peak by direct DFT on a fine grid, Hann window, parabolic refinement. */
    fun peak(x: DoubleArray, fs: Double, f1: Double, f2: Double, df: Double): Peak {
        val n = x.size
        if (n < 8) return Peak(0.0, 0.0, 0.0, 0.0)
        val m = mean(x)
        val w = DoubleArray(n) { (x[it] - m) * (0.5 - 0.5 * cos(2 * PI * it / (n - 1))) }
        val fl = ArrayList<Double>(); val pl = ArrayList<Double>()
        var tot = 0.0; var bi = 0
        var f = f1
        while (f <= f2 + 1e-9) {
            var re = 0.0; var im = 0.0
            val om = 2 * PI * f / fs
            for (i in 0 until n) { re += w[i] * cos(om * i); im += w[i] * sin(om * i) }
            val p = re * re + im * im
            fl.add(f); pl.add(p); tot += p
            if (p > pl[bi]) bi = pl.size - 1
            f += df
        }
        var f0 = fl[bi]
        if (bi > 0 && bi < pl.size - 1) {
            val a = pl[bi - 1]; val b = pl[bi]; val c = pl[bi + 1]; val d = a - 2 * b + c
            if (d < 0) f0 += df * 0.5 * (a - c) / d
        }
        val lobe = 2 * fs / n
        var lp = 0.0
        for (i in fl.indices) if (abs(fl[i] - fl[bi]) <= lobe + 1e-9) lp += pl[i]
        return Peak(f0, if (tot > 0) lp / tot else 0.0, pl[bi], tot / max(1, pl.size))
    }

    class Auto(val f: Double, val r: Double)

    /** Normalised autocorrelation period estimate. */
    fun autoperiod(x: DoubleArray, fs: Double, f1: Double, f2: Double): Auto {
        val n = x.size
        val lo = max(2, floor(fs / f2).toInt()); val hi = min(n - 2, ceil(fs / f1).toInt())
        if (hi <= lo + 2) return Auto(0.0, 0.0)
        val m = mean(x)
        val z = DoubleArray(n) { x[it] - m }
        var e0 = 0.0
        for (v in z) e0 += v * v
        if (e0 == 0.0) return Auto(0.0, 0.0)
        val r = DoubleArray(hi + 2)
        for (l in lo - 1..hi + 1) {
            var s = 0.0
            var i = 0
            while (i + l < n) { s += z[i] * z[i + l]; i++ }
            r[l] = s / e0 * n / (n - l)
        }
        var best = lo; var bv = -9.0
        for (l in lo..hi) if (r[l] > bv && r[l] >= r[l - 1] && r[l] >= r[l + 1]) { bv = r[l]; best = l }
        if (bv < -8) return Auto(0.0, 0.0)
        var l0 = best.toDouble()
        val a = r[best - 1]; val b = r[best]; val c = r[best + 1]; val d = a - 2 * b + c
        if (d < 0) l0 += 0.5 * (a - c) / d
        return Auto(fs / l0, bv)
    }

    class Pca(val v: DoubleArray, val proj: DoubleArray, val share: Double)

    /** Dominant axis of a 3-axis signal (power iteration on the covariance). */
    fun pca3(X: DoubleArray, Y: DoubleArray, Z: DoubleArray): Pca {
        val n = X.size
        val mx = mean(X); val my = mean(Y); val mz = mean(Z)
        var a = 0.0; var b = 0.0; var c = 0.0; var d = 0.0; var e = 0.0; var f = 0.0
        for (i in 0 until n) {
            val x = X[i] - mx; val y = Y[i] - my; val z = Z[i] - mz
            a += x * x; b += x * y; c += x * z; d += y * y; e += y * z; f += z * z
        }
        var v = doubleArrayOf(0.58, 0.58, 0.58)
        var L = 0.0
        for (k in 0 until 40) {
            val u0 = a * v[0] + b * v[1] + c * v[2]
            val u1 = b * v[0] + d * v[1] + e * v[2]
            val u2 = c * v[0] + e * v[1] + f * v[2]
            L = hypot(hypot(u0, u1), u2)
            if (L == 0.0) L = 1.0
            v = doubleArrayOf(u0 / L, u1 / L, u2 / L)
        }
        val tr = if (a + d + f == 0.0) 1.0 else a + d + f
        val proj = DoubleArray(n) { (X[it] - mx) * v[0] + (Y[it] - my) * v[1] + (Z[it] - mz) * v[2] }
        return Pca(v, proj, clamp(L / tr, 0.0, 1.0))
    }

    fun risingCount(x: DoubleArray, fs: Double): Int {
        val s = std(x); val h = s * 0.15
        var st = -1; var c = 0; var last = -1e9
        for (i in x.indices) {
            if (st <= 0 && x[i] > h) {
                if (st < 0 || i - last > fs * 0.25) { c++; last = i.toDouble() }
                st = 1
            } else if (x[i] < -h) st = 0
        }
        return max(0, c)
    }

    class Timing(val hz: Double, val jit: Double, val q: Double, val rq: Double, val jq: Double)

    /** Sample timing quality from raw timestamps (ms). */
    fun timing(ts: DoubleArray, target: Double): Timing {
        val n = ts.size
        if (n < 4) return Timing(0.0, 1.0, 0.0, 0.0, 0.0)
        val d = DoubleArray(n - 1) { ts[it + 1] - ts[it] }
        val md = median(d)
        val hz = 1000 / md
        val kept = d.filter { it < md * 4 }.toDoubleArray()
        val jit = std(kept) / md
        val rq = clamp(hz / (target * 0.8), 0.0, 1.0)
        val jq = clamp(1.25 - jit * 2.5, 0.0, 1.0)
        return Timing(hz, jit, rq * 0.5 + jq * 0.5, rq, jq)
    }

    // ---------------- Breathing rate from chest motion ----------------
    class RR(
        val rate: Double, val unc: Double, val sqi: Double, val W: Double, val why: String? = null,
        val from: String = "", val axis: DoubleArray? = null,
        val ac: Double = 0.0, val peaks: Double = 0.0, val share: Double = 0.0, val amp: Double = 0.0,
        val hz: Double = 0.0, val ampQ: Double = 0.0, val sig: DoubleArray? = null,
    )

    fun analyseRR(ts: DoubleArray, ax: DoubleArray, ay: DoubleArray, az: DoubleArray, gx: DoubleArray?, gy: DoubleArray?, gz: DoubleArray?, hzTarget: Double, tier: Double): RR {
        if (ts.size < 30) return RR(0.0, 99.0, 0.0, 0.0, "short")
        val W = (ts[ts.size - 1] - ts[0]) / 1000
        val fs = 25.0; val F1 = 0.1; val F2 = 1.5
        if (W < 8) return RR(0.0, 99.0, 0.0, W, "short")
        val tm = timing(ts, hzTarget)
        val A = arrayOf(resample(ts, ax, fs), resample(ts, ay, fs), resample(ts, az, fs))
        val n = min(A[0].size, min(A[1].size, A[2].size))
        if (n < fs * 8) return RR(0.0, 99.0, 0.0, W, "short")
        val pa = pca3(A[0].copyOf(n), A[1].copyOf(n), A[2].copyOf(n))
        class Cand(val k: String, val x: DoubleArray) { lateinit var core: DoubleArray; lateinit var bp: DoubleArray; lateinit var pk: Peak; lateinit var ac: Auto; var amp = 0.0 }
        val cand = ArrayList<Cand>()
        cand.add(Cand("accel", pa.proj))
        if (gx != null && gy != null && gz != null && gx.size == ts.size) {
            val G = arrayOf(resample(ts, gx, fs), resample(ts, gy, fs), resample(ts, gz, fs))
            val m = min(n, G[0].size)
            if (m >= fs * 8) { val pg = pca3(G[0].copyOf(m), G[1].copyOf(m), G[2].copyOf(m)); cand.add(Cand("gyro", pg.proj)) }
        }
        val sd0 = std(pa.proj)
        for (c in cand) {
            c.bp = bandpass(c.x, fs, F1, F2)
            val trim = floor(fs * 1.5).toInt()
            val core = if (c.bp.size > 2 * trim) c.bp.copyOfRange(trim, c.bp.size - trim) else c.bp
            c.core = if (core.size > fs * 5) core else c.bp
            c.pk = peak(c.core, fs, F1, F2, 0.01)
            c.ac = autoperiod(c.core, fs, F1, F2)
            c.amp = rms(c.core)
        }
        cand.sortByDescending { it.pk.share }
        val best = cand[0]; val pk = best.pk; val ac = best.ac
        var fused = pk.f; var fusedFrom = "spectrum"
        if (cand.size > 1) {
            val o2 = cand[1]
            if (abs(o2.pk.f - pk.f) / pk.f < 0.1 && o2.pk.share > 0.2) {
                fused = (pk.f * pk.share + o2.pk.f * o2.pk.share) / (pk.share + o2.pk.share); fusedFrom = "accel+gyro"
            }
        }
        val cnt = risingCount(best.core, fs)
        val fpk = cnt / (best.core.size / fs)
        val agree = if (ac.f != 0.0) abs(ac.f - fused) / fused else 1.0
        val agreeP = if (fpk != 0.0) abs(fpk - fused) / fused else 1.0
        val shareQ = clamp((pk.share - 0.12) / 0.38, 0.0, 1.0)
        val agQ = clamp(1 - (agree - 0.06) / 0.2, 0.0, 1.0)
        val pkQ = clamp(1 - (agreeP - 0.1) / 0.25, 0.0, 1.0)
        val ampQ = clamp((best.amp - 0.002) / 0.006, 0.0, 1.0)
        val motQ = clamp((best.amp / (if (sd0 == 0.0) 1.0 else sd0) - 0.15) / 0.35, 0.0, 1.0)
        var sqi = (0.34 * shareQ + 0.22 * agQ + 0.1 * pkQ + 0.14 * motQ + 0.2 * tm.q) * (0.4 + 0.6 * ampQ)
        if (agree > 0.25 && agreeP > 0.25) sqi = min(sqi, 0.45)
        val res = 60 / max(W, 1.0)
        val dis = min(abs(ac.f - fused), abs(fpk - fused)) * 60
        val unc = max(0.6, sqrt(res * res + dis * dis)) * (0.5 + 0.5 * tier)
        return RR(60 * fused, unc, clamp(sqi, 0.0, 1.0), W, null, fusedFrom, pa.v, ac.f * 60, fpk * 60, pk.share, best.amp, tm.hz, ampQ, best.bp)
    }

    // ---------------- Tremor ----------------
    class Tremor(val f: Double, val rmsG: Double, val share: Double, val present: Boolean, val sqi: Double, val hz: Double, val unc: Double, val W: Double, val why: String? = null)

    fun analyseTremor(ts: DoubleArray, ax: DoubleArray, ay: DoubleArray, az: DoubleArray, hzTarget: Double, tier: Double): Tremor {
        if (ts.size < 30) return Tremor(0.0, 0.0, 0.0, false, 0.0, 0.0, 0.0, 0.0, "short")
        val W = (ts[ts.size - 1] - ts[0]) / 1000
        val tm = timing(ts, hzTarget)
        if (W < 3) return Tremor(0.0, 0.0, 0.0, false, 0.0, tm.hz, 0.0, W, "short")
        val fs = min(50.0, max(25.0, Math.round(if (tm.hz.isFinite() && tm.hz > 0) tm.hz else 50.0).toDouble()))
        val A = arrayOf(resample(ts, ax, fs), resample(ts, ay, fs), resample(ts, az, fs))
        val n = min(A[0].size, min(A[1].size, A[2].size))
        val hi = min(14.0, fs * 0.45)
        val H = Array(3) { bandpass(A[it].copyOf(n), fs, 1.5, hi) }
        val p = pca3(H[0], H[1], H[2])
        val trim = floor(fs * 0.5).toInt()
        val x = p.proj.copyOfRange(trim, n - trim)
        val pk = peak(x, fs, 3.0, 12.0, 0.05)
        val r = rms(x) / 9.81
        val slowAll = ArrayList<Double>()
        for (k in 0 until 3) for (v in bandpass(A[k].copyOf(n), fs, 0.2, 1.4)) slowAll.add(v)
        val slowRms = rms(slowAll.toDoubleArray()) / 9.81
        val motQ = clamp(1 - (slowRms / max(r, 1e-4) - 1.5) / 3, 0.0, 1.0)
        val rateQ = clamp((tm.hz - 25) / 15, 0.0, 1.0)
        val present = r >= 0.004
        val shareQ = if (present) clamp((pk.share - 0.1) / 0.3, 0.0, 1.0) else 1.0
        val sqi = clamp((0.4 * shareQ + 0.3 * motQ + 0.3 * min(rateQ, tm.q + 0.2)) * (if (tm.hz < 25) 0.5 else 1.0), 0.0, 1.0)
        return Tremor(pk.f, r, pk.share, present, sqi, tm.hz, max(0.1, 1 / W) * tier, W)
    }

    class Basis(val u: DoubleArray, val e1: DoubleArray, val e2: DoubleArray, val gm: Double)

    fun horizBasis(g: DoubleArray): Basis {
        val gm = hypot(hypot(g[0], g[1]), g[2]).let { if (it == 0.0) 1.0 else it }
        val u = DoubleArray(3) { g[it] / gm }
        var e1 = if (abs(u[0]) < 0.8) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0)
        val dp = e1[0] * u[0] + e1[1] * u[1] + e1[2] * u[2]
        e1 = DoubleArray(3) { e1[it] - dp * u[it] }
        val l = hypot(hypot(e1[0], e1[1]), e1[2]).let { if (it == 0.0) 1.0 else it }
        e1 = DoubleArray(3) { e1[it] / l }
        val e2 = doubleArrayOf(u[1] * e1[2] - u[2] * e1[1], u[2] * e1[0] - u[0] * e1[2], u[0] * e1[1] - u[1] * e1[0])
        return Basis(u, e1, e2, gm)
    }

    // ---------------- Standing sway ----------------
    class Sway(val rms: Double, val score: Int, val f: Double, val sqi: Double, val hz: Double, val W: Double, val gm: Double, val cx: DoubleArray, val cy: DoubleArray, val why: String? = null)

    fun analyseSway(ts: DoubleArray, ax: DoubleArray, ay: DoubleArray, az: DoubleArray, hzTarget: Double): Sway {
        val empty = DoubleArray(0)
        if (ts.size < 30) return Sway(0.0, 0, 0.0, 0.0, 0.0, 0.0, 9.81, empty, empty, "short")
        val W = (ts[ts.size - 1] - ts[0]) / 1000
        val tm = timing(ts, hzTarget)
        if (W < 3) return Sway(0.0, 0, 0.0, 0.0, tm.hz, W, 9.81, empty, empty, "short")
        val fs = 25.0
        val A = arrayOf(resample(ts, ax, fs), resample(ts, ay, fs), resample(ts, az, fs))
        val n = min(A[0].size, min(A[1].size, A[2].size))
        val g = doubleArrayOf(mean(A[0].copyOf(n)), mean(A[1].copyOf(n)), mean(A[2].copyOf(n)))
        val hb = horizBasis(g)
        val X = DoubleArray(n) { A[0][it] * hb.e1[0] + A[1][it] * hb.e1[1] + A[2][it] * hb.e1[2] }
        val Y = DoubleArray(n) { A[0][it] * hb.e2[0] + A[1][it] * hb.e2[1] + A[2][it] * hb.e2[2] }
        val bx = bandpass(X, fs, 0.3, 3.0); val by = bandpass(Y, fs, 0.3, 3.0)
        val trim = floor(fs * 0.7).toInt()
        val cx = bx.copyOfRange(trim, n - trim); val cy = by.copyOfRange(trim, n - trim)
        val r = hypot(rms(cx), rms(cy))
        val mX = mean(X); val mY = mean(Y)
        val fast = rms(DoubleArray(n) { X[it] - bx[it] - mX }) + rms(DoubleArray(n) { Y[it] - by[it] - mY })
        @Suppress("UNUSED_VARIABLE") val unused = fast
        val tilt = DoubleArray(n) { A[0][it] * hb.u[0] + A[1][it] * hb.u[1] + A[2][it] * hb.u[2] }
        val tiltDrift = std(tilt) / hb.gm
        val walkQ = clamp(1 - (r - 0.8) / 1.2, 0.0, 1.0)
        val tiltQ = clamp(1 - (tiltDrift - 0.02) / 0.08, 0.0, 1.0)
        val sqi = clamp(min(0.4 * walkQ + 0.3 * tiltQ + 0.3 * tm.q, 0.25 + 0.75 * walkQ), 0.0, 1.0)
        val px = peak(cx, fs, 0.3, 3.0, 0.02)
        return Sway(r, Math.round(clamp(r / 0.25, 0.0, 1.0) * 100).toInt(), px.f, sqi, tm.hz, W, hb.gm, cx, cy)
    }

    // ---------------- Audio envelope events ----------------
    class Env(val t: Double, val v: Double, val c: Int = 0)
    class EnvStats(val floorDb: Double, val peakDb: Double)

    private fun db(x: Double) = 20 * log10(max(x, 1e-5))
    fun envStats(env: List<Env>): EnvStats {
        val v = DoubleArray(env.size) { env[it].v }
        return EnvStats(db(median(v)), db(if (v.isEmpty()) 0.0 else v.max()))
    }
    fun floorQuality(floorDb: Double) = clamp((-30 - floorDb) / 25, 0.0, 1.0)

    class Cough(val t: Double, val len: Double, val p: Double)

    fun detectCoughs(env: List<Env>, floorLin: Double): List<Cough> {
        val thr = max(floorLin * 4, 0.02)
        val out = ArrayList<Cough>()
        var onT = -1.0; var onP = 0.0; var onE = 0.0; var on = false
        var last = -1e9
        for (e in env) {
            if (e.v > thr) {
                if (!on) {
                    if (e.t - last < 400) continue
                    on = true; onT = e.t; onP = e.v
                }
                onP = max(onP, e.v); onE = e.t
            } else if (on) {
                val len = onE - onT
                if (len >= 70 && len <= 1200) out.add(Cough(onT, len, onP))
                last = e.t; on = false
            }
        }
        if (on) { val len = onE - onT; if (len >= 70 && len <= 1200) out.add(Cough(onT, len, onP)) }
        return out
    }

    class Blow(val area: Double, val pk: Double, val dur: Double)

    fun blowIndex(env: List<Env>, floorLin: Double): Blow {
        var area = 0.0; var pk = 0.0; var dur = 0.0
        for (i in 1 until env.size) {
            val dt = (env[i].t - env[i - 1].t) / 1000
            val v = max(0.0, env[i].v - floorLin * 1.5)
            area += v * dt; pk = max(pk, env[i].v)
            if (v > 0.3 * max(0.05, pk)) dur += dt
        }
        return Blow(area, pk, dur)
    }

    // ---------------- Mosquito wingbeat ----------------
    const val MZ_LO = 250.0
    const val MZ_HI = 1000.0

    class MzHit(val f: Double, val snr: Double)

    /** spec = dB per FFT bin. skip = frequencies to ignore (our own counter tone). */
    fun mzPeak(spec: FloatArray, binHz: Double, skip: DoubleArray?): MzHit? {
        val k0 = ceil(MZ_LO / binHz).toInt(); val k1 = floor(MZ_HI / binHz).toInt()
        val band = ArrayList<Double>()
        var bk = -1; var bv = -1e9
        for (k in k0..k1) {
            if (k + 1 >= spec.size) break
            val f = k * binHz
            if (skip != null && skip.any { abs(f - it) < 45 }) continue
            band.add(spec[k].toDouble())
            if (spec[k] > bv) { bv = spec[k].toDouble(); bk = k }
        }
        if (bk < 1 || band.size < 8) return null
        val fl = median(band)
        val snr = bv - fl
        if (snr < 14) return null
        val a = spec[bk - 1].toDouble(); val b = spec[bk].toDouble(); val c = spec[bk + 1].toDouble(); val d = a - 2 * b + c
        var f = bk * binHz
        if (d < 0) f += binHz * 0.5 * (a - c) / d
        return MzHit(f, snr)
    }

    class MzTrack {
        private val h = ArrayList<Double>()
        fun push(p: MzHit?): Double? {
            h.add(p?.f ?: 0.0)
            if (h.size > 12) h.removeAt(0)
            val v = h.filter { it > 0 }
            if (v.size < 6) return null
            val m = median(v)
            val ok = v.filter { abs(it - m) <= 25 }
            return if (ok.size >= 6) median(ok) else null
        }
        fun reset() = h.clear()
    }

    /** Radix-2 FFT magnitude in dBFS, Hann windowed. n must be a power of two. Returns n/2+1 bins. */
    fun spectrumDb(samples: FloatArray, n: Int): FloatArray {
        val re = DoubleArray(n); val im = DoubleArray(n)
        for (i in 0 until n) re[i] = (if (i < samples.size) samples[i].toDouble() else 0.0) * (0.5 - 0.5 * cos(2 * PI * i / (n - 1)))
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val tr = re[i]; re[i] = re[j]; re[j] = tr; val ti = im[i]; im[i] = im[j]; im[j] = ti }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
        return FloatArray(n / 2 + 1) { (20 * log10(max(hypot(re[it], im[it]) / (n / 4.0), 1e-9))).toFloat() }
    }
}
