package app.kipimo.data

import app.kipimo.core.*
import org.json.JSONArray
import org.json.JSONObject

/** JSON codec for the app state. Decoding is defensive: it clamps ranges and strips markup characters, like the prototype's restore path. */
object Codec {
    private fun sn(s: Any?, max: Int = 200): String = (s?.toString() ?: "").replace(Regex("[<>&\"]"), "").take(max)
    private fun JSONObject.optNum(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeIf { !it.isNaN() } else null
    private fun JSONObject.i(k: String, d: Int = 0): Int = optNum(k)?.toInt() ?: d
    private fun JSONObject.l(k: String, d: Long = 0): Long = optNum(k)?.toLong() ?: d

    fun person(p: Person) = JSONObject().put("id", p.id).put("name", p.name).put("g", p.g).put("c", p.c).put("s", p.s).put("cons", p.cons).put("tmp", p.tmp).put("cgn", p.cgName).put("cgp", p.cgPhone).put("share", p.shareCycle)
    fun person(o: JSONObject) = Person(o.i("id"), sn(o.optString("name"), 30).ifBlank { "Person" }, o.i("g", 3).coerceIn(0, 3), o.i("c").mod(6), o.i("s").coerceIn(0, 6), o.optBoolean("cons"), o.optBoolean("tmp"), sn(o.optString("cgn"), 30), sn(o.optString("cgp"), 20), o.optBoolean("share"))

    fun reading(r: Reading): JSONObject {
        val o = JSONObject().put("id", r.id).put("pid", r.pid).put("tool", r.tool).put("big", r.big).put("unit", r.unit).put("lvl", r.lvl).put("lab", r.lab).put("ts", r.ts)
            .put("skin", r.skin).put("note", r.note).put("src", r.src).put("rev", r.rev)
        o.put("rows", JSONArray(r.rows.map { JSONArray().put(it.first).put(it.second) }))
        r.q?.let { o.put("q", it) }; r.tier?.let { o.put("tier", it) }; r.hz?.let { o.put("hz", it) }; r.refv?.let { o.put("refv", it) }
        o.put("sym", JSONArray(r.sym))
        if (r.meta.isNotEmpty()) o.put("meta", JSONObject(r.meta))
        return o
    }
    fun reading(o: JSONObject): Reading? {
        val tool = o.optString("tool"); if (Tools.get(tool) == null) return null
        val rows = ArrayList<Pair<String, String>>(); val ra = o.optJSONArray("rows")
        if (ra != null) for (i in 0 until minOf(ra.length(), 14)) { val x = ra.optJSONArray(i); if (x != null && x.length() >= 2) rows.add(sn(x.get(0)) to sn(x.get(1))) }
        val sym = ArrayList<String>(); val sa = o.optJSONArray("sym"); if (sa != null) for (i in 0 until minOf(sa.length(), 8)) sym.add(sn(sa.get(i)))
        val lvl = o.optString("lvl").takeIf { it in listOf("ok", "info", "warn", "bad", "fail") } ?: "info"
        val tier = o.optString("tier").takeIf { t -> Tools.TIERS.any { it.key == t } }
        return Reading(o.i("id"), o.i("pid"), tool, sn(o.opt("big")), sn(o.opt("unit")), lvl, sn(o.opt("lab")), o.l("ts", System.currentTimeMillis()), rows,
            o.optNum("q")?.toInt(), tier, o.optNum("hz"), o.i("skin").coerceIn(0, 6), o.optNum("refv"), sym, sn(o.opt("note"), 80), if (o.optString("src") == "demo") "demo" else "live", o.optBoolean("rev"),
            o.optJSONObject("meta")?.let { m -> m.keys().asSequence().associateWith { k -> sn(m.optString(k), 400) } } ?: emptyMap())
    }

    fun med(m: Med) = JSONObject().put("id", m.id).put("pid", m.pid).put("name", m.name).put("rx", m.rx).put("days", m.days).put("day", m.day).put("start", m.start)
        .put("doses", JSONArray(m.doses.map { JSONObject().put("t", it.t).put("u", it.u) }))
    fun med(o: JSONObject): Med? {
        val da = o.optJSONArray("doses") ?: return null
        val tm = Regex("^\\d{2}:\\d{2}$"); val doses = ArrayList<Dose>()
        for (i in 0 until da.length()) { val d = da.optJSONObject(i) ?: return null; val t = d.optString("t"); val u = d.optDouble("u"); if (!tm.matches(t) || !(u > 0)) return null; doses.add(Dose(t, u)) }
        if (doses.isEmpty()) return null
        return Med(o.i("id"), o.i("pid"), sn(o.optString("name"), 60), sn(o.optString("rx"), 20), doses, maxOf(1, o.i("days", 1)), maxOf(1, o.i("day", 1)), o.l("start"))
    }

    private fun prefs(p: Prefs): JSONObject {
        val o = JSONObject()
        o.put("tier", p.tier).put("low", p.low).put("lang", p.lang).put("size", p.size).put("study", p.study).put("seen", p.seen).put("theme", p.theme).put("mode", p.mode)
            .put("vib", p.vib).put("snd", p.snd).put("voice", p.voice).put("hc", p.hc).put("alerts", p.alerts).put("lastBackup", p.lastBackup).put("fast", p.fast)
            .put("coach", p.coach).put("big", p.big).put("simple", p.simple).put("tw", p.tw).put("hv", p.hv).put("sv", p.sv)
            .put("syncOn", p.syncOn).put("syncKey", p.syncKey).put("syncHandle", p.syncHandle).put("syncRefresh", p.syncRefresh).put("syncRev", p.syncRev).put("syncSalt", p.syncSalt)
            .put("studyUpload", p.studyUpload).put("site", p.site).put("discreet", p.discreet).put("crashPending", p.crashPending).put("pdCard", p.pdCard).put("pdCal", p.pdCal).put("accent", p.accent).put("font", p.font).put("lock", p.lock).put("bio", p.bio).put("lockAfter", p.lockAfter)
        p.recov?.let { o.put("recov", it) }
        p.pin?.let { o.put("pin", it) }
        p.defp?.let { o.put("defp", it) }
        p.fac?.let { o.put("fac", JSONObject().put("name", it.name).put("phone", it.phone)) }
        o.put("best", JSONObject(p.best.mapKeys { it.key }))
        p.probe?.let { o.put("probe", JSONObject().put("ts", it.ts).put("camOk", it.camOk).put("torch", it.torch).put("ae", it.ae).put("awb", it.awb).put("fps", it.fps).put("w", it.w).put("h", it.h)
            .put("accelOk", it.accelOk).put("accelHz", it.accelHz).put("gyro", it.gyro).put("micOk", it.micOk).put("floorDb", it.floorDb).put("tier", it.tier).put("err", it.err)) }
        return o
    }
    private fun prefs(o: JSONObject?): Prefs {
        if (o == null) return Prefs()
        val d = Prefs()
        val best = HashMap<String, Double>(); o.optJSONObject("best")?.let { b -> b.keys().forEach { k -> best[k] = b.optDouble(k) } }
        val fo = o.optJSONObject("fac"); val po = o.optJSONObject("probe")
        return d.copy(
            tier = o.optString("tier", d.tier).takeIf { t -> Tools.TIERS.any { it.key == t } } ?: d.tier, low = o.optBoolean("low"), lang = Langs.valid(o.optString("lang")),
            size = if (o.optString("size") == "l") "l" else "m", study = o.optBoolean("study"), seen = o.optBoolean("seen"), theme = o.optString("theme", "system").takeIf { it in listOf("system", "light", "dark") } ?: "system",
            mode = if (o.optString("mode") == "chw") "chw" else "family", vib = o.optBoolean("vib", true), snd = o.optBoolean("snd", true), voice = o.optBoolean("voice"), hc = o.optBoolean("hc"),
            alerts = o.optBoolean("alerts", true), lastBackup = o.l("lastBackup"), fast = o.optBoolean("fast"), coach = o.optBoolean("coach", true), big = o.optBoolean("big"), simple = o.optBoolean("simple"),
            tw = if (o.i("tw", 30) == 7) 7 else 30, hv = if (o.optString("hv") == "trends") "trends" else "list", sv = o.optString("sv", "crt"),
            syncOn = o.optBoolean("syncOn"), syncKey = o.optString("syncKey"), syncHandle = o.optString("syncHandle"), syncRefresh = o.optString("syncRefresh"), syncRev = o.l("syncRev"), syncSalt = o.optString("syncSalt"),
            studyUpload = o.optBoolean("studyUpload"), site = sn(o.optString("site"), 32), discreet = o.optBoolean("discreet"), crashPending = o.optBoolean("crashPending"), pdCard = o.optBoolean("pdCard", true), pdCal = o.optString("pdCal").takeIf { PdCal.decode(it) != null } ?: "", pin = if (o.has("pin")) o.optString("pin") else null,
            accent = o.optInt("accent", -1).let { if (it in 0..359) it else -1 }, font = o.optString("font").takeIf { it in listOf("system", "serif", "compact") } ?: "system",
            lock = o.optBoolean("lock") && o.has("pin") && o.has("recov"), bio = o.optBoolean("bio"), recov = if (o.has("recov")) o.optString("recov") else null, lockAfter = o.optInt("lockAfter", 30).takeIf { it in LockPolicy.AFTER } ?: 30, defp = o.optNum("defp")?.toInt(),
            fac = fo?.let { Facility(sn(it.optString("name"), 80), sn(it.optString("phone"), 30)) }, best = best,
            probe = po?.let { Probe(it.l("ts"), it.optBoolean("camOk"), it.optBoolean("torch"), it.optBoolean("ae"), it.optBoolean("awb"), it.optDouble("fps"), it.i("w"), it.i("h"), it.optBoolean("accelOk"), it.i("accelHz"), it.optBoolean("gyro"), it.optBoolean("micOk"), it.i("floorDb"), it.optString("tier", "entry"), it.optString("err")) },
        )
    }

    fun encode(d: AppData): String {
        val o = JSONObject().put("v", 3).put("cur", d.cur).put("nid", d.nid).put("npid", d.npid).put("nmed", d.nmed).put("takenDay", d.takenDay)
        o.put("people", JSONArray(d.people.map { person(it) })).put("readings", JSONArray(d.readings.map { reading(it) })).put("meds", JSONArray(d.meds.map { med(it) }))
        o.put("taken", JSONObject(d.taken.filter { it.value }.mapValues { true }))
        val dl = JSONObject(); d.dlog.forEach { (day, m) -> dl.put(day.toString(), JSONObject(m.mapValues { it.value })) }
        o.put("dlog", dl).put("prefs", prefs(d.prefs))
        return o.toString()
    }

    fun decode(s: String): AppData {
        val o = JSONObject(s)
        val people = ArrayList<Person>(); o.optJSONArray("people")?.let { for (i in 0 until minOf(it.length(), 50)) it.optJSONObject(i)?.let { p -> people.add(person(p)) } }
        if (people.isEmpty()) return AppData.fresh()
        val ok = people.map { it.id }.toSet()
        val readings = ArrayList<Reading>(); o.optJSONArray("readings")?.let { for (i in 0 until minOf(it.length(), 20000)) it.optJSONObject(i)?.let { r -> reading(r)?.let { x -> if (x.pid in ok) readings.add(x) } } }
        val meds = ArrayList<Med>(); o.optJSONArray("meds")?.let { for (i in 0 until minOf(it.length(), 500)) it.optJSONObject(i)?.let { m -> med(m)?.let { x -> if (x.pid in ok) meds.add(x) } } }
        val taken = HashMap<String, Boolean>(); o.optJSONObject("taken")?.let { t -> t.keys().forEach { k -> taken[k] = true } }
        val dlog = HashMap<Long, Map<String, Int>>()
        o.optJSONObject("dlog")?.let { dl -> dl.keys().forEach { k -> val m = HashMap<String, Int>(); dl.optJSONObject(k)?.let { x -> x.keys().forEach { kk -> m[kk] = x.optInt(kk) } }; k.toLongOrNull()?.let { dlog[it] = m } } }
        val cur = o.optInt("cur", people[0].id).let { c -> if (c in ok) c else people[0].id }
        return AppData(people, cur, readings, meds, taken, o.optString("takenDay"), dlog,
            maxOf(o.optInt("nid", 1), (readings.maxOfOrNull { it.id } ?: 0) + 1), maxOf(o.optInt("npid", 2), (people.maxOf { it.id }) + 1), maxOf(o.optInt("nmed", 1), (meds.maxOfOrNull { it.id } ?: 0) + 1), prefs(o.optJSONObject("prefs")))
    }

    /** Backup and transfer payload: people, readings, meds, facility. kind is "backup" or "person". Names can be hidden for research export. */
    fun backup(d: AppData, who: Int? = null, hide: Boolean = false, cycle: String? = null): String {
        val ppl = d.people.filter { who == null || it.id == who }; val ids = ppl.map { it.id }.toSet()
        val code = ppl.mapIndexed { i, p -> p.id to "P${i + 1}" }.toMap()
        val o = JSONObject().put("kp", 2).put("kipimo", 1).put("t", if (who == null) "backup" else "person").put("ts", System.currentTimeMillis())
        o.put("people", JSONArray(ppl.map { person(if (hide) it.copy(name = code[it.id]!!, cgName = "", cgPhone = "") else it) }))
        o.put("readings", JSONArray(d.readings.filter { it.pid in ids }.map { reading(if (hide) it.copy(note = "") else it) }))
        o.put("meds", JSONArray(d.meds.filter { it.pid in ids }.map { med(it) }))
        d.prefs.fac?.let { o.put("fac", JSONObject().put("name", it.name).put("phone", it.phone)) }
        if (cycle != null && who == null && !hide) o.put("cycle", cycle)     // only the person's own full backup, never a transfer or a research export
        return o.toString()
    }

    class Imported(val people: List<Person>, val readings: List<Reading>, val meds: List<Med>, val fac: Facility?, val person: Boolean, val cycle: String? = null)
    fun parseBackup(s: String): Imported {
        val o = JSONObject(s)
        val pa = o.optJSONArray("people") ?: throw IllegalArgumentException("shape"); if (pa.length() == 0) throw IllegalArgumentException("shape")
        val people = (0 until minOf(pa.length(), 50)).mapNotNull { pa.optJSONObject(it) }.map { person(it) }; val ok = people.map { it.id }.toSet()
        val ra = o.optJSONArray("readings") ?: throw IllegalArgumentException("shape"); val ma = o.optJSONArray("meds") ?: throw IllegalArgumentException("shape")
        val readings = (0 until minOf(ra.length(), 5000)).mapNotNull { ra.optJSONObject(it) }.mapNotNull { reading(it) }.filter { it.pid in ok }
        val meds = (0 until minOf(ma.length(), 200)).mapNotNull { ma.optJSONObject(it) }.mapNotNull { med(it) }.filter { it.pid in ok }
        val fo = o.optJSONObject("fac")
        return Imported(people, readings, meds, fo?.let { Facility(sn(it.optString("name"), 80), sn(it.optString("phone"), 30)) }, o.optString("t") == "person",
            o.optString("cycle").takeIf { it.isNotEmpty() && it.length <= 3_000_000 && o.optString("t") != "person" })
    }
}
