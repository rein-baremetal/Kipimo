package app.kipimo.core

import java.util.Calendar
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val DAY_MS = 86_400_000L

data class Person(
    val id: Int, val name: String, val g: Int, val c: Int, val s: Int = 0,
    val cons: Boolean = false, val tmp: Boolean = false, val cgName: String = "", val cgPhone: String = "", val shareCycle: Boolean = false,
)

data class Reading(
    val id: Int, val pid: Int, val tool: String, val big: String, val unit: String, val lvl: String, val lab: String,
    val ts: Long, val rows: List<Pair<String, String>> = emptyList(), val q: Int? = null, val tier: String? = null,
    val hz: Double? = null, val skin: Int = 0, val refv: Double? = null, val sym: List<String> = emptyList(),
    val note: String = "", val src: String = "live", val rev: Boolean = false, val meta: Map<String, String> = emptyMap(),
)

data class Dose(val t: String, val u: Double)
data class Med(val id: Int, val pid: Int, val name: String, val rx: String, val doses: List<Dose>, val days: Int, val day: Int, val start: Long = 0L)
data class Facility(val name: String, val phone: String)

data class Probe(val ts: Long, val camOk: Boolean, val torch: Boolean, val ae: Boolean, val awb: Boolean, val fps: Double, val w: Int, val h: Int,
                 val accelOk: Boolean, val accelHz: Int, val gyro: Boolean, val micOk: Boolean, val floorDb: Int, val tier: String, val err: String = "")

data class Prefs(
    val tier: String = "entry", val low: Boolean = false, val lang: String = "en", val size: String = "m", val study: Boolean = false,
    val fac: Facility? = null, val seen: Boolean = false, val theme: String = "system", val mode: String = "family", val pin: String? = null,
    val vib: Boolean = true, val snd: Boolean = true, val voice: Boolean = false, val hc: Boolean = false, val alerts: Boolean = true,
    val lastBackup: Long = 0L, val defp: Int? = null, val fast: Boolean = false, val probe: Probe? = null,
    val best: Map<String, Double> = emptyMap(), val coach: Boolean = true, val big: Boolean = false, val simple: Boolean = false,
    val tw: Int = 30, val hv: String = "list", val practice: Boolean = false, val sv: String = "crt",
    val syncOn: Boolean = false, val syncKey: String = "", val syncHandle: String = "", val syncRefresh: String = "", val syncRev: Long = 0L, val syncSalt: String = "",
    val studyUpload: Boolean = false, val site: String = "", val discreet: Boolean = false, val crashPending: Boolean = false, val pdCard: Boolean = true, val pdCal: String = "",
    val accent: Int = -1, val font: String = "system", val lock: Boolean = false, val bio: Boolean = false, val recov: String? = null, val lockAfter: Int = 30,
)

data class AppData(
    val people: List<Person>, val cur: Int, val readings: List<Reading>, val meds: List<Med>,
    val taken: Map<String, Boolean> = emptyMap(), val takenDay: String = "", val dlog: Map<Long, Map<String, Int>> = emptyMap(),
    val nid: Int = 1, val npid: Int = 2, val nmed: Int = 1, val prefs: Prefs = Prefs(),
) {
    fun person(id: Int): Person = people.firstOrNull { it.id == id } ?: people.first()
    val multi: Boolean get() = people.size > 1
    companion object {
        fun fresh(): AppData = AppData(listOf(Person(1, "Me", 3, 0)), 1, emptyList(), emptyList())
    }
}

object Lists {
    val GP = listOf("Baby, under 1", "Child, 1–4", "Child, 5–17", "Adult")
    val GS = listOf("Baby", "Child 1–4", "Child 5–17", "Adult")
    val SYM = listOf("Fever", "Cough", "Feeding difficulty", "Vomiting", "Sleepy or weak", "Diarrhoea", "Headache", "Pain")
    val WD = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
    val WDN = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
    val SLOTS = listOf("Morning", "Afternoon", "Evening", "Night")
}

