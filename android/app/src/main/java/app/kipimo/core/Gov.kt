package app.kipimo.core

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/** Port of backend/src/bundle.hpp. The app trusts the public key built into it; whoever builds the app controls that key. This stops casual edits, it is not a device-security claim. */
object Gov {
    fun sha256Hex(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun unhex(s: String): ByteArray? = if (s.length % 2 != 0 || !s.all { it in "0123456789abcdefABCDEF" }) null else ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // ---------------- ECDSA P-256 verification using the JDK ----------------
    private val SPKI_P256 = unhex("3059301306072a8648ce3d020106082a8648ce3d030107034200")!!
    private fun derInt(b: ByteArray): ByteArray { var i = 0; while (i < b.size - 1 && b[i] == 0.toByte()) i++; var v = b.copyOfRange(i, b.size); if (v[0] < 0) v = byteArrayOf(0) + v; return byteArrayOf(0x02, v.size.toByte()) + v }
    /** P1363 (r || s) to the DER form the JDK expects. */
    private fun toDer(sig: ByteArray): ByteArray { val r = derInt(sig.copyOfRange(0, 32)); val s = derInt(sig.copyOfRange(32, 64)); return byteArrayOf(0x30, (r.size + s.size).toByte()) + r + s }
    fun verify(pubHex: String, message: ByteArray, sigHex: String): Boolean {
        return try {
            val pub = unhex(pubHex) ?: return false; val sig = unhex(sigHex) ?: return false
            if (pub.size != 65 || pub[0] != 4.toByte() || sig.size != 64) return false
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(SPKI_P256 + pub))
            val s = Signature.getInstance("SHA256withECDSA"); s.initVerify(key); s.update(message); s.verify(toDer(sig))
        } catch (e: Exception) { false }
    }

    // ---------------- hash-chained change log ----------------
    class LogEntry(val seq: Long, val item: String, val old: String, val new: String, val stOld: String, val stNew: String, val proposedBy: String, val approvedBy: String, val date: String, val reason: String,
                   val studyId: String, val configVersion: Long, val prev: String, val hash: String)
    fun entryHash(e: LogEntry): String { val s = "\u001f"; return sha256Hex(listOf(e.prev, e.seq.toString(), e.item, e.old, e.new, e.stOld, e.stNew, e.proposedBy, e.approvedBy, e.date, e.reason, e.studyId, e.configVersion.toString()).joinToString(s)) }
    fun logFrom(a: JSONArray): List<LogEntry> = (0 until a.length()).map { i -> val j = a.getJSONObject(i)
        LogEntry(j.optLong("seq"), j.optString("item"), j.optString("old"), j.optString("new"), j.optString("status_old"), j.optString("status_new"), j.optString("proposed_by"), j.optString("approved_by"), j.optString("date"), j.optString("reason"), j.optString("study_id"), j.optLong("config_version"), j.optString("prev"), j.optString("hash")) }
    class Chain(val ok: Boolean, val badIndex: Int, val head: String, val why: String)
    fun verifyChain(log: List<LogEntry>): Chain {
        var prev = "0".repeat(64); var seq = 1L
        for ((i, e) in log.withIndex()) {
            if (e.prev != prev) return Chain(false, i, "", "broken link")
            if (e.seq != seq) return Chain(false, i, "", "sequence gap or reorder")
            if (entryHash(e) != e.hash) return Chain(false, i, "", "entry edited")
            prev = e.hash; seq++
        }
        return Chain(true, -1, prev, "")
    }
    /** A disclaimer whose current text has no approval entry in the change log fails the build. */
    fun unapprovedDisclaimers(texts: Map<String, String>, log: List<LogEntry>): List<String> = texts.filter { (id, t) -> log.none { it.item == "disclaimer.$id" && it.new == sha256Hex(t) && it.approvedBy.isNotEmpty() } }.keys.toList()

    // ---------------- wording lint ----------------
    private val NEG = listOf("not ", "not clinically ", "never ", "not yet ", "not been ")
    fun bannedHits(text: String, banned: List<String>): List<String> {
        val t = text.lowercase(); val hits = ArrayList<String>()
        for (b in banned) {
            val p = b.lowercase(); if (p.isEmpty()) continue
            var pos = t.indexOf(p)
            while (pos >= 0) {
                if (p == "validated" && NEG.any { pos >= it.length && t.regionMatches(pos - it.length, it, 0, it.length) }) { pos = t.indexOf(p, pos + p.length); continue }
                hits.add(b); break
            }
        }
        val q = t.indexOf("high chance of getting pregnant")
        if (q >= 0) { val s = t.lastIndexOf('.', q).let { if (it < 0) 0 else it }; val e = t.indexOf('.', q).let { if (it < 0) t.length else it }; if (!t.substring(s, e).contains("estimate")) hits.add("unqualified high chance of getting pregnant") }
        return hits
    }

