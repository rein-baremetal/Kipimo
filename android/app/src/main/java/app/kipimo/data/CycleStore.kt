package app.kipimo.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kipimo.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class DayLog(val day: Long, val flow: String = "", val pain: Int = -1, val mucus: String = "", val mood: String = "", val temp: Double? = null, val lh: String = "", val pregTest: String = "",
             val medicine: Boolean = false, val note: String = "", val sex: Boolean = false)

class PregState(val lmp: Long? = null, val scanDay: Long? = null, val scanGa: Int = 0, val visits: Set<Int> = emptySet(), val danger: List<Pair<Long, String>> = emptyList(),
                val highRisk: Boolean = false, val multiple: Boolean = false, val kicks: List<Long> = emptyList(), val endedDay: Long? = null, val endedKind: String = "")

class PersonCycle(val logs: Map<Long, DayLog> = emptyMap(), val ctx: Int = 0, val goal: String = "none", val preg: PregState? = null, val edits: List<String> = emptyList(), val lastClock: Long = 0L,
                  val postnatalDone: Boolean = false, val sexLogging: Boolean = false)

class CycleData(val people: Map<Int, PersonCycle> = emptyMap()) {
    fun of(pid: Int) = people[pid] ?: PersonCycle()
    fun with(pid: Int, p: PersonCycle) = CycleData(people + (pid to p))
}

/**
 * Cycle and pregnancy data live in their OWN file, encrypted with AES-GCM under a key derived from the PIN (PBKDF2, random per-install salt).
 * Nothing here is written to logs, to cloud backup or to the sync server. Wrong PINs are rate limited with an escalating delay.
 */
object CycleStore {
    private lateinit var ctx: Context
    private val file get() = File(ctx.filesDir, "cycle.state")
    private val lockFile get() = File(ctx.filesDir, "cycle.lock")
    private var key: ByteArray? = null
    private var salt: ByteArray? = null
    var data by mutableStateOf<CycleData?>(null); private set
    var unlockedState by mutableStateOf(false); private set
    const val ITER = 150_000

    fun init(c: Context) { ctx = c.applicationContext }
    fun exists(): Boolean = file.exists()
    val unlocked: Boolean get() = unlockedState && data != null

    // ---- lockout: 3 free tries, then 30 s, 1 min, 5 min, 15 min, 1 h ----
    private fun delayFor(fails: Int): Long = when { fails < 3 -> 0L; fails == 3 -> 30_000L; fails == 4 -> 60_000L; fails == 5 -> 300_000L; fails == 6 -> 900_000L; else -> 3_600_000L }
    fun lockedForMs(now: Long = System.currentTimeMillis()): Long = try { val j = JSONObject(lockFile.readText()); maxOf(0L, j.optLong("until") - now) } catch (_: Exception) { 0L }
    private fun fails(): Int = try { JSONObject(lockFile.readText()).optInt("fails") } catch (_: Exception) { 0 }
    private fun recordFail(now: Long) { val n = fails() + 1; lockFile.writeText(JSONObject().put("fails", n).put("until", now + delayFor(n)).toString()) }
    private fun clearFails() { try { lockFile.delete() } catch (_: Exception) {} }

    private fun derive(pin: String, s: ByteArray) = Crypt.pbkdf2(pin.toCharArray(), s, ITER)

    private fun encode(d: CycleData): String {
        val o = JSONObject(); val ppl = JSONObject()
        for ((pid, p) in d.people) {
            val pj = JSONObject().put("ctx", p.ctx).put("goal", p.goal).put("last", p.lastClock).put("post", p.postnatalDone).put("sex", p.sexLogging)
            val logs = JSONArray(); for (l in p.logs.values.sortedBy { it.day }) logs.put(JSONObject().put("d", l.day).put("flow", l.flow).put("pain", l.pain).put("mu", l.mucus).put("mood", l.mood).apply { l.temp?.let { put("t", it) } }
                .put("lh", l.lh).put("pt", l.pregTest).put("med", l.medicine).put("note", l.note).put("sx", l.sex))
            pj.put("logs", logs).put("edits", JSONArray(p.edits.takeLast(200)))
            p.preg?.let { g -> pj.put("preg", JSONObject().apply { g.lmp?.let { put("lmp", it) }; g.scanDay?.let { put("scan", it) }; put("sga", g.scanGa); put("visits", JSONArray(g.visits.toList())); put("danger", JSONArray(g.danger.map { JSONArray().put(it.first).put(it.second) }))
                put("risk", g.highRisk); put("multi", g.multiple); put("kicks", JSONArray(g.kicks.takeLast(500))); g.endedDay?.let { put("end", it) }; put("endk", g.endedKind) }) }
            ppl.put(pid.toString(), pj)
        }
        return o.put("v", 1).put("people", ppl).toString()
    }
    private fun decode(s: String): CycleData {
        val ppl = JSONObject(s).getJSONObject("people"); val out = HashMap<Int, PersonCycle>()
        for (k in ppl.keys()) {
            val pj = ppl.getJSONObject(k); val la = pj.optJSONArray("logs") ?: JSONArray(); val logs = HashMap<Long, DayLog>()
            for (i in 0 until la.length()) { val l = la.getJSONObject(i); logs[l.getLong("d")] = DayLog(l.getLong("d"), l.optString("flow"), l.optInt("pain", -1), l.optString("mu"), l.optString("mood"), if (l.has("t")) l.getDouble("t") else null, l.optString("lh"), l.optString("pt"), l.optBoolean("med"), l.optString("note"), l.optBoolean("sx")) }
            val ea = pj.optJSONArray("edits") ?: JSONArray()
            val g = pj.optJSONObject("preg")?.let { q ->
                PregState(if (q.has("lmp")) q.getLong("lmp") else null, if (q.has("scan")) q.getLong("scan") else null, q.optInt("sga"), (0 until (q.optJSONArray("visits")?.length() ?: 0)).map { q.getJSONArray("visits").getInt(it) }.toSet(),
                    (0 until (q.optJSONArray("danger")?.length() ?: 0)).map { q.getJSONArray("danger").getJSONArray(it).let { a -> a.getLong(0) to a.getString(1) } }, q.optBoolean("risk"), q.optBoolean("multi"),
                    (0 until (q.optJSONArray("kicks")?.length() ?: 0)).map { q.getJSONArray("kicks").getLong(it) }, if (q.has("end")) q.getLong("end") else null, q.optString("endk"))
            }
            out[k.toInt()] = PersonCycle(logs, pj.optInt("ctx"), pj.optString("goal", "none"), g, (0 until ea.length()).map { ea.getString(it) }, pj.optLong("last"), pj.optBoolean("post"), pj.optBoolean("sex"))
        }
        return CycleData(out)
    }