// ---------------- time helpers ----------------
fun dayStart(t: Long): Long { val c = Calendar.getInstance(); c.timeInMillis = t; c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0); return c.timeInMillis }
fun tmin(t: String): Int { val p = t.split(":"); return p[0].toInt() * 60 + p[1].toInt() }
fun nowMin(now: Long = System.currentTimeMillis()): Int { val c = Calendar.getInstance(); c.timeInMillis = now; return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE) }
fun pad2(n: Int) = n.toString().padStart(2, '0')
fun timeStr(ts: Long): String { val c = Calendar.getInstance(); c.timeInMillis = ts; return pad2(c.get(Calendar.HOUR_OF_DAY)) + ":" + pad2(c.get(Calendar.MINUTE)) }
fun fmtU(u: Double): String = if (u == 0.5) "½" else if (u == Math.floor(u)) u.toInt().toString() else u.toString()
fun daysAgo(ts: Long, now: Long = System.currentTimeMillis()): Int = ((dayStart(now) - dayStart(ts)).toDouble() / DAY_MS).roundToInt()
private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
fun dateShort(ts: Long): String { val c = Calendar.getInstance(); c.timeInMillis = ts; return Lists.WD[c.get(Calendar.DAY_OF_WEEK) - 1] + " " + c.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[c.get(Calendar.MONTH)] }
fun dayLabel(ts: Long, now: Long = System.currentTimeMillis()): String {
    val df = daysAgo(ts, now)
    if (df == 0) return "Today"; if (df == 1) return "Yesterday"
    val c = Calendar.getInstance(); c.timeInMillis = ts
    return Lists.WDN[c.get(Calendar.DAY_OF_WEEK) - 1] + " " + c.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[c.get(Calendar.MONTH)]
}
fun whenStr(ts: Long, now: Long = System.currentTimeMillis()): String = (if (daysAgo(ts, now) < 2) dayLabel(ts, now) else dateShort(ts)) + " " + timeStr(ts)

// ---------------- prescription parser ----------------
sealed class Rx {
    object Empty : Rx()
    data class Err(val msg: String) : Rx()
    data class Ok(val doses: List<Dose>) : Rx()
}

object RxParser {
    private val DEF = mapOf(
        1 to listOf("08:00"), 2 to listOf("08:00", "20:00"), 3 to listOf("08:00", "14:00", "20:00"),
        4 to listOf("06:00", "12:00", "18:00", "22:00"), 5 to listOf("06:00", "10:00", "14:00", "18:00", "22:00"),
    )
    private val LAT = mapOf("od" to 1, "qd" to 1, "bd" to 2, "bid" to 2, "tds" to 3, "tid" to 3, "qid" to 4, "qds" to 4, "mane" to 1, "nocte" to 1)
    private val RE_X = Regex("^(\\d+(?:\\.\\d+)?|½|1/2)\\s*[x×*]\\s*(\\d+)$", RegexOption.IGNORE_CASE)
    private val RE_L = Regex("^(?:(\\d+(?:\\.\\d+)?|½|1/2)\\s*)?(od|qd|bd|bid|tds|tid|qid|qds|mane|nocte)$", RegexOption.IGNORE_CASE)
    private val RE_D = Regex("^[\\d.½]+(\\s*-\\s*[\\d.½]+){2,3}$")

    private fun num(v: String): Double = if (v == "½" || v == "1/2") 0.5 else v.toDoubleOrNull() ?: Double.NaN

    private fun done(units: List<Double>, times: List<String>? = null): Rx {
        if (units.size < 1 || units.size > 5 || units.any { !(it > 0) }) return Rx.Err("Use 1 to 5 doses a day.")
        val t = times ?: DEF[units.size]!!
        return Rx.Ok(units.mapIndexed { i, u -> Dose(t[i], u) })
    }

    fun parse(raw: String): Rx {
        val s = raw.trim().replace(Regex("\\s+"), " ")
        if (s.isEmpty()) return Rx.Empty
        RE_X.matchEntire(s)?.let { m -> val n = m.groupValues[2].toInt(); return if (n > 5) Rx.Err("Use 1 to 5 doses a day.") else done(List(n) { num(m.groupValues[1]) }) }
        RE_L.matchEntire(s)?.let { m ->
            val k = m.groupValues[2].lowercase(); val u = if (m.groupValues[1].isNotEmpty()) num(m.groupValues[1]) else 1.0
            if (k == "nocte") return done(listOf(u), listOf("21:00"))
            return done(List(LAT[k]!!) { u })
        }
        if (RE_D.matches(s)) {
            val p = s.split(Regex("\\s*-\\s*")).map { num(it) }
            val slots = if (p.size == 3) listOf("08:00", "14:00", "20:00") else listOf("06:00", "12:00", "18:00", "22:00")
            val u = ArrayList<Double>(); val t = ArrayList<String>()
            p.forEachIndexed { i, x -> if (x > 0) { u.add(x); t.add(slots[i]) } }
            return if (u.isNotEmpty()) done(u, t) else Rx.Err("All slots are zero.")
        }
        return Rx.Err("Try 1×3, 2×1, 1-0-1, BD or TDS.")
    }
}

