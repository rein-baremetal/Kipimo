package app.kipimo.ui

import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kipimo.core.Accent
import app.kipimo.core.LockPolicy
import app.kipimo.data.Actions
import app.kipimo.data.AppStore
import app.kipimo.data.CycleStore
import app.kipimo.data.Crypt
import kotlinx.coroutines.delay
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * App lock. The app opens to a lock screen when it starts and after it has been away longer than the chosen time. Fingerprint or face (where the phone
 * has it) only opens the screen; the PIN stays the fallback and is what protects cycle data. A recovery word can reset a forgotten PIN.
 * Wrong PINs and wrong recovery words share one escalating delay. While the lock is on, the app switcher preview is blank.
 */
object AppLock {
    var locked by mutableStateOf(false)
    private var leftAt = 0L
    private val sp get() = Platform.act.getSharedPreferences("kipimo_lock", 0)

    private var inited = false
    fun init() { if (!inited) { inited = true; locked = AppStore.state.prefs.lock } }
    fun onStop() { leftAt = SystemClock.elapsedRealtime() }
    fun onStart() {
        val p = AppStore.state.prefs
        val away = if (leftAt == 0L) Long.MAX_VALUE else SystemClock.elapsedRealtime() - leftAt
        if (!locked && LockPolicy.mustLock(p.lock, away, p.lockAfter)) { CycleFlow.purge(); locked = true }
    }
    fun lockNow() { if (AppStore.state.prefs.lock) { CycleFlow.purge(); locked = true } }

    // ---- attempts ----
    fun waitMs(): Long = maxOf(0L, sp.getLong("until", 0L) - System.currentTimeMillis())
    private fun fail() { val n = sp.getInt("fails", 0) + 1; sp.edit().putInt("fails", n).putLong("until", System.currentTimeMillis() + LockPolicy.delayFor(n)).apply() }
    private fun clear() { sp.edit().clear().apply() }
    /** null when the check passed, otherwise a message. */
    fun checkPin(pin: String): String? {
        val w = waitMs(); if (w > 0) return waitText(w)
        val st = AppStore.state.prefs.pin ?: return null
        if (Crypt.checkPin(pin, st)) { clear(); return null }
        fail(); val w2 = waitMs(); return if (w2 > 0) waitText(w2) else "Wrong PIN"
    }
    fun waitText(ms: Long): String { val s = (ms + 999) / 1000; return trNow("Too many tries. Wait") + " " + (if (s >= 60) "${(s + 59) / 60} min" else "$s s") }
    fun unlock() { clear(); locked = false }

    /** Resets the PIN with the recovery word. Cycle data cannot survive: it is encrypted under the old PIN. */
    fun recover(word: String, newPin: String): String? {
        val w = waitMs(); if (w > 0) return waitText(w)
        val st = AppStore.state.prefs.recov ?: return "No recovery word is set"
        if (!Crypt.checkWord(word, st)) { fail(); val w2 = waitMs(); return if (w2 > 0) waitText(w2) else "That is not the recovery word" }
        if (CycleStore.exists()) { CycleStore.deleteAll(); app.kipimo.notify.CycleReminders.cancelAll(Platform.act) }
        Actions.prefs { it.copy(pin = Crypt.hashPin(newPin)) }; unlock(); return null
    }

    // ---- fingerprint or face, from the phone itself. No library, no key; it only opens the lock screen. ----
    fun bioAvailable(): Boolean = try {
        if (Build.VERSION.SDK_INT < 29) false else {
            val m = Platform.act.getSystemService(BiometricManager::class.java)
            (if (Build.VERSION.SDK_INT >= 30) m.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) else m.canAuthenticate()) == BiometricManager.BIOMETRIC_SUCCESS
        }
    } catch (_: Throwable) { false }

    fun prompt(onOk: () -> Unit) {
        try {
            val act = Platform.act; val ex = act.mainExecutor
            val b = BiometricPrompt.Builder(act).setTitle(trNow("Unlock Kipimo")).setNegativeButton(trNow("Use PIN"), ex) { _, _ -> }
            if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            b.build().authenticate(CancellationSignal(), ex, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) { onOk() }
            })
        } catch (_: Throwable) {}
    }
}

