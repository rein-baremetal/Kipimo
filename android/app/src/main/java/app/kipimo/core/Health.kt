package app.kipimo.core

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/** Port of backend/src/health.hpp. Cycle and pregnancy data never leave the phone, so this logic runs here and is checked against the C++ results. */
object Civil {
    fun toDays(y0: Int, m: Int, d: Int): Long {
        val y = if (m <= 2) y0 - 1 else y0
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era.toLong() * 146097 + doe - 719468
    }
    fun fromDays(z0: Long): Triple<Int, Int, Int> {
        val z = z0 + 719468
        val era = (if (z >= 0) z else z - 146096) / 146097
        val doe = (z - era * 146097).toInt()
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val y = yoe + era * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        return Triple((y + (if (m <= 2) 1 else 0)).toInt(), m, d)
    }
    fun weekday(days: Long): Int = (((days % 7) + 11) % 7).toInt()
    fun leap(y: Int) = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
    fun today(): Long = Math.floorDiv(System.currentTimeMillis() + java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()), 86_400_000L)
}

class CfgItem(val key: String, var status: String, var source: String, var text: String, var value: Double, val lo: Double, val hi: Double, val isText: Boolean)

/** Clinic configuration: every clinical number carries a status and a source. An invalid file falls back to the built-in defaults with a visible notice. */
class ClinicCfg(val items: List<CfgItem>, var version: String = "1.0.0", var notice: String = "") {
    fun get(k: String): Double = items.firstOrNull { it.key == k }?.value ?: 0.0
    fun find(k: String): CfgItem? = items.firstOrNull { it.key == k }
    fun status(k: String): String = find(k)?.status ?: ""
    fun copyItems(): List<CfgItem> = items.map { CfgItem(it.key, it.status, it.source, it.text, it.value, it.lo, it.hi, it.isText) }
    fun list(k: String): List<String> = find(k)?.text?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    fun register(): List<List<String>> = items.map { listOf(it.key, if (it.isText) it.text else trimNumber(it.value), it.status, it.source) }
    fun registerCsv(): String = "key,value,status,source\n" + register().joinToString("\n") { r -> r.joinToString(",") { c -> "\"" + c.replace("\"", "\"\"") + "\"" } }
    private fun trimNumber(v: Double) = if (v == floor(v)) v.toLong().toString() else v.toString()

    companion object {
        val STATUSES = listOf("placeholder", "published", "fitted-by-study", "clinic-approved")

        fun defaults(json: String): ClinicCfg {
            val o = JSONObject(json); val its = o.getJSONObject("items"); val out = ArrayList<CfgItem>()
            for (k in its.keys()) {
                val e = its.getJSONObject(k)
                if (e.has("text")) out.add(CfgItem(k, e.getString("status"), e.optString("source"), e.getString("text"), 0.0, 0.0, 0.0, true))
                else out.add(CfgItem(k, e.getString("status"), e.optString("source"), "", e.getDouble("value"), e.getDouble("min"), e.getDouble("max"), false))
            }
            return ClinicCfg(out, o.optString("config_version", "1.0.0"))
        }

        /** Never throws. Anything wrong returns the defaults with a notice. */
        fun load(defaultsJson: String, text: String): ClinicCfg {
            val base = defaults(defaultsJson)
            try {
                val j = JSONObject(text)
                if (j.optString("config_version").isEmpty()) throw IllegalArgumentException("missing config_version")
                val its = j.optJSONObject("items") ?: throw IllegalArgumentException("missing items")
                val c = ClinicCfg(base.copyItems(), j.getString("config_version"))
                for (k in its.keys()) {
                    val tgt = c.find(k) ?: throw IllegalArgumentException("unknown key $k")
                    val e = its.getJSONObject(k)
                    val st = e.optString("status"); if (st !in STATUSES) throw IllegalArgumentException("bad status for $k")
                    tgt.status = st; tgt.source = e.optString("source", tgt.source)
                    if (tgt.isText) { val t = e.optString("text"); if (t.isEmpty()) throw IllegalArgumentException("empty list $k"); tgt.text = t }
                    else {
                        if (!e.has("value")) throw IllegalArgumentException("bad value for $k")
                        val v = e.optDouble("value", Double.NaN); if (v.isNaN() || v < tgt.lo || v > tgt.hi) throw IllegalArgumentException("$k out of range")
                        tgt.value = v
                    }
                }
                return c
            } catch (e: Exception) { base.notice = "Clinic settings were not valid and built-in defaults are in use: " + (e.message ?: ""); return base }
        }
    }
}