// ---------------- doses ----------------
data class DoseItem(val m: Med, val d: Dose, val key: String, val min: Int)

/** Day of the course (1-based). Meds created before `start` existed keep their stored day. */
fun medDay(m: Med, now: Long = System.currentTimeMillis()): Int = if (m.start > 0) (((dayStart(now) - dayStart(m.start)).toDouble() / DAY_MS).roundToInt() + 1).coerceAtLeast(1) else m.day
fun medActive(m: Med, now: Long = System.currentTimeMillis()): Boolean = medDay(m, now) <= m.days

/** Called at start-up and whenever the date changes: files yesterday's taken marks into the adherence log and clears today. */
fun rollDay(d: AppData, now: Long = System.currentTimeMillis()): AppData {
    val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(now))
    if (d.takenDay == today) return d
    var dlog = d.dlog
    if (d.takenDay.isNotEmpty()) {
        val prev = try { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(d.takenDay)!!.time } catch (e: Exception) { 0L }
        val day = dayStart(prev)
        if (prev > 0 && day < dayStart(now) && !dlog.containsKey(day)) {
            val o = HashMap<String, Int>()
            d.meds.forEach { m -> if (medActive(m, prev)) m.doses.forEach { x -> o["${m.id}|${x.t}"] = if (d.taken["${m.id}|${x.t}"] == true) 1 else 0 } }
            dlog = dlog + (day to o)
        }
    }
    val keep = dayStart(now) - 120 * DAY_MS
    return d.copy(taken = emptyMap(), takenDay = today, dlog = dlog.filterKeys { it >= keep })
}

fun todayDoses(d: AppData): List<DoseItem> =
    d.meds.filter { medActive(it) }.flatMap { m -> m.doses.map { DoseItem(m, it, "${m.id}|${it.t}", tmin(it.t)) } }.sortedBy { it.min }

fun doseStat(d: AppData, x: DoseItem, now: Long = System.currentTimeMillis()): String {
    if (d.taken[x.key] == true) return "taken"
    val df = nowMin(now) - x.min
    return if (df > 60) "missed" else if (df >= -30) "due" else "up"
}
fun nextDose(d: AppData, now: Long = System.currentTimeMillis()): DoseItem? = todayDoses(d).firstOrNull { d.taken[it.key] != true && it.min >= nowMin(now) - 60 }
fun untilStr(x: DoseItem, now: Long = System.currentTimeMillis()): String {
    val dd = x.min - nowMin(now)
    return if (dd > 0) "in " + (if (dd >= 60) "${dd / 60} h " else "") + "${dd % 60} min" else if (dd == 0) "now" else "${-dd} min ago"
}

// ---------------- adherence ----------------
class AdhStats(val days: Int) {
    var n = 0; var t = 0
    val slots = Lists.SLOTS.associateWith { IntArray(2) }          // [n, t]
    val wd = Array(7) { IntArray(2) }
    val perDay = ArrayList<IntArray>()                            // [dayIndexMs hi/lo not needed] n,t
    val dayTs = ArrayList<Long>()
    class Seq(val d: Long, val time: String, val m: Med, val took: Int)
    val seq = ArrayList<Seq>()
    val per = LinkedHashMap<Int, Triple<Med, IntArray, Unit>>()
    val pct: Int? get() = if (n > 0) (100.0 * t / n).roundToInt() else null
}

fun slotOf(t: String): String { val h = t.substring(0, 2).toInt(); return if (h < 12) "Morning" else if (h < 17) "Afternoon" else if (h < 21) "Evening" else "Night" }
fun pc(a: Int, b: Int) = if (b > 0) (100.0 * a / b).roundToInt() else 0

