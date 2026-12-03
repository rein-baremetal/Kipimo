package app.kipimo.ui

import android.Manifest
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kipimo.core.*
import app.kipimo.data.Actions
import app.kipimo.data.AppStore
import app.kipimo.measure.Result
import app.kipimo.measure.Run
import app.kipimo.measure.RunOpts
import app.kipimo.measure.Runs
import app.kipimo.sensors.CamSource
import app.kipimo.sensors.PdCapture
import app.kipimo.measure.PdRun
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import app.kipimo.sensors.ImuSource
import app.kipimo.sensors.MozzieEngine
import app.kipimo.sensors.MicSource
import app.kipimo.sensors.nowMs
import kotlinx.coroutines.delay

object MeasureFlow {
    /** Every tool entry goes through here: the kill switch is honoured, protected features are never affected. */
    fun route(id: String) {
        val key = when (id) { "pd" -> "pd"; "cycle" -> "cycle"; "preg" -> "preg"; else -> "" }
        if (key.isNotEmpty() && !app.kipimo.data.Clinic.toolEnabled(key)) { Ui.say(app.kipimo.data.Clinic.toolMessage(key, AppStore.state.prefs.lang)); return }
        when (id) { "mozzie" -> mozzie(); "cycle" -> CycleFlow.open(false); "preg" -> CycleFlow.open(true); else -> open(id) }
    }
    fun open(id: String) {
        val tool = Tools.get(id) ?: return
        if (!tool.live) { Ui.say("This test is not available on this phone yet"); return }
        Ui.push { back -> MeasurePage(tool, back) }
    }
    fun mozzie() { Ui.push { back -> MozziePage(back) } }
    /** Opens PD for the same person, inheriting practice mode. The pupil result stays underneath so the person can return to it. */
    fun openPd(pid: Int, fromPupil: Boolean) { val t = Tools.get("pd") ?: return; if (!app.kipimo.data.Clinic.toolEnabled("pd")) { Ui.say(app.kipimo.data.Clinic.toolMessage("pd", AppStore.state.prefs.lang)); return }; Ui.push { back -> MeasurePage(t, back, pid, fromPupil) } }

    /** Builds the sensor source and run for a tool. Calls back on the main thread. */
    fun begin(tool: Tool, pid: Int, ageCut: Int, onRun: (Run) -> Unit, onErr: (String) -> Unit) {
        val d = AppStore.state; val tier = Tools.tier(d.prefs.tier); val p = d.person(pid)
        val o = RunOpts(p.g <= 2, ageCut, d.prefs.fast, d.prefs.best["b$pid"], d.prefs.low)
        val need = when (tool.kind) { "cam" -> arrayOf(Manifest.permission.CAMERA); "mic" -> arrayOf(Manifest.permission.RECORD_AUDIO); else -> emptyArray() }
        val go = {
            try {
                when (tool.id) {
                    "rr" -> onRun(Runs.rr(ImuSource.open(Platform.act), tool, tier, o))
                    "tremor" -> onRun(Runs.tremor(ImuSource.open(Platform.act), tool, tier, o))
                    "gait" -> onRun(Runs.gait(ImuSource.open(Platform.act), tool, tier, o))
                    "cough" -> onRun(Runs.cough(MicSource(16000).start()))
                    "spiro" -> onRun(Runs.blow(MicSource(16000).start(), o.best) { Actions.setBest(pid, it) })
                    "pupil" -> { val fps = 30; CamSource.open(fps, true, { c -> onRun(Runs.pupil(c, fps)) }, { e -> onErr(e) }, torch = false, pupil = true) }
                    "pd" -> PdCapture.open({ cap -> onRun(PdRun(cap, d.prefs.pdCard, d.prefs.practice, listOf(0.5, 3.0, 12.0, 30.0)[p.g], tier.key, android.os.Build.MODEL ?: "unknown")) }, { e -> onErr(e) })
                    "crt" -> { val fps = Tools.fps(tier, d.prefs.low); CamSource.open(fps, tier.res == "640×480", { c -> onRun(Runs.crt(c, tool, tier, fps)) }, { e -> onErr(e) }) }
                    else -> onErr("Not available")
                }
            } catch (e: Exception) { onErr(e.message ?: "Could not start the sensor") }
        }
        if (need.isEmpty() || need.all { Platform.has(it) }) go() else Platform.requestPerms(need) { r -> if (r.values.all { it }) go() else onErr("Permission was refused. Allow it in Settings to use this test") }
    }
}