// ---------------- cycle engine ----------------
object Ctx { const val HORMONAL = 1; const val POSTPARTUM = 2; const val BREASTFEEDING = 4; const val STOPPED_HORMONAL = 8; const val PERIMENOPAUSE = 16; const val EARLY_YEARS = 32; const val PREGNANT = 64 }

class Temp(val day: Long, val c: Double)
class CycleIn(val starts: List<Long>, val today: Long, val lhPos: List<Long> = emptyList(), val eggwhite: List<Long> = emptyList(), val bbt: List<Temp> = emptyList(), val ctx: Int = 0,
              val maxBleedDays: Int = 0, val heavyFlow: Boolean = false, val severePain: Boolean = false)

class CycleOut {
    var nCycles = 0; var nUsed = 0; var ignoredFuture = 0
    var lengths: List<Int> = emptyList()
    var median = 0.0; var sd = 0.0; var completeness = 1.0
    var status = ""; var reason = ""; var confidence = ""
    var hasNext = false; var nextLo = 0L; var nextHi = 0L; var nextC = 0L
    var hasOv = false; var ovLo = 0L; var ovHi = 0L
    var hasFw = false; var fwLo = 0L; var fwHi = 0L
    var late = false; var lateBy = 0L
    var ovConfirmed = false; var ovDay = 0L
    var lutealUsed = 14.0; var lutealSource = ""
    var lhSign = false; var lhLo = 0L; var lhHi = 0L; var mucusSign = false
    val flags = ArrayList<String>()
}