    private fun write(d: CycleData) {
        val k = key ?: return; val s = salt ?: return
        val ct = Crypt.gcmSeal(k, encode(d).toByteArray())
        val tmp = File(ctx.filesDir, "cycle.state.tmp")
        tmp.writeBytes(byteArrayOf('K'.code.toByte(), 'C'.code.toByte(), 1) + s + ct)
        if (!tmp.renameTo(file)) { file.writeBytes(tmp.readBytes()); tmp.delete() }
    }

    fun create(pin: String) { val s = Crypt.random(16); salt = s; key = derive(pin, s); data = CycleData(); unlockedState = true; write(data!!); clearFails() }

    sealed class Unlock { object Ok : Unlock(); object Wrong : Unlock(); class Locked(val ms: Long) : Unlock(); object Corrupt : Unlock() }
    fun unlock(pin: String, now: Long = System.currentTimeMillis()): Unlock {
        val wait = lockedForMs(now); if (wait > 0) return Unlock.Locked(wait)
        val b = try { file.readBytes() } catch (_: Exception) { return Unlock.Corrupt }
        if (b.size < 40 || b[0] != 'K'.code.toByte() || b[1] != 'C'.code.toByte()) return Unlock.Corrupt
        val s = b.copyOfRange(3, 19)
        return try {
            val k = derive(pin, s); val plain = Crypt.gcmOpen(k, b.copyOfRange(19, b.size))
            key = k; salt = s; data = decode(String(plain)); unlockedState = true; clearFails(); Unlock.Ok
        } catch (e: java.security.GeneralSecurityException) { recordFail(now); val w = lockedForMs(now); if (w > 0) Unlock.Locked(w) else Unlock.Wrong }
        catch (e: Exception) { Unlock.Corrupt }
    }

    /** The decrypted cycle data as JSON, for the optional encrypted backup. Null while locked. It leaves this file only inside the backup password's encryption. */
    fun snapshotJson(): String? = if (unlocked) data?.let { encode(it) } else null

    /** Replaces the cycle data with a restored copy. Needs the store unlocked (so the PIN was entered). Only people in [allowed] are kept. */
    fun replaceFrom(json: String, allowed: Set<Int>) {
        if (!unlocked) throw IllegalStateException("locked")
        val n = decode(json)
        update { CycleData(n.people.filterKeys { it in allowed }) }
    }

    /** Leaves the key and every decoded value behind: used by quick exit, by going to the background and by delete-all. */
    fun lock() { key = null; data = null; unlockedState = false }

    @Synchronized fun update(f: (CycleData) -> CycleData) { val d = data ?: return; val n = f(d); data = n; write(n) }
    fun updatePerson(pid: Int, f: (PersonCycle) -> PersonCycle) = update { it.with(pid, f(it.of(pid))) }

    /** Re-encrypts under a new PIN. Needs the old PIN, so it cannot be used to bypass the lock. */
    fun rekey(oldPin: String, newPin: String): Boolean {
        if (!exists()) return true
        val u = unlock(oldPin); if (u != Unlock.Ok) return false
        val s = Crypt.random(16); salt = s; key = derive(newPin, s); write(data!!); return true
    }

    /** One action that really removes everything: the encrypted file, the lock counters and anything in memory. */
    fun deleteAll() { lock(); try { file.delete(); lockFile.delete(); File(ctx.filesDir, "cycle.state.tmp").delete() } catch (_: Exception) {} }
}