@Composable
fun MeasurePage(tool: Tool, back: () -> Unit, startPid: Int? = null, fromPupil: Boolean = false) {
    val d0 = AppStore.state
    var pid by remember { mutableStateOf(startPid ?: d0.cur) }
    val person = AppStore.state.person(pid)
    var ageIdx by remember { mutableStateOf(if (person.g == 0) 1 else 2) }
    var phase by remember { mutableStateOf("intro") }
    var run by remember { mutableStateOf<Run?>(null) }
    var result by remember { mutableStateOf<Result?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var failWhy by remember { mutableStateOf("") }
    var starting by remember { mutableStateOf(false) }
    val color = Color(tool.color)
    val prefs = AppStore.state.prefs

    DisposableEffect(Unit) { onDispose { run?.close(); Voice.stop() } }
    fun cancel() { run?.close(); run = null; phase = "intro"; starting = false }

    when (phase) {
        "intro" -> Page(tool.name, back) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(color).padding(18.dp)) {
                Tile(tool.icon, Color.White.copy(alpha = .22f), 38.dp)
                Txt(tool.name, 22.sp, FontWeight.Bold, Color.White, Modifier.padding(top = 10.dp))
                Txt(tool.sub, 15.sp, color = Color.White.copy(alpha = .9f), modifier = Modifier.padding(top = 2.dp))
                Txt(tr("Uses") + ": " + tr(tool.sensor), 13.sp, color = Color.White.copy(alpha = .75f), modifier = Modifier.padding(top = 8.dp), raw = true)
            }
            if (AppStore.state.multi) { SectionTitle("Who is this for?"); PeoplePicker(pid) { pid = it; ageIdx = if (AppStore.state.person(it).g == 0) 1 else 2 } }
            if (tool.opts.isNotEmpty()) {
                SectionTitle(tool.optLabel ?: ""); Seg(tool.opts.map { it.first }, ageIdx, { ageIdx = it })
                if (person.g > 2) Foot("These cut-offs are for children under 5. For ${person.name} the result is recorded without a verdict.")
            }
            SectionTitle("How to do it")
            Group { tool.steps.forEachIndexed { i, s -> Item("${i + 1}.  " + trNow(s), plain = true, raw = true) } }
            if (tool.id == "pd") {
                SectionTitle("Scale"); Seg(listOf("Use a card", "I don’t have a card"), if (prefs.pdCard) 0 else 1, { Actions.prefs { x -> x.copy(pdCard = it == 0) } })
                if (prefs.pdCard) Group { Item("Calibrate this phone's camera", CalFlow.status(), onClick = { CalFlow.open() }, chev = true) }
                if (!prefs.pdCard) Foot("Without a card the scale comes from the typical size of an iris, so the result is labelled Estimate and the uncertainty is much wider.")
                if (person.g <= 1) Txt("PD changes as children grow. Ask an optician.", 15.sp, FontWeight.Medium, T.warn, Modifier.padding(vertical = 8.dp))
                if (prefs.practice) Foot("Practice mode is on. Nothing from this run is saved.")
            }
            if (prefs.fast) Foot("Quick test is on, so this run is a short rehearsal with no verdict.")
            Foot("Cut-off: " + tool.ref)
            val e = err
            if (e != null) Txt(e, 14.sp, color = T.warn, modifier = Modifier.padding(vertical = 8.dp))
            Spacer(Modifier.height(14.dp))
            Btn(if (starting) "Starting…" else "Start", {
                if (!starting) {
                    err = null; starting = true
                    if (prefs.voice) Voice.speak(tool.steps.joinToString(". "), prefs.lang)
                    MeasureFlow.begin(tool, pid, tool.opts.getOrNull(ageIdx)?.second ?: 0, { r -> run = r; phase = "run"; starting = false; Voice.vibrate(15) }, { m -> err = m; starting = false })
                }
            }, color = color, enabled = !starting && !(tool.id == "pd" && person.g <= 1))
        }
        "run" -> {
            val r = run
            if (r != null) {
                val done: () -> Unit = {
                    val res = r.finalize(); res.q = (r.finalSqi * 100).toInt(); result = res; r.close(); phase = "result"
                    if (prefs.voice) Voice.speak(res.big + " " + res.unit + ". " + res.lab + ". " + (if (tool.id == "pd") Disc.line("pd", prefs.lang) else ""), prefs.lang)
                    if (prefs.vib) Voice.vibrate(40); if (prefs.snd) Voice.beep()
                }
                val failed: (String) -> Unit = { why ->
                    failWhy = why; r.close()
                    if (tool.id != "pd") Actions.saveFailed(pid, tool.id, why, prefs.tier, null, (r.sqi * 100).toInt())
                    phase = "fail"
                }
                if (r is PdRun) PdRunPage(tool, r, { cancel() }, done, failed) else RunPage(tool, r, { cancel() }, done, failed)
            }
        }
        "fail" -> Page(tool.name, back) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.surface).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Ico("bang", 36.dp, T.warn)
                Txt("No reading", 22.sp, FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                Txt("A number would not be reliable, so none is shown.", 15.sp, color = T.fg2, align = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                Txt(failWhy, 15.sp, align = TextAlign.Center, modifier = Modifier.padding(top = 12.dp), raw = true)
                Txt(tool.fix, 15.sp, color = T.fg2, align = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(16.dp)); Btn("Try again", { phase = "intro"; run = null }, color = color); Spacer(Modifier.height(8.dp))
            if (tool.id == "pd" && !prefs.practice) { Btn("Save failed attempt", { Actions.saveFailed(pid, tool.id, failWhy, prefs.tier, null, null); Ui.say("Saved"); back() }, kind = "soft"); Spacer(Modifier.height(8.dp)) }
            Btn("Close", back, kind = "soft")
        }
        else -> Box(Modifier.fillMaxSize()) {
            ResultPage(tool, pid, result!!, back, onAgain = { phase = "intro"; run = null; result = null }, fromPupil)
            if (tool.id == "pd") Txt(Disc.line("pd", prefs.lang), 13.sp, FontWeight.Medium, T.fg, Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(T.surface).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp).semantics { contentDescription = Disc.line("pd", prefs.lang) }, raw = true)
        }
    }
}