fun adhStats(d: AppData, days: Int, pid: Int?, now: Long = System.currentTimeMillis()): AdhStats {
    val o = AdhStats(days); val t0 = dayStart(now)
    for (i in days - 1 downTo 0) {
        val day = t0 - i * DAY_MS
        class It(val m: Med, val time: String, val took: Int)
        val items = ArrayList<It>()
        if (i == 0) todayDoses(d).forEach { x -> val st = doseStat(d, x, now); if (st == "taken" || st == "missed") items.add(It(x.m, x.d.t, if (st == "taken") 1 else 0)) }
        else d.dlog[day]?.forEach { (k, v) -> val m = d.meds.firstOrNull { it.id == k.substringBefore('|').toInt() }; if (m != null) items.add(It(m, k.substringAfter('|'), v)) }
        var rn = 0; var rt = 0
        items.sortedBy { it.time }.forEach { it0 ->
            if (pid != null && it0.m.pid != pid) return@forEach
            rn++; rt += it0.took; o.n++; o.t += it0.took
            val sl = o.slots[slotOf(it0.time)]!!; sl[0]++; sl[1] += it0.took
            val c = java.util.Calendar.getInstance(); c.timeInMillis = day
            val w = o.wd[c.get(java.util.Calendar.DAY_OF_WEEK) - 1]; w[0]++; w[1] += it0.took
            val pm = o.per.getOrPut(it0.m.id) { Triple(it0.m, IntArray(2), Unit) }; pm.second[0]++; pm.second[1] += it0.took
            o.seq.add(AdhStats.Seq(day, it0.time, it0.m, it0.took))
        }
        o.perDay.add(intArrayOf(rn, rt)); o.dayTs.add(day)
    }
    return o
}

class Pattern(val k: String, val lvl: String, val text: String, val tip: String)
class Patterns(val st: AdhStats, val out: List<Pattern>, val enough: Boolean, val streak: Int)

fun adhPatterns(d: AppData, pid: Int?, now: Long = System.currentTimeMillis()): Patterns {
    val st = adhStats(d, 28, pid, now); val out = ArrayList<Pattern>()
    if (st.n < 10) return Patterns(st, out, false, 0)
    val base = st.t.toDouble() / st.n
    for (s in Lists.SLOTS) {
        val x = st.slots[s]!!; val rn = st.n - x[0]; val rest = if (rn > 0) (st.t - x[1]).toDouble() / rn else base
        if (x[0] >= 5 && rn >= 5 && 1 - x[1].toDouble() / x[0] >= .35 && x[1].toDouble() / x[0] < rest - .15)
            out.add(Pattern("slot", "warn", "$s doses are missed most often: ${x[0] - x[1]} of ${x[0]} in the last 4 weeks",
                if (s == "Evening" || s == "Night") "Many people miss late doses when the day winds down. A louder or repeated reminder, or leaving the medicine next to the evening routine, can help. Do not move a dose time without asking the prescriber."
                else "Try tying the reminder to something you already do at that time. Do not move a dose time without asking the prescriber."))
    }
    st.wd.forEachIndexed { i, w ->
        val rn = st.n - w[0]; val rest = if (rn > 0) (st.t - w[1]).toDouble() / rn else base
        if (w[0] >= 4 && rn >= 8 && 1 - w[1].toDouble() / w[0] >= .4 && w[1].toDouble() / w[0] < rest - .25)
            out.add(Pattern("wd", "warn", "${Lists.WDN[i]}s are the hardest: ${w[0] - w[1]} of ${w[0]} doses missed", "Routines change on some days. Setting an extra reminder for that day can help."))
    }
    val r = adhStats(d, 7, pid, now); val p = adhStats(d, 14, pid, now); val pn = p.n - r.n; val pt = p.t - r.t
    if (r.n >= 4 && pn >= 4 && pc(pt, pn) - pc(r.t, r.n) >= 20)
        out.add(Pattern("drop", "warn", "Adherence slipped this week: ${pc(r.t, r.n)}% against ${pc(pt, pn)}% the week before", "A short check-in with a family member may help. If side effects or cost are the reason, tell the prescriber or pharmacist."))
    var streak = 0
    for (i in st.perDay.indices.reversed()) { val x = st.perDay[i]; if (x[0] > 0 && x[1] == x[0]) streak++ else if (x[0] > 0) break }
    if (streak >= 5) out.add(Pattern("streak", "ok", "$streak days in a row with every dose taken", "Well done. Keep the same routine."))
    return Patterns(st, out, true, streak)
}

