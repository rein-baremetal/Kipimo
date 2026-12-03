package app.kipimo.ui

import androidx.compose.ui.graphics.toArgb
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import app.kipimo.core.Person

val T: Tok @Composable get() = LocalTok.current

@Composable
fun Txt(s: String, size: TextUnit = 15.sp, weight: FontWeight = FontWeight.Normal, color: Color = T.fg, modifier: Modifier = Modifier, align: TextAlign? = null,
        maxLines: Int = Int.MAX_VALUE, spacing: TextUnit = TextUnit.Unspecified, raw: Boolean = false, lineHeight: TextUnit = TextUnit.Unspecified) {
    Text(if (raw) s else tr(s), modifier, color = color, fontSize = size, fontWeight = weight, textAlign = align, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        letterSpacing = spacing, lineHeight = lineHeight)
}

fun Modifier.tap(onClick: () -> Unit): Modifier = this.composed {
    clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
}

@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.surface)) { Column(Modifier.offset(y = (-1).dp)) { content() } }
}

@Composable
fun Tile(icon: String, bg: Color, size: Dp = 30.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(7.dp)).background(bg), contentAlignment = Alignment.Center) { Ico(icon, size * .6f, Color.White, stroke = 2f) }
}

/** One list item (named Item so it never clashes with the layout Row). The hairline is drawn at the top of every row; Group clips the first one away. */
@Composable
fun Item(title: String, sub: String? = null, tile: Pair<String, Color>? = null, onClick: (() -> Unit)? = null, plain: Boolean = false, chev: Boolean = false, titleColor: Color? = null,
        raw: Boolean = false, right: (@Composable () -> Unit)? = null) {
    val sep = T.sep
    val inset = if (plain || tile == null) 14.dp else 58.dp
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.tap(onClick) else Modifier).drawBehind { drawLine(sep, Offset(inset.toPx(), 0f), Offset(size.width, 0f), 0.5.dp.toPx()) }
        .padding(horizontal = 14.dp, vertical = 11.dp).defaultMinSize(minHeight = 30.dp), verticalAlignment = Alignment.CenterVertically) {
        if (tile != null) { Tile(tile.first, tile.second); Spacer(Modifier.width(14.dp)) }
        Column(Modifier.weight(1f)) {
            Txt(title, 17.sp, color = titleColor ?: T.fg, raw = raw)
            if (sub != null) Txt(sub, 13.sp, color = T.fg2, raw = raw, modifier = Modifier.padding(top = 1.dp))
        }
        if (right != null) { Spacer(Modifier.width(8.dp)); right() }
        if (chev) { Spacer(Modifier.width(6.dp)); Ico("chev", 14.dp, T.fg3, stroke = 2.4f) }
    }
}

@Composable fun Val(s: String) = Txt(s, 17.sp, color = T.fg2)

@Composable
fun SectionTitle(s: String, modifier: Modifier = Modifier) = Txt(s.uppercase(), 13.sp, color = T.fg2, spacing = 0.3.sp, modifier = modifier.padding(start = 16.dp, top = 22.dp, bottom = 7.dp))

@Composable
fun Foot(s: String) = Txt(s, 13.sp, color = T.fg2, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), lineHeight = 18.sp)

@Composable
fun Chip(lvl: String, text: String, modifier: Modifier = Modifier) {
    val c = T.lvl(lvl)
    Txt(text, 12.sp, FontWeight.SemiBold, c, modifier.clip(RoundedCornerShape(999.dp)).background(T.mix(c, .14f)).padding(horizontal = 9.dp, vertical = 3.dp))
}

@Composable
fun Btn(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: String = "fill", enabled: Boolean = true, color: Color? = null) {
    val bg = when (kind) { "fill" -> color ?: T.tint; "soft" -> T.mix(color ?: T.tint, .12f, T.bg); else -> Color.Transparent }
    val fg = when (kind) { "fill" -> if (app.kipimo.core.Accent.lum(bg.toArgb() and 0xFFFFFF) > 0.4) Color.Black else Color.White; else -> color ?: T.tint }
    Box(modifier.fillMaxWidth().alpha(if (enabled) 1f else .4f).clip(RoundedCornerShape(14.dp)).background(bg).then(if (enabled) Modifier.tap(onClick) else Modifier).padding(vertical = 15.dp), contentAlignment = Alignment.Center) {
        Txt(text, 17.sp, FontWeight.SemiBold, fg)
    }
}