    // ---------------- language packs ----------------
    val REQUIRED = listOf("disclaimer_pd", "disclaimer_fit", "disclaimer_cycle", "danger_msg", "emergency_text", "accuracy_guide")
    class LangPack(val code: String, val name: String, val reviewStatus: String, val reviewer: String, val strings: Map<String, String>)
    fun packComplete(p: LangPack) = REQUIRED.all { !p.strings[it].isNullOrEmpty() }
    fun packSelectable(p: LangPack) = packComplete(p) && p.reviewStatus == "reviewed" && p.reviewer.isNotEmpty()
    fun packShowsReviewBanner(p: LangPack) = p.reviewStatus != "reviewed"

    // ---------------- signed bundle ----------------
    val NEVER_DISABLED = setOf("emergency", "danger_signs", "disclaimers", "about", "support", "backup", "delete_data", "medicine_reminders", "danger_reminders")
    val SWITCHABLE = listOf("pd", "fit", "cycle", "preg", "study", "raw_trace", "qr_verify")
    class ToolFlag(val enabled: Boolean = true, val msgEn: String = "", val msgSw: String = "", val minApp: String = "", val reason: String = "")
    class DiffRow(val key: String, val old: String, val new: String, val oldStatus: String, val newStatus: String)
    class Applied(val cfg: ClinicCfg) {
        var accepted = false; var signatureOk = false; var expired = false; var downgrade = false; var logOk = true
        var reason = ""; var notice = ""; var version = 0L; var newKey = ""
        val ignoredFitted = ArrayList<String>(); val diff = ArrayList<DiffRow>(); val tools = HashMap<String, ToolFlag>()
    }
    class AuditRow(val day: Long, val role: String, val action: String, val old: String, val new: String)

    private fun repr(i: CfgItem): String = if (i.isText) i.text else String.format(java.util.Locale.US, "%.10g", i.value).let { s -> if (s.contains('.') && !s.contains('e')) s.trimEnd('0').trimEnd('.') else s }
    fun versionGe(a: String, b: String): Boolean {
        fun p(s: String) = s.split(".").map { it.toIntOrNull() ?: 0 }.let { it + List(maxOf(0, 3 - it.size)) { 0 } }
        val x = p(a); val y = p(b); for (i in 0 until 3) { if (x[i] != y[i]) return x[i] > y[i] }; return true
    }

    class ConfigManager(private val defaultsJson: String, private var keyHex: String) {
        var cfg: ClinicCfg = ClinicCfg.defaults(defaultsJson); private set
        var tools: Map<String, ToolFlag> = SWITCHABLE.associateWith { ToolFlag() }; private set
        var version = 0L; private set
        var signed = false; private set
        val audit = ArrayList<AuditRow>()
        private class Hist(val text: String, val keyHex: String)
        private val hist = ArrayList<Hist>()
        val historySize: Int get() = hist.size
        val trustedKey: String get() = keyHex
        val unsignedBanner: Boolean get() = !signed

        fun toolEnabled(id: String, appVersion: String = "99.0.0"): Boolean {
            if (id in NEVER_DISABLED) return true
            val t = tools[id] ?: return true
            if (!t.enabled) return false
            return t.minApp.isEmpty() || versionGe(appVersion, t.minApp)
        }
        fun toolMessage(id: String, lang: String): String { val base = "Temporarily unavailable. Please update the app or try again later."; val t = tools[id] ?: return base; val m = if (lang == "sw") t.msgSw else t.msgEn; return if (m.isEmpty()) base else "$base $m" }