class MissRun(val n: Int, val list: List<AdhStats.Seq>)
fun missRun(d: AppData, pid: Int, now: Long = System.currentTimeMillis()): MissRun {
    val st = adhStats(d, 3, pid, now); var n = 0; val list = ArrayList<AdhStats.Seq>()
    for (i in st.seq.indices.reversed()) { if (st.seq[i].took == 1) break; n++; list.add(0, st.seq[i]) }
    return MissRun(n, list)
}
fun cgText(p: Person, run: MissRun, now: Long = System.currentTimeMillis()): String {
    val names = run.list.joinToString(", ") { x ->
        val c = Calendar.getInstance(); c.timeInMillis = x.d
        val whenTxt = if (dayStart(x.d) == dayStart(now)) "today" else Lists.WD[c.get(Calendar.DAY_OF_WEEK) - 1]
        x.m.name + " (" + x.time + " " + whenTxt + ")"
    }
    val plural = if (run.n > 1) "s" else ""
    return "Kipimo reminder for the caregiver of " + p.name + ": " + run.n + " dose" + plural + " not marked as taken: " + names + ". Please check in. This is a reminder only and is not medical advice."
}
fun weeklyText(d: AppData, pid: Int?): String {
    val st = adhStats(d, 7, pid); val nm = if (pid == null) "everyone" else d.person(pid).name
    return "Kipimo weekly adherence for $nm: ${st.pct?.let { "$it%" } ?: "no data"} (${st.t} of ${st.n} reminded doses marked taken, last 7 days). This is a reminder summary and not medical advice."
}

// ---------------- watching (trend alerts) ----------------
data class Alert(val lvl: String, val pid: Int?, val text: String, val act: String? = null)
private val DIRM = mapOf("crt" to -1, "rr" to -1, "pupil" to -1, "gait" to -1, "spiro" to 1, "tremor" to 0, "cough" to 0)

fun computeAlerts(d: AppData, now: Long = System.currentTimeMillis()): List<Alert> {
    if (!d.prefs.alerts) return emptyList()
    val out = ArrayList<Alert>()
    d.people.forEach { p ->
        fun by(t: String) = d.readings.filter { it.pid == p.id && it.tool == t && it.lvl != "fail" }.sortedByDescending { it.ts }
        val c = by("crt").take(3)
        if (c.size == 3 && c.all { it.lvl == "warn" || it.lvl == "bad" } && c.map { dayStart(it.ts) }.toSet().size >= 3)
            out.add(Alert("warn", p.id, "${p.name}: capillary refill has been borderline or high for 3 days"))
        val r = by("rr").take(3).reversed()
        if (r.size == 3) { val v = r.map { it.big.toDoubleOrNull() ?: 0.0 }; if (v[0] < v[1] && v[1] < v[2]) out.add(Alert(if (r[2].lvl == "bad") "bad" else "warn", p.id, "${p.name}: breathing rate is rising (${v.joinToString(", ") { it.roundToInt().toString() }} a minute)")) }
    }
    if (d.prefs.coach) d.people.forEach { p ->
        if (d.meds.none { it.pid == p.id }) return@forEach
        val r = missRun(d, p.id, now)
        if (r.n >= 2) out.add(Alert("warn", p.id, "${p.name}: ${r.n} doses in a row not marked taken", "insights"))
        val w = adhPatterns(d, p.id, now).out.firstOrNull { it.lvl == "warn" }
        if (w != null && r.n < 2) out.add(Alert("info", p.id, "${p.name}: ${w.text}", "insights"))
    }
    val miss = todayDoses(d).count { doseStat(d, it, now) == "missed" }
    if (miss > 0) out.add(Alert("warn", null, "$miss missed dose${if (miss > 1) "s" else ""} today"))
    if (d.readings.size >= 10 && now - d.prefs.lastBackup > 30 * DAY_MS) out.add(Alert("info", null, "You have ${d.readings.size} readings on this phone. Consider exporting a backup.", "backup"))
    return out
}

class Trend(val label: String, val cls: String)
fun trendLabel(tool: String, v: List<Double>): Trend {
    val dir = DIRM[tool] ?: 0
    if (dir == 0) return Trend("Tracked", "info")
    val n = v.size
    if (n < 3) return Trend("Need 3 or more readings", "")
    val k = n / 2
    val m1 = Dsp.mean(v.subList(0, k)); val m2 = Dsp.mean(v.subList(n - k, n))
    val imp = dir * (m2 - m1) / (if (m1 == 0.0) 1.0 else abs(m1))
    return if (imp > .05) Trend("Improving", "ok") else if (imp < -.05) Trend("Worsening", "warn") else Trend("Stable", "info")
}

