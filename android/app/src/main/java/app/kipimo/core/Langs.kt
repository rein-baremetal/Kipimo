package app.kipimo.core

import org.json.JSONObject

/**
 * The languages the app can show. English is the default and the key of every string.
 * sw, fr, pt, hi are looked up by the English text; anything missing is shown in English.
 * All of them are first drafts that need native-speaker and clinician review.
 */
object Langs {
    class L(val code: String, val name: String, val locale: String)
    val all = listOf(
        L("en", "English", "en"), L("sw", "Kiswahili", "sw"), L("fr", "Français", "fr"),
        L("pt", "Português", "pt"), L("hi", "हिन्दी", "hi")
    )
    val codes: Set<String> = all.map { it.code }.toSet()
    fun valid(c: String?): String = if (c != null && c in codes) c else "en"
    fun nameOf(c: String): String = all.firstOrNull { it.code == c }?.name ?: "English"
    fun locale(c: String): String = all.firstOrNull { it.code == c }?.locale ?: "en"

    @Volatile private var tables: Map<String, Map<String, String>> = emptyMap()
    fun init(json: String) {
        try {
            val langs = JSONObject(json).getJSONObject("langs")
            tables = langs.keys().asSequence().associateWith { code ->
                val o = langs.getJSONObject(code); o.keys().asSequence().associateWith { o.getString(it) }
            }
        } catch (_: Exception) { tables = emptyMap() }
    }
    fun extra(code: String, key: String): String? = tables[code]?.get(key)
}