@Composable
fun Seg(opts: List<String>, sel: Int, onSel: (Int) -> Unit, modifier: Modifier = Modifier, raw: Boolean = false) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(T.surface2).padding(2.dp)) {
        opts.forEachIndexed { i, o ->
            Box(Modifier.weight(1f).clip(RoundedCornerShape(7.dp)).then(if (i == sel) Modifier.background(T.segOn) else Modifier).tap { onSel(i) }.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                Txt(o, 13.sp, if (i == sel) FontWeight.SemiBold else FontWeight.Medium, T.fg, raw = raw, align = TextAlign.Center, maxLines = 1)
            }
        }
    }
}

@Composable
fun Sw(on: Boolean, onChange: (Boolean) -> Unit) {
    val x by animateFloatAsState(if (on) 1f else 0f, tween(180), label = "sw")
    Box(Modifier.size(51.dp, 31.dp).clip(CircleShape).background(if (on) T.ok else T.surface2).tap { onChange(!on) }.padding(2.dp)) {
        Box(Modifier.offset(x = (20 * x).dp).size(27.dp).shadow(2.dp, CircleShape).background(Color.White, CircleShape))
    }
}

@Composable
fun Avatar(p: Person, size: Dp = 36.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(AVC[p.c % AVC.size]), contentAlignment = Alignment.Center) {
        Txt(p.name.trim().take(1).uppercase().ifEmpty { "?" }, (size.value * .42f).sp, FontWeight.SemiBold, Color.White, raw = true)
    }
}

@Composable
fun Fld(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, keyboard: KeyboardType = KeyboardType.Text, password: Boolean = false, max: Int = 200, mono: Boolean = false) {
    Box(modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
        if (value.isEmpty()) Txt(placeholder, 17.sp, color = T.fg3)
        BasicTextField(value, { onChange(it.take(max)) }, textStyle = TextStyle(color = T.fg, fontSize = 17.sp, fontFamily = fontFamilyOf(app.kipimo.data.AppStore.state.prefs.font)), cursorBrush = SolidColor(T.tint), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = if (password && keyboard == KeyboardType.Text) KeyboardType.Password else keyboard), visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, placeholder: String = "", keyboard: KeyboardType = KeyboardType.Text, password: Boolean = false, max: Int = 200) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(label, 17.sp, modifier = Modifier.width(110.dp))
        Box(Modifier.weight(1f)) { Fld(value, onChange, placeholder, keyboard = keyboard, password = password, max = max) }
    }
}

@Composable
fun Toggle(title: String, sub: String? = null, on: Boolean, onChange: (Boolean) -> Unit) = Item(title, sub, plain = true, right = { Sw(on, onChange) })

@Composable
fun Meter(pct: Float, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(T.surface2)) { Box(Modifier.fillMaxWidth(pct.coerceIn(0f, 1f)).fillMaxHeight().background(color)) }
}

// ---------------- sheets, screens, toast ----------------
class SheetEntry(val id: Int, val content: @Composable (close: () -> Unit) -> Unit) { var shown by mutableStateOf(false) }

object Ui {
    var tab by mutableStateOf(0)
    val sheets = mutableStateListOf<SheetEntry>()
    val screens = mutableStateListOf<ScreenEntry>()
    var toast by mutableStateOf<String?>(null)
    var crashBanner by mutableStateOf(false)
    var secure by mutableStateOf(false)
    private var nid = 1
    private val h = android.os.Handler(android.os.Looper.getMainLooper())