object Cycle {
    private fun med(v: List<Double>): Double { if (v.isEmpty()) return 0.0; val s = v.sorted(); val m = s.size / 2; return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2 }
    private fun sd(v: List<Double>): Double { if (v.size < 2) return 0.0; val m = v.sum() / v.size; return sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1)) }
    private fun rnd(x: Double): Long = floor(x + 0.5).toLong()

    /** Hindsight rule: bbt.days_high consecutive days at least bbt.rise above the mean of the days before them. Returns the day before the rise, or null. */
    fun bbtOvulation(all: List<Temp>, from: Long, to: Long, c: ClinicCfg): Long? {
        val t = HashMap<Long, Double>()
        for (x in all) if (x.c >= c.get("bbt.min_c") && x.c <= c.get("bbt.max_c")) t[x.day] = x.c
        val hiN = c.get("bbt.days_high").toInt(); val baseN = c.get("bbt.days_base").toInt()
        var d = from + baseN
        while (d + hiN - 1 <= to) {
            var s = 0.0; var ok = true
            for (k in 1..baseN) { val v = t[d - k]; if (v == null) { ok = false; break }; s += v }
            if (ok) {
                val base = s / baseN
                for (k in 0 until hiN) { val v = t[d + k]; if (v == null || v < base + c.get("bbt.rise") - 1e-9) { ok = false; break } }
                if (ok) return d - 1
            }
            d++
        }
        return null
    }

    fun predict(inp: CycleIn, c: ClinicCfg): CycleOut {
        val o = CycleOut()
        val st = inp.starts.filter { if (it > inp.today) { o.ignoredFuture++; false } else true }.distinct().sorted()
        val raw = ArrayList<Double>(); var excluded = 0
        for (i in 1 until st.size) { val l = st[i] - st[i - 1]; if (l < 10 || l > 120) { excluded++; continue }; raw.add(l.toDouble()) }
        val usual = med(raw); val lens = ArrayList<Double>()
        for (l in raw) { val k = l / (if (usual > 0) usual else 1.0); if (k >= 1.6 && abs(k - floor(k + 0.5)) < 0.25) { excluded++; continue }; lens.add(l) }
        o.nCycles = lens.size
        val hn = c.get("cycle.history_n").toInt()
        val recent = lens.takeLast(minOf(hn, lens.size))
        val m0 = med(recent); val od = c.get("cycle.outlier_days")
        var kept = recent.filter { abs(it - m0) <= od }; if (kept.isEmpty()) kept = recent
        o.nUsed = kept.size; o.lengths = recent.map { it.toInt() }
        o.median = med(kept); o.sd = sd(kept)
        o.completeness = if (lens.size + excluded > 0) lens.size.toDouble() / (lens.size + excluded) else 1.0
        if (excluded > 0) o.flags.add("missed_or_split_cycles")
        if (o.ignoredFuture > 0) o.flags.add("future_entries_ignored")
        if (inp.ctx and Ctx.PREGNANT != 0) { o.status = "suppressed"; o.reason = "context"; return o }
        if (st.isEmpty() || o.nCycles < c.get("cycle.min_cycles_predict").toInt()) { o.status = "not_enough_data"; o.reason = "too_few"; return o }
        val last = st.last()
        val w = max(c.get("cycle.range_min_half"), c.get("cycle.z") * o.sd)
        val cen = last.toDouble() + o.median
        o.hasNext = true; o.nextC = rnd(cen); o.nextLo = floor(cen - w).toLong(); o.nextHi = ceil(cen + w).toLong()
        o.confidence = if (o.nUsed >= c.get("cycle.good_n").toInt() && o.sd <= c.get("cycle.good_sd")) "Good" else if (o.nUsed >= c.get("cycle.min_cycles_fertile").toInt() && o.sd <= c.get("cycle.irregular_sd")) "Fair" else "Low"
        if (inp.today > o.nextHi + c.get("cycle.late_days").toLong()) { o.late = true; o.lateBy = inp.today - o.nextHi }
        val lut = ArrayList<Double>()
        for (i in 1 until st.size) { val d = bbtOvulation(inp.bbt, st[i - 1], st[i] - 1, c); if (d != null) { val l = (st[i] - d).toDouble(); if (l >= 8 && l <= 20) lut.add(l) } }
        o.lutealUsed = c.get("cycle.luteal"); o.lutealSource = "config"
        if (lut.size >= 2) { o.lutealUsed = med(lut); o.lutealSource = "own" }
        val d = bbtOvulation(inp.bbt, last, inp.today, c)
        if (d != null) { o.ovConfirmed = true; o.ovDay = d }
        for (l in inp.lhPos) if (l >= last && l <= inp.today) { o.lhSign = true; o.lhLo = l + 1; o.lhHi = l + 2 }
        for (e in inp.eggwhite) if (e >= last && e <= inp.today) o.mucusSign = true
        if (inp.maxBleedDays > c.get("cycle.flag_bleed_days")) o.flags.add("long_bleeding")
        var odd = 0; var cnt = 0
        for (i in (if (lens.size > 3) lens.size - 3 else 0) until lens.size) { cnt++; if (lens[i] < c.get("cycle.flag_short") || lens[i] > c.get("cycle.flag_long")) odd++ }
        if (cnt >= 2 && odd >= 2) o.flags.add("repeated_atypical_cycles")
        if (inp.today - last > c.get("cycle.flag_amenorrhea").toLong() && (inp.ctx and (Ctx.BREASTFEEDING or Ctx.POSTPARTUM or Ctx.PREGNANT)) == 0) o.flags.add("no_period_90_days")
        if (inp.heavyFlow) o.flags.add("very_heavy_flow")
        if (inp.severePain) o.flags.add("severe_pain")
        val sup = inp.ctx and (Ctx.HORMONAL or Ctx.POSTPARTUM or Ctx.BREASTFEEDING or Ctx.STOPPED_HORMONAL or Ctx.PERIMENOPAUSE or Ctx.EARLY_YEARS)
        if (sup != 0) { o.status = "suppressed"; o.reason = "context"; return o }
        if (o.nCycles < c.get("cycle.min_cycles_fertile").toInt()) { o.status = "not_enough_regular_data"; o.reason = "too_few"; return o }
        if (o.sd > c.get("cycle.irregular_sd")) { o.status = "not_enough_regular_data"; o.reason = "irregular_sd"; return o }
        if (o.median < c.get("cycle.typical_min") || o.median > c.get("cycle.typical_max")) { o.status = "not_enough_regular_data"; o.reason = "atypical_length"; return o }
        val ow = sqrt((c.get("cycle.z") * o.sd) * (c.get("cycle.z") * o.sd) + c.get("cycle.luteal_half") * c.get("cycle.luteal_half"))
        val ov = o.nextC - o.lutealUsed
        o.hasOv = true; o.ovLo = floor(ov - ow).toLong(); o.ovHi = ceil(ov + ow).toLong()
        o.hasFw = true; o.fwLo = o.ovLo - c.get("cycle.fertile_before").toLong(); o.fwHi = o.ovHi + c.get("cycle.fertile_after").toLong()
        o.status = "ok"
        return o
    }

    /** Future dates ignored, old dates flagged, clock moved backwards, duplicates. */
    fun checkEntry(day: Long, today: Long, lastSeenClock: Long, existing: Collection<Long>, c: ClinicCfg): String = when {
        today < lastSeenClock -> "clock_backwards"
        day > today -> "future_ignored"
        existing.contains(day) -> "duplicate"
        today - day > c.get("cycle.backdate_days").toLong() -> "backdated_flag"
        else -> "ok"
    }
    fun tempPlausible(v: Double, c: ClinicCfg) = v >= c.get("bbt.min_c") && v <= c.get("bbt.max_c")
}

