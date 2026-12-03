package app.kipimo.ui

import android.Manifest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.kipimo.core.PdCal
import app.kipimo.data.Actions
import app.kipimo.data.AppStore
import app.kipimo.sensors.CalCapture
import kotlinx.coroutines.delay
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Per-phone camera calibration. The person holds a bank-size card (85.6 mm wide) at four measured distances from the selfie lens; the app finds the
 * card and fits the focal length. Experimental: the maths is checked against the C++ engine, but the capture has not been tried on real phones.
 */
object CalFlow {
    fun open() { Ui.push { back -> CalPage(back) } }

    fun status(): String {
        val p = PdCal.decode(AppStore.state.prefs.pdCal) ?: return "Not calibrated"
        val age = (PdCal.today() - p.day).toInt()
        return if (p.lowAccuracy) "Last try was not accurate enough" else if (age > p.expiresDays) "Expired. Calibrate again" else "Calibrated " + (if (age <= 0) "today" else "$age days ago")
    }
}

private fun med(a: List<Double>): Double { val s = a.sorted(); val n = s.size; return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2 }

@Composable
private fun CalPage(back: () -> Unit) {
    var phase by remember { mutableStateOf("intro") }        // intro, run, done
    var cap by remember { mutableStateOf<CalCapture?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var starting by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf(0) }
    var hint by remember { mutableStateOf("Looking for the card") }
    var result by remember { mutableStateOf<PdCal.Profile?>(null) }
    val pts = remember { mutableStateListOf<Triple<Double, Double, Double>>() }
    var sig by remember { mutableStateOf("") }
    var lastCapW by remember { mutableStateOf(0.0) }

    DisposableEffect(Unit) { onDispose { cap?.stop() } }
    fun finish() {
        val c = cap; if (c != null) sig = c.modeSig
        c?.stop(); cap = null
        val p = PdCal.fit(android.os.Build.MODEL ?: "unknown", sig, pts.toList(), PdCal.today())
        result = p
        if (PdCal.usable(p, sig, PdCal.today())) Actions.prefs { it.copy(pdCal = PdCal.encode(p)) }
        phase = "done"
    }

    // Auto-capture: the card must be found, long side across, and stay still for about a second.
    LaunchedEffect(cap, step) {
        val c = cap ?: return@LaunchedEffect
        val w = ArrayList<Double>(); val r = ArrayList<Double>(); var t0 = 0.0; var lastT = -1.0
        while (true) {
            delay(40)
            val o = c.latest ?: continue
            if (o.t == lastT) continue; lastT = o.t
            if (o.widthPx <= 0 || o.conf < 0.5) { w.clear(); r.clear(); hint = "Looking for the card. Hold it flat, long side across"; continue }
            // After a capture the card must be moved to the next distance: it has to look clearly smaller before the next capture can start.
            if (lastCapW > 0 && kotlin.math.abs(o.widthPx - lastCapW) / lastCapW < 0.06) { w.clear(); r.clear(); hint = "Move the card to the new distance"; continue }
            if (w.isNotEmpty()) { val m = med(w); if (kotlin.math.abs(o.widthPx - m) / m > 0.015) { w.clear(); r.clear(); hint = "Hold still" } }
            if (w.isEmpty()) t0 = o.t
            w.add(o.widthPx); r.add(hypot(o.cx - o.w / 2.0, o.cy - o.h / 2.0))
            hint = "Hold still"
            if (w.size >= 20 && o.t - t0 >= 1200) {
                val m = med(w); val sd = sqrt(w.sumOf { (it - m) * (it - m) } / w.size)
                if (sd / m < 0.006) {
                    pts.add(Triple(PdCal.TARGETS_MM[step].toDouble(), m, med(r))); lastCapW = m
                    Voice.vibrate(25)
                    if (step + 1 >= PdCal.TARGETS_MM.size) finish() else { step += 1 }
                    return@LaunchedEffect
                }
                w.removeAt(0); r.removeAt(0)
            }
        }
    }

    when (phase) {
        "intro" -> Page("Calibrate camera", back) {
            Txt("This makes the PD measurement more exact on this phone. It takes about two minutes and is done once.", 16.sp, modifier = Modifier.padding(vertical = 8.dp))
            SectionTitle("You need")
            Group { Item("A bank card or ID card, 85.6 mm wide", plain = true); Item("A ruler or tape measure", plain = true) }
            SectionTitle("How to do it")
            Group {
                listOf("Hold the card upright in front of you with the long side across, facing the selfie camera.",
                    "Measure from the camera lens to the card. The app asks for 30, 35, 40 and 45 cm.",
                    "Keep the card flat and still. The app takes the picture by itself.").forEachIndexed { i, s -> Item("${i + 1}.  " + trNow(s), plain = true, raw = true) }
            }
            Foot("Nothing is saved or sent except one number for this phone. Pictures are not kept.")
            val e = err; if (e != null) Txt(e, 14.sp, color = T.warn, modifier = Modifier.padding(vertical = 8.dp))
            Spacer(Modifier.height(14.dp))
            Btn(if (starting) "Starting…" else "Start", {
                if (!starting) {
                    err = null; starting = true
                    val go = { CalCapture.open({ c -> cap = c; pts.clear(); step = 0; lastCapW = 0.0; phase = "run"; starting = false }, { m -> err = m; starting = false }) }
                    if (Platform.has(Manifest.permission.CAMERA)) go() else Platform.requestPerms(arrayOf(Manifest.permission.CAMERA)) { r -> if (r.values.all { it }) go() else { err = "Permission was refused. Allow it in Settings to use this test"; starting = false } }
                }
            })
        }
        "run" -> {
            val c = cap
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Txt("Calibrate camera", 17.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Txt((minOf(step, 3) + 1).toString() + " / " + PdCal.TARGETS_MM.size, 15.sp, color = T.fg2, raw = true)
                }
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(20.dp)).background(Color.Black)) { if (c != null) AndroidView(factory = { c.preview }, modifier = Modifier.fillMaxSize()) }
                Spacer(Modifier.height(10.dp))
                val cm = (PdCal.TARGETS_MM[minOf(step, 3)] / 10).toInt()
                Txt(tr("Hold the card") + " $cm cm " + tr("from the camera lens"), 20.sp, FontWeight.Bold, modifier = Modifier.fillMaxWidth(), raw = true)
                Txt(hint, 15.sp, color = T.fg2, modifier = Modifier.padding(vertical = 4.dp))
                Btn("Cancel", { cap?.stop(); cap = null; phase = "intro"; starting = false }, kind = "plain")
            }
        }
        else -> Page("Calibrate camera", back) {
            val p = result
            val good = p != null && PdCal.usable(p, sig, PdCal.today())
            if (good) {
                Txt("Done. This phone is calibrated.", 20.sp, FontWeight.Bold, T.ok, Modifier.padding(vertical = 10.dp))
                Foot("PD readings on this phone now use this calibration. It lasts about 3 months, or until the camera settings change. Calibrate again if the phone is updated or the result looks wrong.")
            } else {
                Txt("The result was not accurate enough, so it was not saved.", 18.sp, FontWeight.Bold, T.warn, Modifier.padding(vertical = 10.dp))
                Foot("Check that the card is flat and 85.6 mm wide, measure from the lens (not the screen edge), keep it facing the camera, and use good light. Then try again.")
            }
            Spacer(Modifier.height(14.dp))
            Btn(if (good) "Done" else "Try again", { if (good) back() else { phase = "intro"; starting = false; pts.clear(); step = 0; lastCapW = 0.0 } })
        }
    }
}
