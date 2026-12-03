package app.kipimo.core

import org.json.JSONObject

/** Disclaimer registry. The exact final lines come from shared/clinical_strings.json, which has an approval entry in config/changelog.json. */
object Disc {
    @Volatile private var data: JSONObject? = null
    fun init(json: String) { data = JSONObject(json) }
    private val FALLBACK = mapOf(
        "pd" to ("Not proven yet. Please consult your nearest medical facility." to "Haijathibitishwa bado. Tafadhali wasiliana na kituo cha afya kilicho karibu nawe."),
        "fit" to ("Not proven yet. A qualified optician must confirm these measurements before lenses are made." to "Haijathibitishwa bado. Mtaalamu wa miwani aliyehitimu athibitishe vipimo hivi kabla ya lenzi kutengenezwa."),
        "cycle" to ("Estimate only. Not a contraceptive and not a diagnosis. Please consult your nearest medical facility." to "Makadirio tu. Si njia ya kuzuia mimba wala utambuzi. Tafadhali wasiliana na kituo cha afya kilicho karibu nawe."))
    /** kind: pd | fit | cycle. Always one line. */
    fun line(kind: String, lang: String): String {
        val d = data?.optJSONObject("disclaimers")?.optJSONObject(kind)
        if (d != null) return d.optString(Langs.valid(lang)).ifEmpty { d.optString("en") }
        val f = FALLBACK[kind] ?: return ""
        return if (lang == "sw") f.second else f.first
    }
    fun all(lang: String): List<String> = listOf("pd", "fit", "cycle").map { line(it, lang) }
}