// ---------------- pregnancy engine ----------------
class PregIn(val today: Long, val lmp: Long? = null, val scanDay: Long? = null, val scanGaDays: Int = 0)
class PregOut {
    var valid = false; var why = ""; var method = ""
    var due = 0L; var start = 0L; var gaDays = 0; var weeks = 0; var days = 0; var trimester = 0; var month = 0; var daysToDue = 0; var diffDays = 0
    var redated = false; var nextAncWeek = 0; var nextAncDay = 0L; var ancWeeks: List<Int> = emptyList()
}

object Preg {
    fun redateThreshold(ga: Int, c: ClinicCfg): Int = when { ga <= 62 -> c.get("preg.redate_a"); ga <= 111 -> c.get("preg.redate_b"); ga <= 153 -> c.get("preg.redate_c"); ga <= 195 -> c.get("preg.redate_d"); else -> c.get("preg.redate_e") }.toInt()

    fun calc(inp: PregIn, c: ClinicCfg): PregOut {
        val o = PregOut(); val term = c.get("preg.term_days").toInt()
        val lmp = inp.lmp; val sd = inp.scanDay
        if (lmp == null && sd == null) { o.why = "no_date"; return o }
        if (lmp != null && lmp > inp.today) { o.why = "future_lmp"; return o }
        if (sd != null && (inp.scanGaDays < 0 || inp.scanGaDays > term || sd > inp.today)) { o.why = "bad_scan"; return o }
        if (lmp != null && sd == null) { o.start = lmp; o.method = "lmp" }
        else if (lmp == null && sd != null) { o.start = sd - inp.scanGaDays; o.method = "scan" }
        else {
            val lmpGa = sd!! - lmp!!
            o.diffDays = abs(lmpGa - inp.scanGaDays).toInt()
            if (o.diffDays > redateThreshold(inp.scanGaDays, c)) { o.start = sd - inp.scanGaDays; o.method = "scan"; o.redated = true } else { o.start = lmp; o.method = "lmp" }
        }
        o.due = o.start + term
        o.gaDays = (inp.today - o.start).toInt()
        if (o.gaDays < 0 || o.gaDays > term + 21) { o.why = "implausible_ga"; return o }
        o.valid = true
        o.weeks = o.gaDays / 7; o.days = o.gaDays % 7
        o.trimester = if (o.gaDays < c.get("preg.tri2_days")) 1 else if (o.gaDays < c.get("preg.tri3_days")) 2 else 3
        o.month = floor(o.gaDays / 30.4375).toInt() + 1
        o.daysToDue = (o.due - inp.today).toInt()
        o.ancWeeks = (1..8).map { c.get("preg.anc$it").toInt() }
        for (w in o.ancWeeks) if (w * 7 >= o.gaDays) { o.nextAncWeek = w; o.nextAncDay = o.start + w * 7; break }
        return o
    }

    /** Any one ticked sign means "go to a health facility today". The list comes from the config and a clinician confirms it. */
    fun dangerAny(ticked: Collection<String>, list: Collection<String>): Boolean = ticked.any { it in list }
}