@Composable
fun PeoplePicker(sel: Int, onSel: (Int) -> Unit) {
    val d = AppStore.state
    Group { d.people.forEach { p -> Item(p.name, Lists.GP[p.g], raw = true, onClick = { onSel(p.id) }, right = { Row(verticalAlignment = Alignment.CenterVertically) { Avatar(p, 30.dp); Spacer(Modifier.width(10.dp)); if (sel == p.id) Ico("check", 20.dp, T.tint, stroke = 2.6f) else Spacer(Modifier.width(20.dp)) } }) } }
}

// ------------------------------------------------------------------------ live run
@Composable
fun RunPage(tool: Tool, run: Run, onCancel: () -> Unit, onDone: () -> Unit, onFail: (String) -> Unit) {
    var tick by remember { mutableStateOf(0) }
    val hist = remember { FloatArray(180) }
    val trail = remember { FloatArray(80) }
    val color = Color(tool.color)
    LaunchedEffect(run) {
        var lastStage = -1
        while (true) {
            delay(33)
            run.tick(nowMs())
            System.arraycopy(hist, 1, hist, 0, hist.size - 1); hist[hist.size - 1] = run.value.toFloat()
            System.arraycopy(trail, 2, trail, 0, trail.size - 2); trail[trail.size - 2] = run.value.toFloat(); trail[trail.size - 1] = run.value2.toFloat()
            if (run.si != lastStage) { lastStage = run.si; if (AppStore.state.prefs.voice) Voice.speak(run.stages[run.si].t, AppStore.state.prefs.lang); Voice.vibrate(12) }
            tick++
            val f = run.failed
            if (f != null) { onFail(f); break }
            if (run.done) { onDone(); break }
        }
    }
    @Suppress("UNUSED_EXPRESSION") tick
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Txt(tool.name, 17.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f)); Chip(if (run.sqi >= .6) "ok" else if (run.sqi >= .35) "warn" else "bad", tr("Signal") + " " + (run.sqi * 100).toInt() + "%")
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(22.dp)).background(T.surface)) {
            Viz(tool.viz, hist, trail, color, run)
            Column(Modifier.align(Alignment.Center).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(run.hudBig, 64.sp, FontWeight.Bold, color, raw = true)
                Txt(run.hudSmall, 13.sp, color = T.fg2)
            }
        }
        Spacer(Modifier.height(14.dp))
        Txt(run.stages[run.si.coerceIn(0, run.stages.size - 1)].t, 20.sp, FontWeight.Bold, align = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Txt(run.sub, 15.sp, color = T.fg2, align = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 2.dp), raw = true)
        Spacer(Modifier.height(12.dp)); Meter(run.prog.toFloat(), color)
        if (run.gate) Txt(run.msg, 15.sp, FontWeight.Medium, T.warn, Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(12.dp)).background(T.mix(T.warn, .14f, T.bg)).padding(12.dp), align = TextAlign.Center)
        Spacer(Modifier.weight(1f))
        Btn("Cancel", onCancel, kind = "soft", color = T.bad)
    }
}

