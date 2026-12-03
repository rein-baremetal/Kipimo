package app.kipimo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kipimo.data.Actions
import app.kipimo.data.AppStore
import app.kipimo.sensors.CamSource
import app.kipimo.ui.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Platform.register(this)
        AppLock.init()
        CamSource.owner = this
        Ui.crashBanner = app.kipimo.data.AppStoreFlags.consumeCrash()
        setContent {
            val p = AppStore.state.prefs
            KipimoTheme(p.theme, p.hc, p.size == "l", p.accent, p.font) { Root() }
        }
    }

    override fun onStart() { super.onStart(); AppLock.onStart() }
    override fun onResume() { super.onResume(); AppStore.refreshDay() }

    /** Leaving the app locks the cycle data and clears its screens, so nothing shows in the app switcher. */
    override fun onStop() { super.onStop(); AppLock.onStop(); if (app.kipimo.data.CycleStore.unlocked || Ui.secure) CycleFlow.purge() }
}

private val TABS = listOf(Triple("Today", "today", 0), Triple("Measure", "measure", 1), Triple("History", "chart", 2), Triple("Reminders", "bell", 3), Triple("Settings", "sliders", 4))

@Composable
fun Root() {
    val p = AppStore.state.prefs
    Box(Modifier.fillMaxSize().background(T.bg)) {
        val secure = Ui.secure || p.discreet || p.lock || AppLock.locked
        LaunchedEffect(secure) { Platform.setSecure(secure) }
        if (AppLock.locked && p.lock) LockScreen() else {
            when (Ui.tab) { 0 -> TodayScreen(); 1 -> MeasureScreen(); 2 -> HistoryScreen(); 3 -> MedsScreen(); else -> SettingsScreen() }
            TabBar(Modifier.align(Alignment.BottomCenter), if (p.simple) listOf(0, 3, 4) else listOf(0, 1, 2, 3, 4))
            ScreenHost()
            SheetHost()
            CrashBanner()
            Toast()
            if (!p.seen) Onboarding()
        }
    }
}

@Composable
fun TabBar(modifier: Modifier, show: List<Int>) {
    val sep = T.sep
    Row(modifier.fillMaxWidth().background(T.bar).drawBehind { drawLine(sep, Offset(0f, 0f), Offset(size.width, 0f), 0.5.dp.toPx()) }.navigationBarsPadding().padding(top = 6.dp, bottom = 4.dp)) {
        TABS.filter { it.third in show }.forEach { (label, icon, idx) ->
            val on = Ui.tab == idx; val c = if (on) T.tint else T.fg2
            Column(Modifier.weight(1f).tap { Ui.tab = idx }.padding(vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Ico(icon, 25.dp, c, stroke = if (on) 2.1f else 1.8f)
                Txt(label, 10.sp, FontWeight.Medium, c, maxLines = 1)
            }
        }
    }
}

@Composable
fun Onboarding() {
    var step by remember { mutableStateOf(0) }
    val pages = listOf(
        Triple("Welcome to Kipimo", "Quick screening tests using only your phone’s camera, motion sensor and microphone. Built to work with no signal.", "pill"),
        Triple("Private by design", "Your readings stay on this phone, in an encrypted file. There are no ads and no trackers. Syncing and research upload are off until you choose them.", "lock"),
        Triple("A screening aid, not a diagnosis", "Kipimo shows a number only when the signal is good, and tells you when to see a health worker. In an emergency call 999 or 112.", "warn"),
    )
    val (title, body, icon) = pages[step]
    Column(Modifier.fillMaxSize().background(T.bg).tap { }.statusBarsPadding().navigationBarsPadding().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Tile(icon, T.tint, 72.dp)
        Txt(title, 30.sp, FontWeight.Bold, modifier = Modifier.padding(top = 24.dp), align = androidx.compose.ui.text.style.TextAlign.Center)
        Txt(body, 17.sp, color = T.fg2, modifier = Modifier.padding(top = 12.dp), align = androidx.compose.ui.text.style.TextAlign.Center, lineHeight = 24.sp)
        Spacer(Modifier.height(36.dp))
        Btn(if (step < pages.size - 1) "Continue" else "Get started", { if (step < pages.size - 1) step++ else Actions.prefs { it.copy(seen = true) } })
        if (step == pages.size - 1) Foot("You can run a phone check from Settings to see what this phone can measure.")
    }
}
