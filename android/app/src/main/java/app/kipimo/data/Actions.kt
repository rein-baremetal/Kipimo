package app.kipimo.data

import app.kipimo.core.*
import app.kipimo.measure.Result

/** Every state change goes through here so it is saved and reminders re-armed. */
object Actions {
    fun prefs(f: (Prefs) -> Prefs) = AppStore.update { it.copy(prefs = f(it.prefs)) }

    fun setCur(pid: Int) = AppStore.update { it.copy(cur = pid) }

    fun saveReading(pid: Int, tool: String, r: Result, q: Int?, tier: String, hz: Double?, sym: List<String>, note: String, refv: Double?, probeTier: String? = null) {
        r.commit?.invoke()   // must run before the update: it changes prefs through its own update
        AppStore.update { d ->
            val p = d.person(pid)
            val rd = Reading(d.nid, pid, tool, r.big, r.unit, r.lvl, r.lab, System.currentTimeMillis(), r.rows, q, probeTier ?: tier, hz, p.s, refv, sym, note.take(80), meta = r.meta ?: emptyMap())
            d.copy(readings = listOf(rd) + d.readings, nid = d.nid + 1)
        }
    }
    fun saveFailed(pid: Int, tool: String, why: String, tier: String, hz: Double?, q: Int?) {
        AppStore.update { d ->
            val rd = Reading(d.nid, pid, tool, "–", "", "fail", "No reading", System.currentTimeMillis(), listOf("Why" to why), q, tier, hz, d.person(pid).s)
            d.copy(readings = listOf(rd) + d.readings, nid = d.nid + 1)
        }
    }
    fun setBest(pid: Int, idx: Double) = prefs { it.copy(best = it.best + ("b$pid" to idx)) }
    fun deleteReading(id: Int) = AppStore.update { it.copy(readings = it.readings.filter { r -> r.id != id }) }
    fun markReviewed(id: Int) = AppStore.update { d -> d.copy(readings = d.readings.map { if (it.id == id) it.copy(rev = true) else it }) }
    fun setNote(id: Int, n: String) = AppStore.update { d -> d.copy(readings = d.readings.map { if (it.id == id) it.copy(note = n.take(80)) else it }) }

    fun addPerson(name: String, g: Int, skin: Int, cons: Boolean, tmp: Boolean): Int {
        var id = 0
        AppStore.update { d -> id = d.npid; d.copy(people = d.people + Person(d.npid, name.trim().take(30).ifBlank { "Person" }, g, d.people.size % 6, skin, cons, tmp), npid = d.npid + 1, cur = d.npid) }
        return id
    }
    fun updatePerson(p: Person) = AppStore.update { d -> d.copy(people = d.people.map { if (it.id == p.id) p.copy(name = p.name.trim().take(30).ifBlank { "Person" }) else it }) }
    fun deletePerson(id: Int) = AppStore.update { d ->
        if (d.people.size <= 1) d else {
            val left = d.people.filter { it.id != id }
            d.copy(people = left, readings = d.readings.filter { it.pid != id }, meds = d.meds.filter { it.pid != id }, cur = if (d.cur == id) left[0].id else d.cur,
                prefs = if (d.prefs.defp == id) d.prefs.copy(defp = null) else d.prefs)
        }
    }

    fun addMed(pid: Int, name: String, rx: String, doses: List<Dose>, days: Int, day: Int) = AppStore.update { d ->
        val start = dayStart(System.currentTimeMillis()) - (day - 1) * DAY_MS
        d.copy(meds = d.meds + Med(d.nmed, pid, name.trim().take(60), rx.trim().take(20), doses, days, day, start), nmed = d.nmed + 1)
    }
    fun deleteMed(id: Int) = AppStore.update { d -> d.copy(meds = d.meds.filter { it.id != id }, taken = d.taken.filterKeys { !it.startsWith("$id|") }) }
    fun take(key: String, on: Boolean = true) = AppStore.update { d -> d.copy(taken = if (on) d.taken + (key to true) else d.taken - key) }

    fun importAll(imp: Codec.Imported, replace: Boolean) = AppStore.update { d ->
        if (replace) {
            val ppl = imp.people
            d.copy(people = ppl, readings = imp.readings.sortedByDescending { it.ts }, meds = imp.meds, cur = ppl[0].id, nid = (imp.readings.maxOfOrNull { it.id } ?: 0) + 1, npid = ppl.maxOf { it.id } + 1, nmed = (imp.meds.maxOfOrNull { it.id } ?: 0) + 1,
                prefs = if (imp.fac != null) d.prefs.copy(fac = imp.fac) else d.prefs)
        } else {
            // merge: incoming people get fresh ids so nothing on this phone is overwritten
            var npid = d.npid; var nid = d.nid; var nmed = d.nmed
            val map = HashMap<Int, Int>(); val newPeople = ArrayList<Person>()
            imp.people.forEach { p -> map[p.id] = npid; newPeople.add(p.copy(id = npid, c = (d.people.size + newPeople.size) % 6)); npid++ }
            val rs = imp.readings.map { r -> r.copy(id = nid++, pid = map[r.pid]!!) }
            val ms = imp.meds.map { m -> m.copy(id = nmed++, pid = map[m.pid]!!) }
            d.copy(people = d.people + newPeople, readings = (rs + d.readings).sortedByDescending { it.ts }, meds = d.meds + ms, nid = nid, npid = npid, nmed = nmed)
        }
    }

    fun eraseEverything() { AppStore.wipe() }
}