// ---------------- CSV ----------------
fun csvText(d: AppData, filter: ((Reading) -> Boolean)? = null): String {
    fun q(v: Any?): String { val s = v?.toString() ?: ""; return if (s.any { it == '"' || it == ',' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s }
    val head = listOf("id", "timestamp", "person_code", "age_group", "skin_fitzpatrick", "test", "app_value", "unit", "result_label", "reference_value", "signal_quality_pct", "phone_tier", "sample_rate_hz", "symptoms",
        "source", "engine_version", "config_version", "lighting_score", "flags", "seal_ok", "scale_source", "uncertainty_mm", "distance_mm", "far_pd_uncorrected", "plane_offset", "device")
    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).also { it.timeZone = java.util.TimeZone.getTimeZone("UTC") }
    // Analytics never include readings whose seal failed or that were not made by the engine. They stay visible in the app and are never deleted.
    val keep = (if (filter != null) d.readings.filter(filter) else d.readings).filter { Integrity.countable(it) }.sortedBy { it.ts }
    val rows = keep.map { r ->
        val p = d.person(r.pid)
        listOf(r.id, fmt.format(java.util.Date(r.ts)), "P${r.pid}", Lists.GS[p.g], if (p.s == 0) "" else p.s, Tools.get(r.tool)?.name ?: r.tool, if (r.lvl == "fail") "" else r.big, r.unit, r.lab,
            r.refv ?: "", r.q ?: "", r.tier ?: "", r.hz?.let { if (it == Math.floor(it)) it.toInt() else it } ?: "", r.sym.joinToString("; "),
            r.meta["source"] ?: r.src, r.meta["engine"] ?: "", r.meta["config_version"] ?: "", r.meta["lighting"] ?: "", r.meta["flags"] ?: "", if (r.meta.containsKey("seal")) "1" else "", r.meta["scale_source"] ?: "",
            r.meta["unc"] ?: "", r.meta["distance_mm"] ?: "", r.meta["far_pd_uncorrected"] ?: "", r.meta["plane_offset"] ?: "", r.meta["camera"] ?: "").joinToString(",") { q(it) }
    }
    val notes = ArrayList<String>()
    if (keep.any { it.tool == "pd" }) notes.add("# " + Disc.line("pd", d.prefs.lang))
    return head.joinToString(",") + "\n" + rows.joinToString("\n") + (if (notes.isEmpty()) "" else "\n" + notes.joinToString("\n"))
}

/** Integrity of a stored reading. Only readings the measurement engine sealed count in analytics. */
object Integrity {
    @Volatile var key: ByteArray? = null
    fun status(r: Reading): String {
        val seal = r.meta["seal"] ?: return if (r.tool == "pd") "unverified" else "n/a"
        val k = key ?: return "unverified"
        val f = r.meta.filterKeys { it != "seal" }
        return if (Pd.sealOk(f, seal, k)) "ok" else "failed"
    }
    /** Readings of tools without sealing always count. PD readings count only with a valid seal, from the engine, and not as a demo. */
    fun countable(r: Reading): Boolean = if (r.tool != "pd") true else status(r) == "ok" && (r.meta["source"] ?: r.src) == "live"
}

// ---------------- study agreement ----------------
class Agreement(val n: Int, val bias: Double, val sd: Double, val mae: Double) { val lo get() = bias - 1.96 * sd; val hi get() = bias + 1.96 * sd }
fun agreement(p: List<Pair<Double, Double>>): Agreement {   // (app, ref)
    val dd = p.map { it.first - it.second }; val n = dd.size
    if (n == 0) return Agreement(0, 0.0, 0.0, 0.0)
    val b = dd.sum() / n
    val sd = if (n > 1) Math.sqrt(dd.sumOf { (it - b) * (it - b) } / (n - 1)) else 0.0
    return Agreement(n, b, sd, dd.sumOf { abs(it) } / n)
}

fun nextId(ids: Collection<Int>): Int = (ids.maxOrNull() ?: 0) + 1
@Suppress("unused") private fun unusedMinMax(a: Int, b: Int) = max(a, min(a, b))