@Composable
fun Viz(kind: String, hist: FloatArray, trail: FloatArray, color: Color, run: Run) {
    val grid = T.sep; val fg3 = T.fg3
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width; val h = size.height
        if (kind == "pupil") {
            val cx = w / 2; val cy = h / 2; val pr = run.value.toFloat().coerceIn(.1f, .75f)
            val eye = Path(); eye.moveTo(cx - w * .36f, cy); eye.quadraticTo(cx, cy - h * .36f, cx + w * .36f, cy); eye.quadraticTo(cx, cy + h * .36f, cx - w * .36f, cy); eye.close()
            drawPath(eye, Color(0xFFEFECE6)); drawCircle(Color(0xFF6B4A2E), h * .24f, Offset(cx, cy)); drawCircle(Color(0xFF050505), maxOf(h * .035f, pr * h * .3f), Offset(cx, cy))
            drawCircle(Color.White.copy(alpha = .85f), h * .025f, Offset(cx + h * .08f, cy - h * .08f)); drawPath(eye, grid, style = Stroke(width = 4f))
            if (run.flash) drawRect(Color.White.copy(alpha = .75f), Offset.Zero, Size(w, h))
        } else if (kind == "dot") {
            drawLine(grid, Offset(w / 2, 20f), Offset(w / 2, h - 20f), 1.5f); drawLine(grid, Offset(20f, h / 2), Offset(w - 20f, h / 2), 1.5f)
            drawCircle(grid, h * .22f, Offset(w / 2, h / 2), style = Stroke(1.5f)); drawCircle(grid, h * .4f, Offset(w / 2, h / 2), style = Stroke(1.5f))
            for (i in 0 until trail.size / 2) { val a = i / (trail.size / 2f); drawCircle(color.copy(alpha = a * .35f), 5f, Offset(w / 2 + trail[i * 2] * w * .45f, h / 2 + trail[i * 2 + 1] * h * .45f)) }
            drawCircle(color, 11f, Offset(w / 2 + run.value.toFloat() * w * .45f, h / 2 + run.value2.toFloat() * h * .45f))
        } else if (kind == "bars") {
            val n = hist.size / 3; val bw = w / n
            for (i in 0 until n) { var v = 0f; for (k in 0..2) v = maxOf(v, kotlin.math.abs(hist[i * 3 + k])); val bh = (v * (h - 60f)).coerceAtLeast(3f); drawRect(color.copy(alpha = .35f + .65f * v), Offset(i * bw + 1f, h / 2 - bh / 2), Size(bw - 2f, bh)) }
        } else {
            drawLine(grid, Offset(0f, h / 2), Offset(w, h / 2), 1.5f)
            val p = Path()
            for (i in hist.indices) { val x = w * i / (hist.size - 1); val y = h / 2 - hist[i] * (h * .36f); if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }
            drawPath(p, color, style = Stroke(width = 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        drawLine(fg3.copy(alpha = 0f), Offset.Zero, Offset.Zero)
    }
}

// ------------------------------------------------------------------------ result
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ResultPage(tool: Tool, pid: Int, res: Result, back: () -> Unit, onAgain: () -> Unit, fromPupil: Boolean = false) {
    val d = AppStore.state; val p = d.person(pid); val prefs = d.prefs
    val color = T.lvl(res.lvl)
    val tmp = Reading(0, pid, tool.id, res.big, res.unit, res.lvl, res.lab, System.currentTimeMillis())
    val adv = Tools.adviceOf(tmp)
    val syms = remember { mutableStateListOf<String>() }
    var ref by remember { mutableStateOf("") }; var note by remember { mutableStateOf("") }; var saved by remember { mutableStateOf(false) }
    val needRef = prefs.study && p.cons && Tools.REF[tool.id] != null
    Page(tool.name, back) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(T.surface).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt(p.name, 13.sp, color = T.fg2, raw = true)
            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(vertical = 6.dp)) { Txt(res.big, 64.sp, FontWeight.Bold, color, raw = true); Spacer(Modifier.width(6.dp)); Txt(res.unit, 22.sp, color = T.fg2, modifier = Modifier.padding(bottom = 10.dp)) }
            Chip(res.lvl, res.lab)
        }
        Spacer(Modifier.height(12.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.mix(color, .1f, T.bg)).padding(14.dp)) { Txt(adv.t ?: "", 16.sp, FontWeight.SemiBold); Txt(adv.b ?: "", 15.sp, modifier = Modifier.padding(top = 4.dp), lineHeight = 21.sp) }
        if (res.note.isNotEmpty()) Foot(res.note)
        Group { res.rows.forEach { (k, v) -> Item(k, plain = true, raw = true, right = { Txt(v, 15.sp, color = T.fg2, raw = true, align = TextAlign.End, modifier = Modifier.widthIn(max = 190.dp)) }) } }
        if (tool.id == "rr" || tool.id == "crt") {
            SectionTitle("Symptoms today")
            androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Lists.SYM.forEach { s -> val on = s in syms; Txt(s, 14.sp, FontWeight.Medium, if (on) Color.White else T.fg, Modifier.clip(CircleShape).background(if (on) T.tint else T.surface).tap { if (on) syms.remove(s) else syms.add(s) }.padding(horizontal = 12.dp, vertical = 8.dp)) }
            }
        }
        if (needRef) { val meta = Tools.REF[tool.id]!!; SectionTitle("Reference value"); Group { Field(meta.first, ref, { ref = it.filter { c -> c.isDigit() || c == '.' } }, meta.second, KeyboardType.Decimal, max = 8) } }
        SectionTitle("Note"); Group { Fld(note, { note = it }, "Add a short note", max = 80) }
        Spacer(Modifier.height(16.dp))
        Btn(if (saved) "Saved" else "Save reading", {
            if (!saved) {
                if (needRef && ref.toDoubleOrNull() == null) Ui.say("Enter the reference value") else {
                    val ar = AppStore.state.prefs
                    if (res.practice || ar.practice) { Ui.say("Practice: nothing was saved"); back(); return@Btn }
                    Actions.saveReading(pid, tool.id, res, res.q, ar.tier, null, syms.toList(), note, ref.toDoubleOrNull()); saved = true; Ui.say("Saved to history"); back()
                }
            }
        }, enabled = !saved)
        Spacer(Modifier.height(8.dp)); Btn("Measure again", onAgain, kind = "soft"); Spacer(Modifier.height(8.dp))
        if (tool.id == "pupil") { Btn("Also measure pupillary distance (PD)", { MeasureFlow.openPd(pid, true) }, kind = "soft"); Spacer(Modifier.height(8.dp)) }
        if (tool.id == "pd" && fromPupil) { Btn("Back to the pupil result", back, kind = "soft"); Spacer(Modifier.height(8.dp)) }
        Btn("Discard", back, kind = "plain", color = T.bad)
        Foot("A phone screening is not a diagnosis. " + Tools.KB)
        if (tool.id == "pd") Spacer(Modifier.height(48.dp))
    }
}

