package app.kipimo.core

import org.json.JSONArray
import org.json.JSONObject

/** App-level constants. The support address is NOT clinical content, so it lives here and not in the clinic config. Change it here only. */
object AppCfg {
    const val SUPPORT_EMAIL = "reindev.official@gmail.com"
    const val DEV_NAME = "Rein"
    const val DEV_LINKEDIN = "https://www.linkedin.com/in/rein254"
    const val ENGINE_VERSION = "kipimo-1.0.0"
}

enum class SupportKind(val tag: String, val titleKey: String) {
    HELP("help", "Get some help"), FEATURE("feature", "Feature request"), BUG("bug", "Report a bug"), CRASH("crash", "Report a crash"), CUSTOM("custom feature, private", "Request a private custom feature")
}

object Support {
    /** "[Kipimo help]". With a disguised app name (discreet mode) the neutral name is used instead of "Kipimo". */
    fun subject(kind: SupportKind, appName: String = "Kipimo"): String = "[$appName ${kind.tag}]"

    fun template(kind: SupportKind): String = when (kind) {
        SupportKind.HELP -> "What I was trying to do:\n\nWhat happened:\n\n"
        SupportKind.FEATURE -> "What I would like the app to do:\n\nWhy it would help:\n\n"
        SupportKind.BUG -> "What I did:\n\nWhat I expected:\n\nWhat happened instead:\n\n"
        SupportKind.CRASH -> "What I was doing when the app closed:\n\n"
        SupportKind.CUSTOM -> "What I need:\n\nWho will use it:\n\nHow urgent it is:\n\n"
    }

    /** RFC 6068: every byte of the UTF-8 text except unreserved characters is percent-encoded, line breaks become CRLF. */
    fun encode(s: String): String {
        val sb = StringBuilder()
        for (b in s.replace("\r\n", "\n").replace("\n", "\r\n").toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            if ((c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) || (c in '0'.code..'9'.code) || c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code) sb.append(c.toChar())
            else sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
        return sb.toString()
    }
    fun mailto(to: String, subject: String, body: String): String = "mailto:$to?subject=${encode(subject)}&body=${encode(body)}"
    fun decode(s: String): String {
        val out = java.io.ByteArrayOutputStream(); var i = 0
        while (i < s.length) { if (s[i] == '%' && i + 2 < s.length) { out.write(s.substring(i + 1, i + 3).toInt(16)); i += 3 } else { out.write(s[i].toString().toByteArray(Charsets.UTF_8)); i++ } }
        return String(out.toByteArray(), Charsets.UTF_8).replace("\r\n", "\n")
    }

    const val MAX_URL_BODY = 1800   // many mail apps refuse long mailto links
    const val FULL_LOG_NOTE = "Full log copied or saved. Attach if asked."

    /** What is sent: the person's text, then (only when the toggle is on) the diagnostic lines, most recent first, trimmed to fit a mailto link. */
    fun composeBody(userText: String, includeDiag: Boolean, diagLines: List<String>, maxLen: Int = MAX_URL_BODY): String {
        if (!includeDiag || diagLines.isEmpty()) return userText
        val head = userText.trimEnd() + "\n\n--- diagnostic info (you can delete these lines) ---\n"
        val tail = "\n$FULL_LOG_NOTE"
        val sb = StringBuilder(head); var trimmed = false
        for (l in diagLines) { if (encode(sb.toString() + l + "\n" + tail).length > maxLen) { trimmed = true; break }; sb.append(l).append('\n') }
        if (trimmed) sb.append("(older lines left out, see the full log)\n")
        return sb.toString() + tail
    }

    val SENSITIVE_WORDS = listOf("period", "fertile", "pregnan", "ovulat", "menstru", "antenatal", "cycle")
    /** In discreet mode no support text may contain these words. */
    fun discreetSafe(text: String): Boolean { val t = text.lowercase(); return SENSITIVE_WORDS.none { t.contains(it) } }
}

// ---------------- diagnostics ----------------
class DiagEntry(val ts: Long, val type: String, val tool: String = "", val code: String = "", val errorName: String = "", val location: String = "", val stack: List<String> = emptyList()) {
    fun toJson(): JSONObject = JSONObject().put("ts", ts).put("type", type).put("tool", tool).put("code", code).put("error", errorName).put("loc", location).put("stack", JSONArray(stack))
    companion object { fun fromJson(j: JSONObject) = DiagEntry(j.optLong("ts"), j.optString("type"), j.optString("tool"), j.optString("code"), j.optString("error"), j.optString("loc"), (0 until (j.optJSONArray("stack")?.length() ?: 0)).map { j.getJSONArray("stack").getString(it) }) }
}

object Diag {
    const val MAX_ENTRIES = 50
    private val TOOL_IDS = setOf("crt", "rr", "pupil", "tremor", "gait", "cough", "spiro", "pd", "fit", "cycle", "preg", "mozzie", "sync", "config", "app")
    private val CODE = Regex("^[a-z0-9_]{1,40}$")
    private val ERROR = Regex("^[A-Za-z0-9_.$]{1,80}$")
    private val LOC = Regex("^[A-Za-z0-9_.$]{1,80}\\.kt:[0-9]{1,5}$|^[A-Za-z0-9_.$]{1,80}$")
    private val FRAME = Regex("^[A-Za-z0-9_.$<>]{1,120}\\([A-Za-z0-9_.]{1,60}:[0-9]{1,5}\\)$")

