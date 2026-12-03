package app.kipimo.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Per-phone camera calibration for the pupillary distance tool.
 * A bank-size card (85.60 mm wide) is held at several distances measured with a tape. From the card's size in pixels the phone's focal length in pixels is found.
 * This is the same maths as pd::calibrate in the C++ backend (checked against it). The result replaces a guessed focal length and carries its own error.
 */
object PdCal {
    class Sample(val trueMm: Double, val sizePx: Double, val realMm: Double, val rNorm: Double = 0.0)
    class Profile(val phone: String, val modeSig: String, val fPx: Double, val k1: Double, val resid: Double, val lowAccuracy: Boolean, val day: Long, val expiresDays: Long = 90)

    /** The distances the wizard asks for, in mm, from the lens to the card. They span the window the PD tool uses. */
    val TARGETS_MM = listOf(300.0, 350.0, 400.0, 450.0)
    const val RESID_LIMIT = 0.02          // the profile is "low accuracy" above 2 % distance error
    const val EXPIRES_DAYS = 90L

    private fun median(v: List<Double>): Double { if (v.isEmpty()) return 0.0; val s = v.sorted(); val m = s.size / 2; return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2 }

    fun calibrate(phone: String, modeSig: String, s: List<Sample>, residLimit: Double, day: Long, expires: Long): Profile {
        if (s.size < 3) return Profile(phone, modeSig, 0.0, 0.0, 0.0, true, day, expires)
        val f = median(s.map { it.sizePx * it.trueMm / it.realMm })
        var num = 0.0; var den = 0.0
        for (x in s) { val model = f * x.realMm / x.trueMm; val rel = x.sizePx / model - 1; val r2 = x.rNorm * x.rNorm; num += rel * r2; den += r2 * r2 }
        val k1 = if (den > 1e-12) num / den else 0.0
        var ss = 0.0
        for (x in s) { val g = 1 + k1 * x.rNorm * x.rNorm; val pred = f * x.realMm / (x.sizePx / g); val e = (pred - x.trueMm) / x.trueMm; ss += e * e }
        val resid = sqrt(ss / s.size)
        return Profile(phone, modeSig, f, k1, resid, resid > residLimit, day, expires)
    }

    fun valid(p: Profile, modeSig: String, today: Long) = p.fPx > 0 && p.modeSig == modeSig && today - p.day <= p.expiresDays

    /**
     * The wizard measures the card at the image centre, so the first pass uses rNorm = 0. Where a card centre is off-axis, rNorm = image radius / f (second pass).
     * pts: (true distance mm, card width in px, card centre radius in px).
     */
    fun fit(phone: String, modeSig: String, pts: List<Triple<Double, Double, Double>>, day: Long, realMm: Double = Pd.CARD_W): Profile {
        val first = calibrate(phone, modeSig, pts.map { Sample(it.first, it.second, realMm, 0.0) }, RESID_LIMIT, day, EXPIRES_DAYS)
        if (first.fPx <= 0) return first
        return calibrate(phone, modeSig, pts.map { Sample(it.first, it.second, realMm, it.third / first.fPx) }, RESID_LIMIT, day, EXPIRES_DAYS)
    }

    /** Use the phone calibration over the device's own numbers only when it is good: within the limit and not expired for this camera mode. */
    fun usable(p: Profile?, modeSig: String, today: Long): Boolean = p != null && valid(p, modeSig, today) && !p.lowAccuracy

    /** Stored as one text field in the settings. ';' separates the parts because the camera mode text contains '|'. */
    fun encode(p: Profile): String = listOf(p.phone.replace(';', ' '), p.modeSig, p.fPx, p.k1, p.resid, p.lowAccuracy, p.day, p.expiresDays).joinToString(";")
    fun decode(s: String): Profile? {
        if (s.isEmpty()) return null
        return try {
            val a = s.split(";"); if (a.size != 8) return null
            val p = Profile(a[0], a[1], a[2].toDouble(), a[3].toDouble(), a[4].toDouble(), a[5].toBooleanStrict(), a[6].toLong(), a[7].toLong())
            if (p.fPx.isNaN() || p.fPx <= 0 || p.fPx > 20000 || abs(p.resid) > 1) null else p
        } catch (_: Exception) { null }
    }
    fun today(now: Long = System.currentTimeMillis()): Long = Math.floorDiv(now, 86_400_000L)
}