// ------------------------------------------------------------------------ mosquito
@Composable
fun MozziePage(back: () -> Unit) {
    var running by remember { mutableStateOf(false) }
    var det by remember { mutableStateOf(0.0) }; var fout by remember { mutableStateOf(0.0) }; var hits by remember { mutableStateOf(0) }; var secs by remember { mutableStateOf(0) }
    var ratioIdx by remember { mutableStateOf(1) }; var volIdx by remember { mutableStateOf(0) }; var err by remember { mutableStateOf("") }
    var spec by remember { mutableStateOf(FloatArray(0)) }
    val ctl = remember { MozzieEngine() }
    DisposableEffect(Unit) { onDispose { ctl.stop() } }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        val t0 = nowMs(); var was = false
        while (running) {
            delay(60)
            val s = ctl.step(if (ratioIdx == 0) 1.0 else 1.25, if (volIdx == 0) .06 else .12, nowMs() - t0)
            det = s.det; fout = s.fout; spec = s.spec; secs = ((nowMs() - t0) / 1000).toInt()
            if (s.det > 0 && !was) { hits++; if (AppStore.state.prefs.voice) Voice.speak("Mosquito wingbeat heard at ${s.det.toInt()} hertz", AppStore.state.prefs.lang) }
            was = s.det > 0
        }
    }
    Page("Mosquito sound", back) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(T.surface).height(190.dp)) {
            val tint = T.tint; val ok = T.ok; val fg2 = T.fg2
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height; val bin = ctl.binHz
                fun X(f: Double) = (10 + (f - Dsp.MZ_LO) / (Dsp.MZ_HI - Dsp.MZ_LO) * (w - 20)).toFloat()
                if (spec.isNotEmpty()) { val k0 = Math.ceil(Dsp.MZ_LO / bin).toInt(); val k1 = Math.floor(Dsp.MZ_HI / bin).toInt()
                    var k = k0; while (k <= k1 && k < spec.size) { val v = ((spec[k] + 95) / 60f).coerceIn(0f, 1f); val bh = v * (h - 38f); drawRect(fg2.copy(alpha = .8f), Offset(X(k * bin), h - 26f - bh), Size(3f, bh)); k += 2 } }
                if (det > 0) drawLine(tint, Offset(X(det), 10f), Offset(X(det), h - 26f), 4f)
                if (fout > 0 && fout in Dsp.MZ_LO..Dsp.MZ_HI) drawLine(ok, Offset(X(fout), 26f), Offset(X(fout), h - 26f), 4f)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) { listOf("250 Hz", "500 Hz", "750 Hz", "1000 Hz").forEach { Txt(it, 11.sp, color = T.fg2, raw = true) } }
        Column(Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(14.dp)).background(T.mix(T.warn, .14f, T.bg)).padding(14.dp)) {
            Txt("Not proven to work", 16.sp, FontWeight.SemiBold); Txt("Studies of phone and ultrasonic repellent sounds have not shown reliable protection from bites. This is an experiment. It does not replace bed nets, repellent on the skin, or other malaria and dengue prevention.", 14.sp, modifier = Modifier.padding(top = 4.dp), lineHeight = 20.sp)
        }
        SectionTitle("Now")
        Group {
            Item("Wingbeat heard", plain = true, right = { Txt(if (det > 0) "${det.toInt()} Hz" else "–", 17.sp, FontWeight.SemiBold, raw = true) })
            Item("Counter tone", plain = true, right = { Txt(if (running && fout > 0 && det > 0) "${fout.toInt()} Hz" else "Off", 17.sp, FontWeight.SemiBold, raw = true) })
            Item("Times a mosquito was heard", plain = true, right = { Txt(hits.toString(), 17.sp, FontWeight.SemiBold, raw = true) })
            Item("Running for", plain = true, right = { Txt(if (running) "$secs s" else "0 s", 17.sp, FontWeight.SemiBold, raw = true) })
        }
        SectionTitle("Settings")
        Group {
            Item("Tuning", plain = true, right = { Seg(listOf("Match pitch", "Higher ×1.25"), ratioIdx, { ratioIdx = it }, Modifier.width(210.dp)) })
            Item("Volume", plain = true, right = { Seg(listOf("Low", "Medium"), volIdx, { volIdx = it }, Modifier.width(150.dp)) })
        }
        if (err.isNotEmpty()) Foot(err)
        SectionTitle("How it works")
        Group { listOf("Listens for the steady hum of a mosquito wing, about 250 to 1000 Hz", "Finds that pitch and follows it as it drifts", "Plays a quiet tone tuned from that pitch, and stays silent when nothing is heard").forEachIndexed { i, s -> Item("${i + 1}.  " + trNow(s), plain = true, raw = true) } }
        Foot("Place the phone near you, speaker facing away from your ears and keep the volume low. The microphone cannot tell a wingbeat from a similar hum such as a fan, a voice or its own speaker, so false detections happen.")
        Spacer(Modifier.height(12.dp))
        Btn(if (running) "Stop" else "Start listening", {
            if (running) { ctl.stop(); running = false; det = 0.0; fout = 0.0 } else {
                val go = { try { ctl.start(); hits = 0; running = true; err = "" } catch (e: Exception) { err = e.message ?: "Sound is not available" } }
                if (Platform.has(Manifest.permission.RECORD_AUDIO)) go() else Platform.requestPerms(arrayOf(Manifest.permission.RECORD_AUDIO)) { r -> if (r.values.all { it }) go() else err = "Microphone permission was refused" }
            }
        }, color = if (running) T.bad else null)
    }
}