@Composable
fun LockScreen() {
    val p = AppStore.state.prefs
    var mode by remember { mutableStateOf("pin") }       // pin, recover
    var pin by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var wait by remember { mutableStateOf(AppLock.waitMs()) }
    LaunchedEffect(wait > 0) { while (AppLock.waitMs() > 0) { wait = AppLock.waitMs(); delay(500) }; wait = 0; msg = "" }
    LaunchedEffect(mode) { if (mode == "pin" && p.bio && AppLock.bioAvailable()) AppLock.prompt { AppLock.unlock() } }
    BackHandler(mode == "recover") { mode = "pin"; msg = "" }
    fun submit() { val r = AppLock.checkPin(pin); if (r == null) AppLock.unlock() else { msg = r; pin = ""; wait = AppLock.waitMs() } }

    Column(Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(48.dp))
        Box(Modifier.size(64.dp).clip(CircleShape).background(T.mix(T.tint, .14f, T.bg)), contentAlignment = Alignment.Center) { Ico("lock", 30.dp, T.tint, stroke = 2f) }
        Txt("Kipimo", 26.sp, FontWeight.Bold, modifier = Modifier.padding(top = 14.dp))
        if (mode == "pin") {
            Txt("Enter your PIN", 16.sp, color = T.fg2, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { for (i in 0 until 6) Box(Modifier.size(13.dp).clip(CircleShape).background(if (i < pin.length) T.tint else T.sep)) }
            Box(Modifier.height(44.dp).padding(top = 12.dp), contentAlignment = Alignment.Center) { if (msg.isNotEmpty()) Txt(if (wait > 0) AppLock.waitText(wait) else msg, 14.sp, color = T.warn, align = TextAlign.Center) }
            Spacer(Modifier.height(8.dp))
            val can = wait == 0L
            val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "bio", "0", "del")
            for (row in keys.chunked(3)) {
                Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    for (k in row) {
                        val show = when (k) { "bio" -> p.bio && AppLock.bioAvailable(); else -> true }
                        Box(Modifier.size(72.dp).clip(CircleShape).background(if (show && k != "del" && k != "bio") T.surface else Color.Transparent)
                            .then(if (show && can) Modifier.tap { when (k) { "bio" -> AppLock.prompt { AppLock.unlock() }; "del" -> { if (pin.isNotEmpty()) pin = pin.dropLast(1) }; else -> if (pin.length < 6) { pin += k; msg = ""; if (pin.length == 6) submit() } } } else Modifier),
                            contentAlignment = Alignment.Center) {
                            if (show) when (k) { "bio" -> Ico("eye", 28.dp, T.tint, stroke = 1.8f); "del" -> Txt("⌫", 24.sp, color = T.fg2, raw = true); else -> Txt(k, 28.sp, FontWeight.Medium, raw = true) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Btn("Unlock", { submit() }, enabled = pin.length >= 4 && wait == 0L)
            Spacer(Modifier.height(6.dp))
            Btn("Forgot PIN?", { mode = "recover"; msg = ""; pin = "" }, kind = "plain")
        } else RecoverPanel(wait, { mode = "pin"; msg = "" })
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun ColumnScope.RecoverPanel(wait: Long, back: () -> Unit) {
    var word by remember { mutableStateOf("") }; var a by remember { mutableStateOf("") }; var b by remember { mutableStateOf("") }; var err by remember { mutableStateOf("") }
    Txt("Reset your PIN", 16.sp, color = T.fg2, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp))
    Group { Field("Recovery word", word, { word = it.take(64) }, "The word you chose when you turned on App lock", KeyboardType.Text, true, 64) }
    Spacer(Modifier.height(8.dp))
    Group { Field("New PIN", a, { a = it.filter(Char::isDigit) }, "4 to 6 digits", KeyboardType.NumberPassword, true, 6); Field("Repeat", b, { b = it.filter(Char::isDigit) }, "", KeyboardType.NumberPassword, true, 6) }
    if (CycleStore.exists()) Txt("Your cycle and pregnancy data is locked with the old PIN and cannot be opened without it. Resetting will delete it from this phone. You can bring it back from an encrypted backup that included it.", 13.sp, color = T.warn, modifier = Modifier.padding(vertical = 10.dp), lineHeight = 18.sp)
    if (err.isNotEmpty()) Txt(err, 14.sp, color = T.warn, modifier = Modifier.padding(vertical = 6.dp))
    if (wait > 0) Txt(AppLock.waitText(wait), 14.sp, color = T.warn, modifier = Modifier.padding(vertical = 6.dp))
    Spacer(Modifier.height(8.dp))
    Btn("Reset PIN and open", {
        val pp = LockPolicy.pinProblem(a)
        err = if (pp != null) pp else if (a != b) "PINs do not match" else AppLock.recover(word, a) ?: ""
    }, enabled = word.isNotBlank() && wait == 0L)
    Spacer(Modifier.height(6.dp)); Btn("Back", back, kind = "plain")
}

object LockSheets {
    private fun after(s: Int) = when (s) { 0 -> "Right away"; 30 -> "30 s"; 60 -> "1 min"; else -> "5 min" }

    fun open() { if (AppStore.state.prefs.lock) manage() else enable() }

    /** Turn the lock on: a PIN (the existing one if there is one), a recovery word, and fingerprint or face if the phone has it. */
    fun enable() = Ui.sheet { close ->
        val st = AppStore.state.prefs.pin
        var cur by remember { mutableStateOf("") }; var a by remember { mutableStateOf("") }; var b by remember { mutableStateOf("") }
        var w1 by remember { mutableStateOf("") }; var w2 by remember { mutableStateOf("") }
        val bioOk = remember { AppLock.bioAvailable() }; var bio by remember { mutableStateOf(bioOk) }
        SheetBody("App lock", close) {
            Foot(if (bioOk) "Open Kipimo with your fingerprint or face. A PIN is the backup, and a recovery word lets you reset the PIN if you forget it." else "This phone has no fingerprint or face unlock set up for apps, so Kipimo will use a PIN. A recovery word lets you reset the PIN if you forget it.")
            if (st != null) Group { Field("Current PIN", cur, { cur = it.filter(Char::isDigit) }, "••••", KeyboardType.NumberPassword, true, 6) }
            else Group { Field("New PIN", a, { a = it.filter(Char::isDigit) }, "4 to 6 digits", KeyboardType.NumberPassword, true, 6); Field("Repeat PIN", b, { b = it.filter(Char::isDigit) }, "", KeyboardType.NumberPassword, true, 6) }
            Spacer(Modifier.height(8.dp))
            Group { Field("Recovery word or phrase", w1, { w1 = it.take(64) }, "At least 6 characters", KeyboardType.Text, true, 64); Field("Repeat", w2, { w2 = it.take(64) }, "", KeyboardType.Text, true, 64) }
            Foot("Write the recovery word down and keep it somewhere safe. If you forget both the PIN and the word, the only way back in is to reinstall the app, which erases the data on this phone. Cycle and pregnancy data cannot be recovered with the word: it is protected by the PIN alone.")
            if (bioOk) Group { Toggle("Use fingerprint or face", null, bio) { bio = it } }
            Foot("While App lock is on, screenshots and the app-switcher preview are blocked.")
            Spacer(Modifier.height(10.dp))
            Btn("Turn on App lock", {
                val pin = if (st != null) cur else a
                val problem = when {
                    st != null && !Crypt.checkPin(cur, st) -> "Current PIN is wrong"
                    st == null && LockPolicy.pinProblem(a) != null -> LockPolicy.pinProblem(a)
                    st == null && a != b -> "PINs do not match"
                    LockPolicy.wordProblem(w1, pin) != null -> LockPolicy.wordProblem(w1, pin)
                    LockPolicy.normWord(w1) != LockPolicy.normWord(w2) -> "The recovery words do not match"
                    else -> null
                }
                if (problem != null) Ui.say(problem)
                else { val h = Crypt.hashWord(w1); val ph = if (st == null) Crypt.hashPin(a) else st; Actions.prefs { it.copy(pin = ph, recov = h, lock = true, bio = bio && bioOk) }; Ui.say("App lock is on"); close() }
            })
        }
    }

    fun manage() = Ui.sheet { close ->
        val p = AppStore.state.prefs
        var pinv by remember { mutableStateOf("") }; var w1 by remember { mutableStateOf("") }; var w2 by remember { mutableStateOf("") }; var open by remember { mutableStateOf(false) }
        val bioOk = remember { AppLock.bioAvailable() }
        SheetBody("App lock", close) {
            Group {
                if (bioOk) Toggle("Use fingerprint or face", "The PIN still works as a backup", p.bio) { v -> if (v) AppLock.prompt { Actions.prefs { it.copy(bio = true) } } else Actions.prefs { it.copy(bio = false) } }
                Item("Lock after leaving the app", plain = true)
                Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) { Seg(LockPolicy.AFTER.map { after(it) }, LockPolicy.AFTER.indexOf(p.lockAfter).coerceAtLeast(0), { i -> Actions.prefs { it.copy(lockAfter = LockPolicy.AFTER[i]) } }) }
            }
            Foot("Picking a file, a photo permission or a backup can count as leaving the app. If Right away is chosen you may need to unlock again afterwards.")
            Spacer(Modifier.height(8.dp))
            Btn("Lock now", { close(); AppLock.lockNow() }, kind = "soft")
            SectionTitle("Change the recovery word or turn off")
            Group { Field("Your PIN", pinv, { pinv = it.filter(Char::isDigit) }, "••••", KeyboardType.NumberPassword, true, 6) }
            if (open) Group { Field("New recovery word", w1, { w1 = it.take(64) }, "At least 6 characters", KeyboardType.Text, true, 64); Field("Repeat", w2, { w2 = it.take(64) }, "", KeyboardType.Text, true, 64) }
            Spacer(Modifier.height(8.dp))
            Btn(if (open) "Save recovery word" else "Change recovery word", {
                val r = AppLock.checkPin(pinv)
                if (r != null) { Ui.say(r); pinv = "" }
                else if (!open) open = true
                else { val pr = LockPolicy.wordProblem(w1, pinv) ?: if (LockPolicy.normWord(w1) != LockPolicy.normWord(w2)) "The recovery words do not match" else null
                    if (pr != null) Ui.say(pr) else { val h = Crypt.hashWord(w1); Actions.prefs { it.copy(recov = h) }; Ui.say("Recovery word changed"); open = false; w1 = ""; w2 = "" } }
            }, kind = "soft")
            Spacer(Modifier.height(8.dp))
            Btn("Turn off App lock", { val r = AppLock.checkPin(pinv); if (r != null) { Ui.say(r); pinv = "" } else { Actions.prefs { it.copy(lock = false, bio = false, recov = null) }; AppLock.locked = false; Ui.say("App lock is off"); close() } }, kind = "soft", color = T.bad)
        }
    }

    // ------------------------------------------------------------ colour and font
    fun appearance() = Ui.sheet { close ->
        val p = AppStore.state.prefs
        var hue by remember { mutableStateOf(p.accent) }
        val dark = T.dark
        val fonts = listOf("system" to "Standard", "serif" to "Serif", "compact" to "Compact")
        SheetBody("Colour and font", close) {
            SectionTitle("Accent colour")
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Wheel(hue, { h -> hue = h }) { h -> Actions.prefs { it.copy(accent = h) } } }
            Foot("Touch or drag around the ring. The colour is adjusted slightly so text and buttons stay easy to read in light and dark mode. Warning and danger colours never change.")
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (h in listOf(215, 150, 270, 25, 335, 185)) { val c = Color(0xFF000000 or Accent.rgb(h, dark).toLong()); Box(Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(10.dp)).background(c).tap { hue = h; Actions.prefs { it.copy(accent = h) } }) }
            }
            Btn("Use the default colour", { hue = -1; Actions.prefs { it.copy(accent = -1) } }, kind = "soft")
            SectionTitle("Font")
            Seg(fonts.map { it.second }, fonts.indexOfFirst { it.first == p.font }.coerceAtLeast(0), { i -> Actions.prefs { it.copy(font = fonts[i].first) } })
            val fam = fontFamilyOf(p.font)
            Column(Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(14.dp)).background(T.surface).padding(14.dp)) {
                androidx.compose.material3.Text("Kipimo 0123456789", color = T.fg, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = fam)
                androidx.compose.material3.Text("Breathing rate 32 per minute. Retake in a quiet room.", color = T.fg2, fontSize = 15.sp, fontFamily = fam, modifier = Modifier.padding(top = 4.dp))
            }
            Foot("Fonts come from the phone, so nothing is downloaded. Hindi and other scripts always use the phone's own font.")
        }
    }
}