    fun sheet(content: @Composable (close: () -> Unit) -> Unit) { val e = SheetEntry(nid++, content); sheets.add(e); h.post { e.shown = true } }
    fun closeSheet(e: SheetEntry) { e.shown = false; h.postDelayed({ sheets.remove(e) }, 320) }
    fun closeTop() { sheets.lastOrNull { it.shown }?.let { closeSheet(it) } }
    fun push(content: @Composable (back: () -> Unit) -> Unit): ScreenEntry { val e = ScreenEntry(nid++, content); screens.add(e); h.post { e.shown = true }; return e }
    fun pop(e: ScreenEntry) { e.shown = false; h.postDelayed({ screens.remove(e) }, 320) }
    fun say(s: String) { toast = s; h.postDelayed({ if (toast == s) toast = null }, 2300) }
}

class ScreenEntry(val id: Int, val content: @Composable (back: () -> Unit) -> Unit) { var shown by mutableStateOf(false); var onBack: (() -> Boolean)? = null }

@Composable
fun SheetHost() {
    for (e in Ui.sheets) key(e.id) {
        val p by animateFloatAsState(if (e.shown) 1f else 0f, tween(300), label = "sheet")
        BackHandler(enabled = e.shown && e === Ui.sheets.lastOrNull { it.shown }) { Ui.closeSheet(e) }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .4f * p)).tap { Ui.closeSheet(e) })
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            val h = maxHeight
            Column(Modifier.fillMaxWidth().heightIn(max = h * .94f).graphicsLayer { translationY = (1f - p) * size.height }.clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)).background(T.bg)
                .tap { }.navigationBarsPadding()) {
                Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(36.dp, 5.dp).clip(CircleShape).background(T.fg3)) }
                e.content { Ui.closeSheet(e) }
            }
        }
    }
}

@Composable
fun ScreenHost() {
    for (e in Ui.screens) key(e.id) {
        val p by animateFloatAsState(if (e.shown) 1f else 0f, tween(300), label = "screen")
        BackHandler(enabled = e.shown && Ui.sheets.none { it.shown } && e === Ui.screens.lastOrNull { it.shown }) { if (e.onBack?.invoke() != true) Ui.pop(e) }
        Box(Modifier.fillMaxSize().graphicsLayer { translationX = (1f - p) * size.width }.background(T.bg).tap { }) { e.content { Ui.pop(e) } }
    }
}

@Composable
fun Toast() {
    val s = Ui.toast
    Box(Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = 100.dp), contentAlignment = Alignment.BottomCenter) {
        if (s != null) Txt(s, 15.sp, FontWeight.Medium, T.surface, Modifier.clip(RoundedCornerShape(999.dp)).background(T.fg.copy(alpha = .9f)).padding(horizontal = 16.dp, vertical = 10.dp), raw = false)
    }
}

/** Standard sheet frame: title, optional right action, scrolling body. */
@Composable
fun SheetBody(title: String, close: () -> Unit, action: String? = null, onAction: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(if (action != null) "Cancel" else "Close", 17.sp, color = T.tint, modifier = Modifier.tap(close).padding(vertical = 6.dp))
        Txt(title, 17.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f), align = TextAlign.Center, maxLines = 1)
        if (action != null) Txt(action, 17.sp, FontWeight.SemiBold, T.tint, Modifier.tap { onAction?.invoke() }.padding(vertical = 6.dp)) else Spacer(Modifier.width(44.dp))
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) { content() }
}

/** Full screen frame with large title and back button. */
@Composable
fun Page(title: String, back: () -> Unit, right: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.tap(back).padding(8.dp), verticalAlignment = Alignment.CenterVertically) { Ico("chev", 18.dp, T.tint, Modifier.graphicsLayer { rotationZ = 180f }, 2.6f); Txt("Back", 17.sp, color = T.tint) }
            Spacer(Modifier.weight(1f)); right?.invoke()
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 24.dp)) {
            Txt(title, 30.sp, FontWeight.Bold, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)); content()
        }
    }
}

fun border(c: Color) = BorderStroke(1.dp, c)
@Suppress("unused") private fun unusedBorder(m: Modifier, c: Color) = m.border(1.dp, c)