// ------------------------------------------------------------------------ simple mode home
@Composable
fun SimpleHome() {
    val d = AppStore.state; val nd = nextDose(d); val cur = d.person(d.cur)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(16.dp).padding(bottom = 110.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Txt("Hello, " + cur.name, 32.sp, FontWeight.Bold, modifier = Modifier.padding(top = 10.dp), raw = true)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(T.tint).padding(22.dp)) {
            if (nd != null) {
                Txt("Next medicine", 15.sp, color = Color.White.copy(alpha = .8f)); Txt(nd.m.name, 28.sp, FontWeight.Bold, Color.White, raw = true); Txt(untilStr(nd), 20.sp, color = Color.White, raw = true)
                Spacer(Modifier.height(16.dp)); Txt("I took it", 22.sp, FontWeight.Bold, Color.White, Modifier.fillMaxWidth().clip(CircleShape).background(Color.White.copy(alpha = .24f)).tap { Actions.take(nd.key); Voice.vibrate(25) }.padding(vertical = 18.dp), align = TextAlign.Center)
            } else Txt("All done for today", 28.sp, FontWeight.Bold, Color.White)
        }
        for (id in listOf("crt", "rr")) {
            val c = Tools.get(id)!!
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(T.surface).tap { MeasureFlow.open(id) }.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Tile(c.icon, Color(c.color), 56.dp); Spacer(Modifier.width(16.dp)); Column { Txt(c.name, 22.sp, FontWeight.Bold); Txt(if (id == "crt") "About 10 seconds" else "About 1 minute", 16.sp, color = T.fg2) }
            }
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(T.bad).tap { Sheets.emerg() }.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico("warn", 36.dp, Color.White, stroke = 2.2f); Spacer(Modifier.width(16.dp)); Txt("Emergency", 24.sp, FontWeight.Bold, Color.White)
        }
        Txt("Leave simple mode in Settings", 15.sp, color = T.tint, modifier = Modifier.padding(top = 4.dp).tap { Ui.tab = 4 }, align = TextAlign.Center)
    }
}