@Composable
private fun Wheel(hue: Int, onPick: (Int) -> Unit, onCommit: (Int) -> Unit) {
    val dark = T.dark; val bg = T.surface
    val sweep = remember { (0..12).map { Color(0xFF000000 or Accent.hsv(it * 30.0, .85, 1.0).toLong()) } }
    Canvas(Modifier.size(230.dp).pointerInput(Unit) {
        fun pick(o: Offset) { val c = Offset(size.width / 2f, size.height / 2f); val d = hypot(o.x - c.x, o.y - c.y); if (d < size.width * 0.22f) return
            onPick(((Math.toDegrees(atan2((o.y - c.y).toDouble(), (o.x - c.x).toDouble())) + 360) % 360).toInt().coerceIn(0, 359)) }
        detectTapGestures { pick(it); onCommit(((Math.toDegrees(atan2((it.y - size.height / 2f).toDouble(), (it.x - size.width / 2f).toDouble())) + 360) % 360).toInt().coerceIn(0, 359)) }
    }.pointerInput(Unit) {
        fun pick(o: Offset) { val c = Offset(size.width / 2f, size.height / 2f); onPick(((Math.toDegrees(atan2((o.y - c.y).toDouble(), (o.x - c.x).toDouble())) + 360) % 360).toInt().coerceIn(0, 359)) }
        var last = Offset.Zero
        detectDragGestures(onDragStart = { last = it; pick(it) }, onDragEnd = { val c = Offset(size.width / 2f, size.height / 2f); onCommit(((Math.toDegrees(atan2((last.y - c.y).toDouble(), (last.x - c.x).toDouble())) + 360) % 360).toInt().coerceIn(0, 359)) }) { ch, _ -> last = ch.position; pick(ch.position) }
    }) {
        val w = size.width; val ring = w * 0.17f; val r = (w - ring) / 2f; val c = Offset(w / 2f, w / 2f)
        drawCircle(Brush.sweepGradient(sweep, c), r, c, style = Stroke(ring))
        if (hue in 0..359) {
            val a = Math.toRadians(hue.toDouble()); val m = Offset(c.x + (r * Math.cos(a)).toFloat(), c.y + (r * Math.sin(a)).toFloat())
            drawCircle(Color.White, ring * 0.62f, m); drawCircle(Color(0xFF000000 or Accent.rgb(hue, dark).toLong()), ring * 0.5f, m)
        }
        drawCircle(bg, r - ring * 0.7f, c)
        if (hue in 0..359) drawCircle(Color(0xFF000000 or Accent.rgb(hue, dark).toLong()), r - ring * 0.95f, c)
    }
}