        fun preview(bundleText: String, today: Long): Applied {
            val a = Applied(ClinicCfg.defaults(defaultsJson)); for (t in SWITCHABLE) a.tools[t] = ToolFlag()
            try {
                val b = JSONObject(bundleText); val payload = b.optString("payload")
                if (b.optString("format") != "kipimo-config-bundle-1" || payload.isEmpty()) { a.reason = "not a Kipimo bundle"; return a }
                val p = JSONObject(payload); a.version = p.optLong("config_version")
                a.signatureOk = verify(keyHex, payload.toByteArray(), b.optString("sig"))
                if (p.has("expires_at") && today > p.optLong("expires_at")) a.expired = true
                val trusted = a.signatureOk && !a.expired
                if (a.version <= version && version > 0) { a.downgrade = true; a.reason = "older or same version"; return a }
                if (a.version < 1) { a.reason = "bad config_version"; return a }
                p.optJSONArray("changelog")?.let { lg ->
                    val c = verifyChain(logFrom(lg))
                    if (!c.ok || (p.optString("changelog_head").isNotEmpty() && c.head != p.optString("changelog_head"))) { a.logOk = false; if (trusted) { a.reason = "change log does not verify"; return a } }
                }
                val items = p.optJSONObject("items") ?: run { a.reason = "no items"; return a }
                for (k in items.keys()) {
                    val tgt = a.cfg.find(k) ?: run { a.reason = "unknown key $k"; return a }
                    val e = items.getJSONObject(k); val st = e.optString("status")
                    if (st !in ClinicCfg.STATUSES) { a.reason = "bad status for $k"; return a }
                    if ((st == "clinic-approved" || st == "fitted-by-study") && !trusted) { a.ignoredFitted.add(k); continue }
                    tgt.status = st; tgt.source = e.optString("source", tgt.source)
                    if (tgt.isText) { val t = e.optString("text"); if (t.isEmpty()) { a.reason = "empty list $k"; return a }; tgt.text = t }
                    else { if (!e.has("value")) { a.reason = "bad value for $k"; return a }; val v = e.getDouble("value"); if (v < tgt.lo || v > tgt.hi) { a.reason = "$k out of range"; return a }; tgt.value = v }
                }
                a.cfg.version = a.version.toString()
                p.optJSONObject("tools")?.let { tl -> for (k in tl.keys()) { if (k !in SWITCHABLE) continue; val x = tl.getJSONObject(k); if (trusted) a.tools[k] = ToolFlag(x.optBoolean("enabled", true), x.optString("message_en"), x.optString("message_sw"), x.optString("min_app_version"), x.optString("reason_code")) } }
                if (trusted) a.newKey = p.optString("new_public_key")
                for (n in a.cfg.items) { val o = cfg.find(n.key) ?: continue; val ov = repr(o); val nv = repr(n); if (ov != nv || o.status != n.status) a.diff.add(DiffRow(n.key, ov, nv, o.status, n.status)) }
                for ((k, v) in a.tools) { val oe = tools[k]?.enabled ?: true; if (oe != v.enabled) a.diff.add(DiffRow("tool.$k", if (oe) "enabled" else "disabled", if (v.enabled) "enabled" else "disabled", "", "")) }
                a.accepted = true
                a.notice = if (trusted) "" else if (a.expired) "Unsigned config: this bundle has expired. Corrections are ignored." else "Unsigned config. Corrections from study fits are ignored."
                return a
            } catch (e: Exception) { a.reason = "invalid bundle: " + (e.message ?: ""); return a }
        }

        /** The user pressed Apply. Never silent, always logged. */
        fun apply(bundleText: String, today: Long, role: String): String? {
            val a = preview(bundleText, today); if (!a.accepted) return a.reason
            val trusted = a.signatureOk && !a.expired
            if (trusted) { hist.add(Hist(bundleText, keyHex)); if (hist.size > 3) hist.removeAt(0) }
            audit.add(AuditRow(today, role, "apply_config", version.toString(), a.version.toString() + if (trusted) " signed" else " unsigned"))
            cfg = a.cfg; tools = a.tools; version = a.version; signed = trusted
            if (trusted && a.newKey.isNotEmpty()) keyHex = a.newKey
            return null
        }

        fun rollback(today: Long, role: String): String? {
            if (hist.size < 2) return "no earlier verified bundle"
            hist.removeAt(hist.size - 1); val prev = hist.last()
            val tmp = ConfigManager(defaultsJson, prev.keyHex); val a = tmp.preview(prev.text, today)
            if (!a.accepted || !a.signatureOk) return "the earlier bundle no longer verifies"
            audit.add(AuditRow(today, role, "rollback_config", version.toString(), a.version.toString()))
            cfg = a.cfg; tools = a.tools; version = a.version; signed = true; keyHex = if (a.newKey.isNotEmpty()) a.newKey else prev.keyHex
            return null
        }
    }

    @Suppress("unused") private fun unusedBig() = BigInteger.ZERO
}