// ------------------------------------------------------------------------ pupillary distance run page
@Composable
fun PdRunPage(tool: Tool, run: PdRun, onCancel: () -> Unit, onDone: () -> Unit, onFail: (String) -> Unit) {
    var tick by remember { mutableStateOf(0) }
    val prefs = AppStore.state.prefs
    LaunchedEffect(run) {
        var lastMsg = ""
        while (true) {
            delay(40)
            run.tick(nowMs()); tick++
            if (prefs.voice && run.msg != lastMsg && run.msg.isNotEmpty()) { Voice.speak(run.msg, prefs.lang) }
            lastMsg = run.msg
            val f = run.failed; if (f != null) { onFail(f); break }
            if (run.done) { onDone(); break }
        }
    }
    @Suppress("UNUSED_EXPRESSION") tick
    val color = Color(tool.color); val o = run.overlay
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Txt(tool.name, 17.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f)); Chip(if (run.sqi >= .6) "ok" else if (run.sqi >= .35) "warn" else "bad", tr("Lighting") + " " + (run.sqi * 100).toInt() + "%") }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(20.dp)).background(Color.Black)) {
            AndroidView(factory = { run.preview }, modifier = Modifier.fillMaxSize())
            val ok = T.ok; val warn = T.warn; val white = Color.White
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width; val h = size.height
                if (o != null && o.w > 0) {
                    // the preview is mirrored
                    fun X(x: Double): Float = (1f - (x / o.w).toFloat()) * w
                    fun Y(y: Double): Float = (y / o.h).toFloat() * h
                    if (o.eyesOk) { for (e in listOf(o.eyeR, o.eyeL)) drawCircle(ok, 14f, Offset(X(e[0]), Y(e[1])), style = Stroke(3f)) }
                    o.card?.let { c -> val p = Path(); p.moveTo(X(c[0][0]), Y(c[0][1])); for (i in 1..3) p.lineTo(X(c[i][0]), Y(c[i][1])); p.close(); drawPath(p, if (o.cardConf > 0.6) ok else warn, style = Stroke(4f)) }
                }
                drawCircle(white, 9f, Offset(w / 2, 26f))                                                                        // the dot to look at, next to the lens
                // distance bar: the marked window with a pointer
                val lo = 300f; val hi = 450f; val bx0 = w * 0.1f; val bx1 = w * 0.9f; val by = h - 30f
                drawLine(white.copy(alpha = 0.4f), Offset(bx0, by), Offset(bx1, by), 6f); drawLine(ok, Offset(bx0 + (bx1 - bx0) * 0.25f, by), Offset(bx0 + (bx1 - bx0) * 0.75f, by), 10f)
                if (run.distanceMm > 0) { val px = bx0 + (bx1 - bx0) * ((run.distanceMm.toFloat() - (lo - 75)) / (hi - lo + 150)).coerceIn(0f, 1f); drawCircle(white, 10f, Offset(px, by)) }
            }
            Txt("Look at the dot", 14.sp, FontWeight.SemiBold, Color.White, Modifier.align(Alignment.TopCenter).padding(top = 40.dp), raw = false)
            Column(Modifier.align(Alignment.BottomStart).padding(12.dp).padding(bottom = 22.dp)) { Txt(run.hudBig, 40.sp, FontWeight.Bold, Color.White, raw = true); Txt(run.hudSmall, 12.sp, color = Color.White.copy(alpha = .8f)) }
        }
        Spacer(Modifier.height(8.dp))
        Txt(run.guideText, 15.sp, FontWeight.Medium, align = TextAlign.Center, modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite })
        Txt(run.sub, 14.sp, color = T.fg2, align = TextAlign.Center, modifier = Modifier.fillMaxWidth(), raw = true)
        Spacer(Modifier.height(6.dp)); Meter(run.prog.toFloat(), color)
        if (run.gate) Txt(run.msg, 15.sp, FontWeight.Medium, T.warn, Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).background(T.mix(T.warn, .14f, T.bg)).padding(12.dp).semantics { liveRegion = LiveRegionMode.Assertive }, align = TextAlign.Center)
        Spacer(Modifier.height(8.dp)); Btn("Cancel", onCancel, kind = "soft", color = T.bad)
    }
}
