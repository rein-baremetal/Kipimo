package app.kipimo.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import app.kipimo.data.AppStore

@Immutable
class Tok(
    val dark: Boolean, val bg: Color, val surface: Color, val surface2: Color, val segOn: Color, val fg: Color, val fg2: Color, val fg3: Color, val sep: Color,
    val tint: Color, val ok: Color, val warn: Color, val bad: Color, val info: Color, val bar: Color, val shadow: Color,
)

private fun c(hex: Long) = Color(hex or 0xFF000000)
private fun rgba(r: Int, g: Int, b: Int, a: Float) = Color(r / 255f, g / 255f, b / 255f, a)

val LightTok = Tok(false, c(0xF2F2F7), c(0xFFFFFF), c(0xECECF1), c(0xFFFFFF), c(0x000000), rgba(60, 60, 67, .62f), rgba(60, 60, 67, .3f), rgba(60, 60, 67, .16f),
    c(0xE5364B), c(0x2BA84A), c(0xD97A00), c(0xE5342B), c(0x0A7AFF), rgba(249, 249, 249, .86f), rgba(0, 0, 0, .18f))
val DarkTok = Tok(true, c(0x000000), c(0x1C1C1E), c(0x2C2C2E), c(0x636366), c(0xFFFFFF), rgba(235, 235, 245, .6f), rgba(235, 235, 245, .3f), rgba(84, 84, 88, .65f),
    c(0xFF5468), c(0x30D158), c(0xFF9F0A), c(0xFF453A), c(0x0A84FF), rgba(28, 28, 30, .86f), rgba(0, 0, 0, .5f))

val LocalTok = staticCompositionLocalOf { LightTok }

fun withHc(t: Tok): Tok = Tok(t.dark, t.bg, t.surface, t.surface2, t.segOn, t.fg, t.fg.copy(alpha = .86f), t.fg.copy(alpha = .55f), t.fg.copy(alpha = .38f), t.tint, t.ok, t.warn, t.bad, t.info, t.bar, t.shadow)

val AVC = listOf(c(0xFF6B57), c(0x0A84FF), c(0x2FB554), c(0xAF52DE), c(0xFF9F0A), c(0x14A8C9))
val GREY = c(0x8E8E93)

fun Tok.lvl(l: String): Color = when (l) { "ok" -> ok; "warn" -> warn; "bad" -> bad; "info" -> info; else -> fg2 }
/** color-mix(in srgb, x p%, surface) from the prototype. */
fun Tok.mix(x: Color, p: Float, over: Color = surface): Color = x.copy(alpha = p).compositeOver(over)

@Composable
fun KipimoTheme(theme: String, hc: Boolean, large: Boolean, accent: Int = -1, font: String = "system", content: @Composable () -> Unit) {
    val dark = when (theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    val tok = (if (dark) DarkTok else LightTok).let { if (hc) withHc(it) else it }.let { if (accent in 0..359) withAccent(it, accent) else it }
    val d = LocalDensity.current
    val dens = if (large) Density(d.density, d.fontScale * 1.12f) else d
    val fam = fontFamilyOf(font)
    CompositionLocalProvider(LocalTok provides tok, LocalDensity provides dens, androidx.compose.material3.LocalTextStyle provides androidx.compose.material3.LocalTextStyle.current.merge(androidx.compose.ui.text.TextStyle(fontFamily = fam))) { content() }
}

/** The accent replaces the tint only. Status colours (ok, warn, bad) keep their meaning whatever the person picks. */
fun withAccent(t: Tok, hue: Int): Tok = Tok(t.dark, t.bg, t.surface, t.surface2, t.segOn, t.fg, t.fg2, t.fg3, t.sep, c(app.kipimo.core.Accent.rgb(hue, t.dark).toLong()), t.ok, t.warn, t.bad, t.info, t.bar, t.shadow)

/** Built-in system families only, so nothing is downloaded and the app stays small. Devanagari and other scripts use the phone's own font. */
fun fontFamilyOf(f: String): androidx.compose.ui.text.font.FontFamily? = when (f) {
    "serif" -> androidx.compose.ui.text.font.FontFamily.Serif
    "compact" -> try { androidx.compose.ui.text.font.FontFamily(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL)) } catch (_: Throwable) { null }
    else -> null
}

/** Looks a string up in the chosen language's table (English is the key). Anything not translated stays English. */
@Composable
fun tr(s: String): String {
    val l = AppStore.state.prefs.lang
    if (l == "en") return s
    return langLookup(l, s.trim())?.let { s.replace(s.trim(), it) } ?: s
}
/** Kiswahili: the prototype's table first, then the shared clinical strings file, then translations.json. The other languages use translations.json. All of it is draft wording that needs native-speaker and clinician review. */
fun langLookup(lang: String, k: String): String? =
    if (lang == "sw") app.kipimo.core.Sw.map[k] ?: app.kipimo.data.Clinic.strings[k] ?: app.kipimo.core.Langs.extra("sw", k)
    else app.kipimo.core.Langs.extra(lang, k)
fun swLookup(k: String): String? = langLookup("sw", k)
fun trNow(s: String): String { val l = AppStore.state.prefs.lang; return if (l == "en") s else langLookup(l, s.trim()) ?: s }
