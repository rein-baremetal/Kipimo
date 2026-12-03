package app.kipimo.net

import android.content.Context
import app.kipimo.core.*
import app.kipimo.data.Codec
import app.kipimo.data.Crypt
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Opt-in sync. Every record is encrypted on the phone with a key derived from a passphrase that never leaves it, so the server only
 * ever stores opaque blobs and revision numbers. Rule on conflicts: the server copy wins and the app says so.
 */
class Sync(private val ctx: Context) {
    class Outcome(val data: AppData, val msg: String, val ok: Boolean)

    private class Entry(val hash: String, val rev: Long)
    private val stateFile = File(ctx.filesDir, "sync.state")
    private var access: String? = null
    private var accessExp = 0L

    private fun loadState(): MutableMap<String, Entry> {
        val m = HashMap<String, Entry>()
        try { val o = JSONObject(String(Crypt.openLocal(stateFile.readBytes()))); o.keys().forEach { k -> val e = o.getJSONObject(k); m[k] = Entry(e.getString("h"), e.getLong("r")) } } catch (_: Exception) {}
        return m
    }
    private fun saveState(m: Map<String, Entry>) { val o = JSONObject(); m.forEach { (k, v) -> o.put(k, JSONObject().put("h", v.hash).put("r", v.rev)) }; stateFile.writeBytes(Crypt.sealLocal(o.toString().toByteArray())) }
    fun forget() { stateFile.delete(); access = null }