    /** A failure of a tool with a reason code only. Anything not matching the allow-list is dropped. Practice sessions are never recorded. */
    fun failure(ts: Long, tool: String, code: String, practice: Boolean): DiagEntry? =
        if (practice || tool !in TOOL_IDS || !CODE.matches(code)) null else DiagEntry(ts, "fail", tool = tool, code = code)

    /** Crash records carry the exception CLASS name, a location and stack frames. The exception MESSAGE is never recorded because it can hold data. */
    fun crash(ts: Long, t: Throwable): DiagEntry {
        val name = t.javaClass.name.takeIf { ERROR.matches(it) } ?: "Throwable"
        val frames = t.stackTrace.take(8).mapNotNull { f -> val s = "${f.className}.${f.methodName}(${f.fileName ?: "Unknown"}:${maxOf(f.lineNumber, 0)})"; if (FRAME.matches(s)) s else null }
        val loc = t.stackTrace.firstOrNull()?.let { "${it.fileName ?: "Unknown"}:${maxOf(it.lineNumber, 0)}" }?.takeIf { LOC.matches(it) } ?: ""
        return DiagEntry(ts, "crash", tool = "app", errorName = name, location = loc, stack = frames)
    }

    class Env(val appVersion: String, val engineVersion: String, val configVersion: String, val os: String, val device: String, val screen: String, val language: String, val theme: String, val simple: Boolean, val highContrast: Boolean, val practice: Boolean)

    /** The only place diagnostic text is produced, and it is produced from structured fields only. */
    fun lines(env: Env, entries: List<DiagEntry>, forCrash: Boolean): List<String> {
        val out = ArrayList<String>()
        out.add("app_version=${clean(env.appVersion)}"); out.add("engine_version=${clean(env.engineVersion)}"); out.add("config_version=${clean(env.configVersion)}")
        out.add("os=${clean(env.os)}"); out.add("device_model=${clean(env.device)}"); out.add("screen=${clean(env.screen)}"); out.add("language=${clean(env.language)}"); out.add("theme=${clean(env.theme)}")
        out.add("flags=simple:${if (env.simple) 1 else 0},high_contrast:${if (env.highContrast) 1 else 0},practice:${if (env.practice) 1 else 0}")
        val recent = entries.sortedByDescending { it.ts }
        for (e in recent.filter { it.type == "fail" }.take(20)) out.add("failure: ${e.tool}: ${e.code}")
        if (forCrash) recent.firstOrNull { it.type == "crash" }?.let { c -> out.add("crash: ${c.errorName} at ${c.location}"); for (f in c.stack) out.add("  at $f") }
        return out
    }
    private val SAFE = Regex("[^A-Za-z0-9 _.,:;()/+x-]")
    private fun clean(s: String) = SAFE.replace(s, "").take(80)

    fun encodeAll(e: List<DiagEntry>): String = JSONArray(e.takeLast(MAX_ENTRIES).map { it.toJson() }).toString()
    fun decodeAll(s: String): List<DiagEntry> = try { val a = JSONArray(s); (0 until a.length()).map { DiagEntry.fromJson(a.getJSONObject(it)) } } catch (e: Exception) { emptyList() }
    fun push(list: List<DiagEntry>, e: DiagEntry): List<DiagEntry> = (list + e).takeLast(MAX_ENTRIES)
}