    private fun sha(s: String) = Crypt.b64(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))

    /** Sign in (or create the account), then set up the encryption key. Returns updated prefs or an error string. */
    fun enable(d: AppData, handle: String, password: String, passphrase: String, create: Boolean): Pair<Prefs?, String> {
        val body = JSONObject().put("handle", handle).put("password", password).put("device", "android")
        val r = Http.call("POST", if (create) "/v1/auth/register" else "/v1/auth/login", body)
        if (r.body == null || r.status !in 200..299) return null to (r.error ?: "Could not sign in")
        access = r.body.optString("access_token"); accessExp = System.currentTimeMillis() + 14 * 60_000
        val refresh = r.body.optString("refresh_token")
        // The salt is not secret. It is stored once so every phone derives the same key from the same passphrase.
        val pull = Http.call("GET", "/v1/sync/pull?since=0&limit=500", null, access)
        var salt: String? = null
        pull.body?.optJSONArray("records")?.let { a -> for (i in 0 until a.length()) { val x = a.getJSONObject(i); if (x.optString("coll") == "meta" && x.optString("id") == "salt") salt = x.optString("data") } }
        if (salt == null) {
            salt = Crypt.b64(Crypt.random(16))
            val p = Http.call("POST", "/v1/sync/push", JSONObject().put("records", JSONArray().put(JSONObject().put("coll", "meta").put("id", "salt").put("base", 0).put("data", salt))), access)
            if (p.status !in 200..299) return null to (p.error ?: "Could not save settings on the server")
        }
        val key = Crypt.b64(Crypt.pbkdf2(passphrase.toCharArray(), Crypt.unb64(salt!!), 210_000))
        forget(); access = r.body.optString("access_token")
        return d.prefs.copy(syncOn = true, syncKey = key, syncHandle = handle, syncRefresh = refresh, syncSalt = salt!!, syncRev = 0L) to "ok"
    }

    private fun token(p: Prefs): Pair<String?, Prefs> {
        if (access != null && System.currentTimeMillis() < accessExp) return access to p
        val r = Http.call("POST", "/v1/auth/refresh", JSONObject().put("refresh_token", p.syncRefresh))
        if (r.body == null || r.status !in 200..299) return null to p
        access = r.body.optString("access_token"); accessExp = System.currentTimeMillis() + 14 * 60_000
        return access to p.copy(syncRefresh = r.body.optString("refresh_token"))
    }

    private fun enc(key: ByteArray, plain: String) = Crypt.b64u(Crypt.gcmSeal(key, plain.toByteArray()))
    private fun dec(key: ByteArray, s: String) = String(Crypt.gcmOpen(key, Crypt.unb64u(s)))

    fun run(start: AppData): Outcome {
        var d = start
        if (!d.prefs.syncOn || d.prefs.syncKey.isEmpty()) return Outcome(d, "Sync is off", false)
        val (tok, p0) = token(d.prefs)
        if (tok == null) return Outcome(d, "Please sign in again", false)
        d = d.copy(prefs = p0)
        val key = Crypt.unb64(d.prefs.syncKey)
        val state = loadState()
        var pulled = 0; var pushed = 0; var conflicts = 0

        // 1. pull
        var since = d.prefs.syncRev; var more = true; var guard = 0
        while (more && guard++ < 200) {
            val r = Http.call("GET", "/v1/sync/pull?since=$since&limit=500", null, tok)
            val b = r.body ?: return Outcome(d, r.error ?: "Sync failed", false)
            val a = b.optJSONArray("records") ?: JSONArray()
            var people = d.people; var readings = d.readings; var meds = d.meds
            for (i in 0 until a.length()) {
                val x = a.getJSONObject(i); val coll = x.optString("coll"); val id = x.optString("id"); val rev = x.optLong("rev"); val k = "$coll:$id"
                if (coll == "meta") continue
                val iid = id.toIntOrNull() ?: continue
                if (x.optBoolean("deleted")) {
                    when (coll) { "people" -> people = people.filter { it.id != iid }; "readings" -> readings = readings.filter { it.id != iid }; "meds" -> meds = meds.filter { it.id != iid } }
                    state.remove(k); pulled++; continue
                }
                val plain = try { dec(key, x.optString("data")) } catch (e: Exception) { continue }
                val o = try { JSONObject(plain) } catch (e: Exception) { continue }
                when (coll) {
                    "people" -> { val v = Codec.person(o); people = people.filter { it.id != v.id } + v }
                    "readings" -> Codec.reading(o)?.let { v -> readings = (readings.filter { it.id != v.id } + v).sortedByDescending { it.ts } }
                    "meds" -> Codec.med(o)?.let { v -> meds = meds.filter { it.id != v.id } + v }
                    else -> continue
                }
                state[k] = Entry(sha(plain), rev); pulled++
            }
            if (people.isEmpty()) people = d.people
            d = d.copy(people = people, readings = readings, meds = meds, cur = if (people.any { it.id == d.cur }) d.cur else people[0].id,
                nid = maxOf(d.nid, (readings.maxOfOrNull { it.id } ?: 0) + 1), npid = maxOf(d.npid, people.maxOf { it.id } + 1), nmed = maxOf(d.nmed, (meds.maxOfOrNull { it.id } ?: 0) + 1))
            since = b.optLong("next", since); more = b.optBoolean("more")
        }

        // 2. push what changed locally (including deletions)
        class Out(val coll: String, val id: String, val plain: String?)
        val outs = ArrayList<Out>(); val live = HashSet<String>()
        fun consider(coll: String, id: Int, json: JSONObject) { val pl = json.toString(); val k = "$coll:$id"; live.add(k); if (state[k]?.hash != sha(pl)) outs.add(Out(coll, id.toString(), pl)) }
        d.people.forEach { consider("people", it.id, Codec.person(it)) }
        d.readings.forEach { consider("readings", it.id, Codec.reading(it)) }
        d.meds.forEach { consider("meds", it.id, Codec.med(it)) }
        state.keys.filter { it !in live }.forEach { k -> outs.add(Out(k.substringBefore(':'), k.substringAfter(':'), null)) }
        var i = 0
        while (i < outs.size) {
            val chunk = outs.subList(i, minOf(outs.size, i + 100)); i += 100
            val arr = JSONArray()
            chunk.forEach { o -> val k = "${o.coll}:${o.id}"; val j = JSONObject().put("coll", o.coll).put("id", o.id).put("base", state[k]?.rev ?: 0L)
                if (o.plain == null) j.put("deleted", true) else j.put("data", enc(key, o.plain)); arr.put(j) }
            val r = Http.call("POST", "/v1/sync/push", JSONObject().put("records", arr), tok)
            val res = r.body?.optJSONArray("results") ?: return Outcome(d, r.error ?: "Sync failed", false)
            for (n in 0 until res.length()) {
                val x = res.getJSONObject(n); val o = chunk[n]; val k = "${o.coll}:${o.id}"
                when (x.optString("status")) {
                    "ok" -> { pushed++; if (o.plain == null) state.remove(k) else state[k] = Entry(sha(o.plain), x.optLong("rev")) }
                    "conflict" -> conflicts++   // picked up by the next pull, which brings the server copy
                }
            }
        }
        saveState(state)
        d = d.copy(prefs = d.prefs.copy(syncRev = since))
        val msg = if (conflicts > 0) "Synced. $conflicts change${if (conflicts > 1) "s" else ""} conflicted and the server copy was kept" else "Synced. $pulled received, $pushed sent"
        return Outcome(d, msg, true)
    }

    /** Opt-in, de-identified accuracy pairs for the study. No names, no account id, no times finer than a day. */
    fun uploadStudy(d: AppData): String {
        val (tok, _) = token(d.prefs); if (tok == null) return "Please sign in again"
        val arr = JSONArray()
        d.readings.filter { it.refv != null && it.lvl != "fail" && it.big.toDoubleOrNull() != null && Tools.REF[it.tool]?.third == true }.takeLast(500).forEach { r ->
            arr.put(JSONObject().put("tool", r.tool).put("tier", r.tier ?: "entry").put("app", r.big.toDouble()).put("ref", r.refv).put("q", r.q ?: 0).put("skin", r.skin).put("site", d.prefs.site))
        }
        if (arr.length() == 0) return "No reference pairs to send"
        val r = Http.call("POST", "/v1/study/pairs", JSONObject().put("pairs", arr), tok)
        return if (r.status in 200..299) "Sent ${r.body?.optInt("accepted")} pairs" else (r.error ?: "Failed")
    }

    fun deleteAccount(d: AppData, password: String): String {
        val (tok, _) = token(d.prefs); if (tok == null) return "Please sign in again"
        val r = Http.call("DELETE", "/v1/account", JSONObject().put("password", password), tok)
        if (r.status in 200..299) forget()
        return if (r.status in 200..299) "ok" else (r.error ?: "Failed")
    }
}
