package app.kipimo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kipimo.core.*
import app.kipimo.data.*
import app.kipimo.notify.CycleReminders

private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
private val FLOWS = listOf("none", "spotting", "light", "medium", "heavy")
private fun dayText(d: Long): String { val (_, m, dd) = Civil.fromDays(d); return "$dd ${MONTHS[m - 1]}" }
private fun rangeText(a: Long, b: Long) = if (a == b) dayText(a) else dayText(a) + " to " + dayText(b)
private val CTX_IDS = listOf("hormonal_contraception" to Ctx.HORMONAL, "postpartum" to Ctx.POSTPARTUM, "breastfeeding" to Ctx.BREASTFEEDING, "recently_stopped_hormonal" to Ctx.STOPPED_HORMONAL, "perimenopause" to Ctx.PERIMENOPAUSE, "early_years_after_first_period" to Ctx.EARLY_YEARS)
private val CTX_LABEL = mapOf("hormonal_contraception" to "Using hormonal contraception", "postpartum" to "Recently gave birth", "breastfeeding" to "Breastfeeding", "recently_stopped_hormonal" to "Recently stopped hormonal contraception", "perimenopause" to "Perimenopause or menopause", "early_years_after_first_period" to "First years after the first period")

/** Derived from the person's own log: a period starts on a flow day that follows at least 3 days without flow. */
fun periodStarts(logs: Map<Long, DayLog>): List<Long> {
    val flow = logs.values.filter { it.flow in listOf("light", "medium", "heavy") }.map { it.day }.sorted(); val out = ArrayList<Long>()
    for (d in flow) if (out.isEmpty() || d - lastFlowBefore(flow, d) > 3) out.add(d)
    return out
}
private fun lastFlowBefore(flow: List<Long>, d: Long): Long = flow.lastOrNull { it < d } ?: (d - 100)

fun cycleInput(pc: PersonCycle, today: Long): CycleIn {
    val logs = pc.logs.values.toList(); val starts = periodStarts(pc.logs)
    val last = starts.lastOrNull() ?: 0L
    var run = 0; var best = 0; for (d in (last until last + 20)) { val f = pc.logs[d]?.flow ?: "none"; if (f != "none") { run++; best = maxOf(best, run) } else run = 0 }
    return CycleIn(starts, today, logs.filter { it.lh == "positive" }.map { it.day }, logs.filter { it.mucus == "egg-white" || it.mucus == "watery" }.map { it.day },
        logs.mapNotNull { l -> l.temp?.let { Temp(l.day, it) } }, pc.ctx or (if (pc.preg != null && pc.preg.endedDay == null) Ctx.PREGNANT else 0), best,
        logs.any { it.day >= today - 7 && it.flow == "heavy" }, logs.any { it.day >= today - 7 && it.pain == 3 })
}

object CycleFlow {
    private val cur get() = AppStore.state.cur
    fun open(preg: Boolean) {
        val p = AppStore.state.prefs
        if (p.pin == null) { Ui.say("Set a PIN first. It protects this data."); Sheets.pin(); return }
        if (CycleStore.unlocked) { push(preg); return }
        unlockSheet { push(preg) }
    }
    private fun push(preg: Boolean) {
        Ui.secure = true
        val e = Ui.push { back -> if (preg) PregHome(back) else CycleHome(back) }
        if (AppStore.state.prefs.voice) Voice.speak(Disc.line("cycle", AppStore.state.prefs.lang), AppStore.state.prefs.lang)
        @Suppress("UNUSED_EXPRESSION") e
    }
    fun unlockSheet(then: () -> Unit) = Ui.sheet { close ->
        var pin by remember { mutableStateOf("") }; var msg by remember { mutableStateOf("") }
        SheetBody("Enter PIN", close) {
            Group { Field("PIN", pin, { pin = it.filter(Char::isDigit) }, "••••", KeyboardType.NumberPassword, true, 6) }
            if (msg.isNotEmpty()) Txt(msg, 14.sp, color = T.bad, modifier = Modifier.padding(top = 8.dp), raw = false)
            Spacer(Modifier.height(12.dp))
            Btn("Unlock", {
                val st = AppStore.state.prefs.pin
                if (st == null || !Crypt.checkPin(pin, st)) { msg = "Wrong PIN"; pin = "" }
                else if (!CycleStore.exists()) { CycleStore.create(pin); close(); then() }
                else when (val u = CycleStore.unlock(pin)) {
                    CycleStore.Unlock.Ok -> { close(); then() }
                    CycleStore.Unlock.Wrong -> { msg = "Wrong PIN"; pin = "" }
                    is CycleStore.Unlock.Locked -> msg = "Too many wrong PINs. Try again later. (${u.ms / 1000} s)"
                    CycleStore.Unlock.Corrupt -> { msg = "This data could not be opened"; DiagStore.failure("cycle", "decrypt_failed", false) }
                }
            })
            Foot("Cycle and pregnancy data is kept in a separate encrypted file on this phone. Wrong PINs are slowed down.")
        }
    }
    /** Brings cycle data back from a backup. Needs a PIN on this phone: the same PIN that protects the cycle tool. */
    fun restoreCycle(json: String, ids: Set<Int>) {
        if (AppStore.state.prefs.pin == null) { Ui.say("Set a PIN first, then restore the backup again to bring back cycle data."); Sheets.pin(); return }
        val go = { try { CycleStore.replaceFrom(json, ids); ids.forEach { refreshReminders(it, Civil.today()) }; Ui.say("Cycle data restored") } catch (e: Exception) { Ui.say("Cycle data could not be restored") } }
        if (CycleStore.unlocked) go() else unlockSheet { go() }
    }
    /** One visible control: leaves at once, clears sensitive views and the key. */
    fun quickExit() { purge(); Platform.act.moveTaskToBack(true) }
    fun purge() { CycleStore.lock(); Ui.sheets.clear(); Ui.screens.clear(); Ui.secure = false; Ui.tab = 0 }

    fun saveDay(pid: Int, l: DayLog, today: Long): String {
        val pc = CycleStore.data?.of(pid) ?: return "locked"
        val cfg = Clinic.cfg
        val chk = Cycle.checkEntry(l.day, today, pc.lastClock, emptyList(), cfg)       // duplicates are replaced, with a visible edit history
        if (chk == "clock_backwards") return "Your phone clock looks wrong. Check the date and try again."
        if (chk == "future_ignored") return "Future dates are not saved."
        if (l.temp != null && !Cycle.tempPlausible(l.temp, cfg)) return "That temperature does not look right."
        val dup = pc.logs.containsKey(l.day)
        val note = (if (dup) "edited " else "added ") + dayText(l.day) + (if (chk == "backdated_flag") " (back-dated)" else "")
        CycleStore.updatePerson(pid) { PersonCycle(it.logs + (l.day to l), it.ctx, it.goal, it.preg, it.edits + note, maxOf(it.lastClock, today), it.postnatalDone, it.sexLogging) }
        refreshReminders(pid, today)
        return if (chk == "backdated_flag") "backdated" else "ok"
    }

    fun refreshReminders(pid: Int, today: Long) {
        val pc = CycleStore.data?.of(pid) ?: return; val cfg = Clinic.cfg; val ev = ArrayList<CycleReminders.Ev>()
        val o = Cycle.predict(cycleInput(pc, today), cfg)
        if (o.hasNext && pc.preg == null) {
            ev.add(CycleReminders.Ev(CycleReminders.at9(o.nextLo - cfg.get("cycle.remind_lead_days").toLong()), "period_soon"))
            ev.add(CycleReminders.Ev(CycleReminders.at9(o.nextHi + cfg.get("cycle.late_days").toLong() + 1), "late"))
            if (o.hasFw && pc.goal == "conceive") ev.add(CycleReminders.Ev(CycleReminders.at9(o.fwLo), "fertile"))
        }
        pc.preg?.let { g -> if (g.endedDay == null) { val r = Preg.calc(PregIn(today, g.lmp, g.scanDay, g.scanGa), cfg); if (r.valid && r.nextAncWeek > 0 && r.nextAncWeek !in g.visits) ev.add(CycleReminders.Ev(CycleReminders.at9(r.nextAncDay - 2), "anc")) } }
        CycleReminders.schedule(Platform.act, ev.sortedBy { it.atMs })
    }
}

@Composable
private fun Pinned(kind: String = "cycle") {
    val lang = AppStore.state.prefs.lang
    Txt(Disc.line(kind, lang), 13.sp, FontWeight.Medium, T.fg, Modifier.fillMaxWidth().background(T.surface).padding(horizontal = 16.dp, vertical = 10.dp).semantics { contentDescription = Disc.line(kind, lang) }, raw = true)
}

@Composable
private fun TopBar(title: String, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.tap { CycleStore.lock(); back(); Ui.secure = false }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) { Ico("chev", 18.dp, T.tint, Modifier.graphicsLayer { rotationZ = 180f }, 2.6f); Txt("Back", 17.sp, color = T.tint) }
        Spacer(Modifier.weight(1f))
        Txt("Quick exit", 15.sp, FontWeight.SemiBold, Color.White, Modifier.clip(CircleShape).background(T.bad).tap { CycleFlow.quickExit() }.defaultMinSize(minHeight = 44.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 14.dp))
    }
    Txt(title, 28.sp, FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp))
}

// ------------------------------------------------------------------------ cycle
@Composable
fun CycleHome(back: () -> Unit) {
    val data = CycleStore.data
    if (data == null) { LaunchedEffect(Unit) { back() }; return }
    val pid = AppStore.state.cur; val pc = data.of(pid); val cfg = Clinic.cfg; val today = Civil.today(); val lang = AppStore.state.prefs.lang
    val o = Cycle.predict(cycleInput(pc, today), cfg)
    var month by remember { mutableStateOf(Civil.fromDays(today).let { it.first * 12 + it.second - 1 }) }
    Column(Modifier.fillMaxSize().background(T.bg)) {
        TopBar("Cycle", back)
        Column(Modifier.weight(1f).vscroll().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            // ---- the estimate, always with its confidence and the number of cycles it rests on ----
            Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(18.dp)).background(T.surface).padding(16.dp)) {
                if (o.hasNext) {
                    Txt(tr("Next period") + ": " + rangeText(o.nextLo, o.nextHi) + " (" + tr("estimated") + ", " + tr(o.confidence) + ")", 17.sp, FontWeight.SemiBold, raw = true)
                    Txt("Based on ${o.nUsed} cycle${if (o.nUsed == 1) "" else "s"}. Data completeness ${(o.completeness * 100).toInt()}%.", 13.sp, color = T.fg2, modifier = Modifier.padding(top = 2.dp))
                } else Txt(if (pc.preg != null && pc.preg.endedDay == null) "Period and fertile-window estimates are paused during pregnancy." else "Log at least 2 completed cycles to see an estimate.", 15.sp)
                if (o.hasFw) Txt(tr("Fertile window (estimate)") + ": " + rangeText(o.fwLo, o.fwHi), 16.sp, FontWeight.Medium, T.info, Modifier.padding(top = 10.dp), raw = true)
                else if (o.status == "suppressed" && pc.preg == null) Txt("Cycle estimates are not reliable right now. You can keep logging.", 14.sp, color = T.fg2, modifier = Modifier.padding(top = 10.dp))
                else if (o.status == "not_enough_regular_data") Txt("Not enough regular data for a reliable estimate", 14.sp, color = T.fg2, modifier = Modifier.padding(top = 10.dp))
                if (o.ovConfirmed) Txt(tr("Confirmed") + ": ovulation about " + dayText(o.ovDay) + " (temperature rise)", 13.sp, color = T.ok, modifier = Modifier.padding(top = 6.dp), raw = true)
                else if (o.lhSign) Txt("Positive LH test: ovulation is expected about " + rangeText(o.lhLo, o.lhHi) + " (a sign, not a measurement).", 13.sp, color = T.fg2, modifier = Modifier.padding(top = 6.dp))
                if (o.mucusSign) Txt("Egg-white or watery mucus logged this cycle (a sign, not a measurement).", 13.sp, color = T.fg2, modifier = Modifier.padding(top = 4.dp))
                if (o.hasNext) Txt("Calendar estimates can be wrong, especially when cycles vary.", 12.sp, color = T.fg2, modifier = Modifier.padding(top = 8.dp))
            }
            if (o.late) Txt("Your period is late. A pregnancy test or a visit to your clinic can help.", 15.sp, FontWeight.Medium, T.warn, Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(12.dp)).background(T.mix(T.warn, .14f, T.bg)).padding(12.dp))
            o.flags.filter { it in listOf("long_bleeding", "repeated_atypical_cycles", "no_period_90_days", "very_heavy_flow", "severe_pain") }.forEach { f ->
                Txt("Consider mentioning this at a clinic: " + when (f) { "long_bleeding" -> "bleeding for more than a week"; "repeated_atypical_cycles" -> "cycles that are often much shorter or longer than usual"; "no_period_90_days" -> "no period for about three months"; "very_heavy_flow" -> "very heavy flow"; else -> "severe pain" }, 14.sp, color = T.fg2, modifier = Modifier.padding(top = 8.dp))
            }
            // ---- quick log: two taps at most ----
            SectionTitle("Log today")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn("Period started", { val r = CycleFlow.saveDay(pid, DayLog(today, flow = "medium"), today); Ui.say(if (r == "ok" || r == "backdated") "Saved" else r) }, Modifier.weight(1f), kind = "soft")
                Btn("Period ended", { val r = CycleFlow.saveDay(pid, DayLog(today, flow = "none"), today); Ui.say(if (r == "ok" || r == "backdated") "Saved" else r) }, Modifier.weight(1f), kind = "soft")
            }
            Spacer(Modifier.height(8.dp))
            Seg(FLOWS.map { it.replaceFirstChar { c -> c.uppercase() } }, FLOWS.indexOf(pc.logs[today]?.flow ?: "none").coerceAtLeast(0), { i -> val e = pc.logs[today]; val r = CycleFlow.saveDay(pid, DayLog(today, FLOWS[i], e?.pain ?: -1, e?.mucus ?: "", e?.mood ?: "", e?.temp, e?.lh ?: "", e?.pregTest ?: "", e?.medicine ?: false, e?.note ?: "", e?.sex ?: false), today); if (r != "ok" && r != "backdated") Ui.say(r) else if (pc.preg != null && pc.preg.endedDay == null && FLOWS[i] != "none") CycleSheets.danger(pid) })
            Spacer(Modifier.height(8.dp)); Btn("More details for today", { CycleSheets.log(pid, today) }, kind = "plain")
            // ---- calendar ----
            SectionTitle("Calendar"); Calendar(month, { month += it }, pc, o, today, lang)
            Legend()
            // ---- cycle wheel ----
            val starts = cycleInput(pc, today).starts.filter { it <= today }
            if (starts.isNotEmpty() && pc.preg == null) { SectionTitle("Cycle day"); Wheel(o, (today - starts.last() + 1).toInt(), pc.ctx, today, starts.last()) }
            if (o.lengths.isNotEmpty()) { SectionTitle("Cycle lengths"); LengthChart(o.lengths, o.median) }
            SectionTitle("More")
            Group {
                Item("Symptoms by cycle day", plain = true, chev = true, onClick = { CycleSheets.symptoms(pid) })
                Item("How this estimate works and why it can be wrong", plain = true, chev = true, onClick = { Ui.push { b -> HowPage(b) } })
                Item("Family planning", "Calendar estimates are not a reliable way to prevent pregnancy. Ask your nearest health facility about family planning.", plain = true, onClick = { Sheets.facility() })
                Item("Settings and privacy", plain = true, chev = true, onClick = { CycleSheets.settings(pid) })
                if (pc.edits.isNotEmpty()) Item("Edit history", "${pc.edits.size} changes, newest first", plain = true, chev = true, onClick = { CycleSheets.edits(pc.edits) })
            }
            Foot("Medicine reminders use your existing reminders. Ask a pharmacist or your clinic what to do if you miss a dose.")
        }
        Pinned("cycle")
        Spacer(Modifier.navigationBarsPadding())
    }
}

@Composable fun Modifier.vscroll(): Modifier = this.verticalScroll(androidx.compose.foundation.rememberScrollState())

@Composable
private fun Calendar(month: Int, shift: (Int) -> Unit, pc: PersonCycle, o: CycleOut, today: Long, lang: String) {
    val y = month / 12; val m = month % 12 + 1
    val first = Civil.toDays(y, m, 1); val len = Civil.toDays(if (m == 12) y + 1 else y, if (m == 12) 1 else m + 1, 1) - first
    val offset = Civil.weekday(first)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.surface).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("‹", 24.sp, color = T.tint, modifier = Modifier.tap { shift(-1) }.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp).wrapContentHeight(Alignment.CenterVertically), align = TextAlign.Center)
            Txt("${MONTHS[m - 1]} $y", 16.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f), align = TextAlign.Center, raw = true)
            Txt("›", 24.sp, color = T.tint, modifier = Modifier.tap { shift(1) }.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp).wrapContentHeight(Alignment.CenterVertically), align = TextAlign.Center)
        }
        Row(Modifier.fillMaxWidth()) { Lists.WD.forEach { Txt(it.take(2), 11.sp, color = T.fg2, modifier = Modifier.weight(1f), align = TextAlign.Center, raw = true) } }
        var d = 0
        while (d < len + offset) {
            Row(Modifier.fillMaxWidth()) {
                for (c in 0 until 7) {
                    val idx = d + c - offset
                    if (idx < 0 || idx >= len) { Spacer(Modifier.weight(1f).height(44.dp)); continue }
                    val day = first + idx; val log = pc.logs[day]
                    val logged = log != null && log.flow in listOf("light", "medium", "heavy"); val spot = log?.flow == "spotting"
                    val predPeriod = o.hasNext && day in o.nextLo..o.nextHi && day > today; val fertile = o.hasFw && day in o.fwLo..o.fwHi; val ovr = o.hasOv && day in o.ovLo..o.ovHi; val ovc = o.ovConfirmed && day == o.ovDay
                    val desc = "${idx + 1} ${MONTHS[m - 1]}, " + listOfNotNull(if (logged) "logged period day" else null, if (spot) "logged spotting" else null, if (predPeriod) "predicted period day" else null, if (fertile) "predicted fertile day" else null, if (ovc) "confirmed ovulation" else if (ovr) "estimated ovulation range" else null, if (day == today) "today" else null).joinToString(", ").ifEmpty { "no entry" }
                    val tint = T.tint; val info = T.info; val warn = T.warn; val fg = T.fg; val okc = T.ok
                    Box(Modifier.weight(1f).height(44.dp).tap { CycleSheets.log(AppStore.state.cur, day) }.semantics { contentDescription = desc }, contentAlignment = Alignment.Center) {
                        Canvas(Modifier.fillMaxSize()) {
                            val cx = size.width / 2; val cy = size.height / 2; val r = minOf(size.width, size.height) * 0.4f
                            if (logged) drawCircle(tint, r, Offset(cx, cy)) else if (spot) drawCircle(tint, r * 0.4f, Offset(cx, cy))
                            if (predPeriod) drawCircle(tint, r, Offset(cx, cy), style = Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))))
                            if (fertile) { val p = Path(); p.moveTo(cx, cy - r - 2); p.lineTo(cx + r + 2, cy); p.lineTo(cx, cy + r + 2); p.lineTo(cx - r - 2, cy); p.close(); drawPath(p, info, style = Stroke(2.5f)) }
                            if (ovr || ovc) { val p = Path(); p.moveTo(cx, cy + r * 0.2f); p.lineTo(cx + r * 0.5f, cy + r * 0.95f); p.lineTo(cx - r * 0.5f, cy + r * 0.95f); p.close(); if (ovc) drawPath(p, okc) else drawPath(p, warn, style = Stroke(2f)) }
                            if (day == today) drawRect(fg, Offset(1f, 1f), Size(size.width - 2f, size.height - 2f), style = Stroke(1.5f))
                        }
                        Txt("${idx + 1}", 13.sp, if (logged) FontWeight.Bold else FontWeight.Normal, if (logged) Color.White else T.fg, raw = true)
                    }
                }
            }
            d += 7
        }
    }
}

@Composable
private fun Legend() {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Txt("● logged period    ○ predicted period (dashed)", 12.sp, color = T.fg2, raw = false)
        Txt("◇ fertile window (estimate)    △ estimated ovulation range    ▲ confirmed", 12.sp, color = T.fg2, raw = false)
        Txt("Every symbol has its own shape. Colour is never the only signal.", 12.sp, color = T.fg2)
    }
}

@Composable
private fun Wheel(o: CycleOut, day: Int, ctx: Int, today: Long, lastStart: Long) {
    val suppressed = ctx and (Ctx.HORMONAL or Ctx.POSTPARTUM or Ctx.BREASTFEEDING or Ctx.STOPPED_HORMONAL or Ctx.PERIMENOPAUSE or Ctx.EARLY_YEARS) != 0
    val phase = when { day <= 5 -> "Period"; suppressed || !o.hasFw -> ""; today in o.fwLo..o.fwHi -> "Fertile window (estimate)"; today < o.fwLo -> "Follicular"; else -> "Luteal" }
    val tint = T.tint; val track = T.surface2
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.surface).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(84.dp)) {
            drawCircle(track, size.minDimension / 2 - 6, style = Stroke(12f))
            val sweep = if (o.median > 0) (day / o.median.toFloat()).coerceIn(0f, 1f) * 360f else 0f
            drawArc(tint, -90f, sweep, false, style = Stroke(12f), topLeft = Offset(6f, 6f), size = Size(size.width - 12f, size.height - 12f))
        }
        Column(Modifier.padding(start = 14.dp)) {
            Txt("Cycle day $day" + (if (o.median > 0) " of about ${o.median.toInt()}" else ""), 17.sp, FontWeight.SemiBold, raw = true)
            if (o.hasNext) Txt("Next period expected in about ${maxOf(0L, o.nextC - today)} days (${o.confidence}).", 13.sp, color = T.fg2, raw = true)
            if (phase.isNotEmpty()) Txt("Phase: $phase", 13.sp, color = T.fg2, raw = true)
        }
    }
}

@Composable
private fun LengthChart(lengths: List<Int>, median: Double) {
    val bar = T.info; val line = T.tint
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.surface).padding(12.dp)) {
        Canvas(Modifier.fillMaxWidth().height(90.dp)) {
            val mx = (lengths.maxOrNull() ?: 35).coerceAtLeast(35).toFloat() + 3; val w = size.width / lengths.size
            lengths.forEachIndexed { i, l -> val h = l / mx * size.height; drawRect(bar, Offset(i * w + 4, size.height - h), Size(w - 8, h)) }
            val y = size.height - (median / mx * size.height).toFloat(); drawLine(line, Offset(0f, y), Offset(size.width, y), 3f)
        }
        Txt("Cycle lengths in days: " + lengths.joinToString(", ") + ". The line is the median (${median.toInt()}).", 12.sp, color = T.fg2, modifier = Modifier.padding(top = 6.dp), raw = true)
    }
}

@Composable
fun HowPage(back: () -> Unit) {
    Page("How this estimate works and why it can be wrong", back) {
        Group {
            listOf("The app looks at the length of your last few cycles, from the first day of one period to the first day of the next.",
                "It shows a range, not a day. The range is wider when your cycles vary.", "Ovulation is estimated by counting back about two weeks from the next period. Your own luteal phase is used once you have confirmed ovulation with temperature readings.",
                "A positive ovulation test or a lasting rise in morning temperature are signs. They help, but they are not exact.", "Illness, stress, travel, breastfeeding, hormonal medicines and the first years after the first period can all change a cycle.",
                "So an estimate can be wrong, and it is not a way to prevent pregnancy. For family planning ask your nearest health facility.").forEach { Item(it, plain = true) }
        }
        Foot(Disc.line("cycle", AppStore.state.prefs.lang))
    }
}

// ------------------------------------------------------------------------ pregnancy
@Composable
fun PregHome(back: () -> Unit) {
    val data = CycleStore.data
    if (data == null) { LaunchedEffect(Unit) { back() }; return }
    val pid = AppStore.state.cur; val pc = data.of(pid); val cfg = Clinic.cfg; val today = Civil.today(); val g = pc.preg
    Column(Modifier.fillMaxSize().background(T.bg)) {
        TopBar("Pregnancy", back)
        Column(Modifier.weight(1f).vscroll().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            if (g == null || g.endedDay != null) {
                Txt(if (g?.endedDay != null) "Your pregnancy record has ended. You can restart cycle tracking whenever you like." else "Start pregnancy tracking with the first day of your last period, or a scan date.", 15.sp, color = T.fg2, modifier = Modifier.padding(vertical = 12.dp))
                if (g?.endedDay != null) { Btn("Restart cycle tracking", { CycleStore.updatePerson(pid) { PersonCycle(it.logs, it.ctx, it.goal, null, it.edits, it.lastClock, it.postnatalDone, it.sexLogging) }; CycleFlow.refreshReminders(pid, today); Ui.say("Cycle tracking restarted") }); Spacer(Modifier.height(8.dp)); Btn("Postnatal check", { CycleSheets.postnatal(pid) }, kind = "soft") }
                else Btn("Start tracking", { CycleSheets.startPreg(pid) })
            } else {
                val r = Preg.calc(PregIn(today, g.lmp, g.scanDay, g.scanGa), cfg)
                if (!r.valid) Txt("The dates do not look right (${r.why}). Check them.", 15.sp, color = T.warn, modifier = Modifier.padding(vertical = 12.dp))
                else {
                    Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(18.dp)).background(T.surface).padding(16.dp)) {
                        Txt("${r.weeks} weeks ${r.days} days", 28.sp, FontWeight.Bold, raw = true)
                        Txt("Trimester ${r.trimester} · about month ${r.month}", 14.sp, color = T.fg2, raw = true)
                        val goText = if (r.daysToDue >= 0) r.daysToDue.toString() + " days to go" else (-r.daysToDue).toString() + " days past"
                        Txt("Due date (estimate): " + dayText(r.due) + " · " + goText, 15.sp, modifier = Modifier.padding(top = 8.dp), raw = true)
                        val how = if (r.method == "scan") (if (r.redated) "scan dating (the scan differed from the last period by " + r.diffDays + " days)" else "scan dating") else "last period date"
                        Txt("Set by " + how + ". Most babies arrive within a few weeks either side.", 13.sp, color = T.fg2, modifier = Modifier.padding(top = 4.dp))
                        Txt("Baby size and development are general. Typical, every pregnancy differs.", 12.sp, color = T.fg2, modifier = Modifier.padding(top = 6.dp))
                    }
                    SectionTitle("Antenatal visits")
                    Group {
                        r.ancWeeks.forEach { w -> val done = w in g.visits
                            Item("Contact at about $w weeks", if (w == r.nextAncWeek) "Next: about " + dayText(r.start + w * 7) else null, plain = true, raw = true, onClick = { CycleStore.updatePerson(pid) { p -> PersonCycle(p.logs, p.ctx, p.goal, p.preg?.let { q -> PregState(q.lmp, q.scanDay, q.scanGa, if (done) q.visits - w else q.visits + w, q.danger, q.highRisk, q.multiple, q.kicks, q.endedDay, q.endedKind) }, p.edits, p.lastClock, p.postnatalDone, p.sexLogging) }; CycleFlow.refreshReminders(pid, today) },
                                right = { Box(Modifier.size(26.dp).clip(CircleShape).background(if (done) T.ok else T.surface2), contentAlignment = Alignment.Center) { if (done) Ico("check", 16.dp, Color.White, stroke = 2.6f) } }) }
                    }
                    Foot("Based on the WHO 8-contact model. To be confirmed against the Kenya MoH schedule.")
                    SectionTitle("Danger signs")
                    Btn("Check danger signs", { CycleSheets.danger(pid) }, color = T.bad, kind = "soft")
                    if (r.ancWeeks.isNotEmpty() && r.weeks >= 28) { SectionTitle("Baby movements"); Group { Item("Kick counter", "${g.kicks.count { it > System.currentTimeMillis() - 86_400_000L }} movements in the last 24 hours", plain = true, onClick = { CycleStore.updatePerson(pid) { p -> PersonCycle(p.logs, p.ctx, p.goal, p.preg?.let { q -> PregState(q.lmp, q.scanDay, q.scanGa, q.visits, q.danger, q.highRisk, q.multiple, q.kicks + System.currentTimeMillis(), q.endedDay, q.endedKind) }, p.edits, p.lastClock, p.postnatalDone, p.sexLogging) } }, right = { Txt("Tap", 15.sp, FontWeight.SemiBold, T.tint) }) }; Foot("Tell your clinic if the baby is moving less than usual.") }
                    SectionTitle("Recorded by you or your clinic")
                    Group { Toggle("Multiple pregnancy", "Entered by you or your clinic only", g.multiple) { v -> CycleStore.updatePerson(pid) { p -> PersonCycle(p.logs, p.ctx, p.goal, p.preg?.let { q -> PregState(q.lmp, q.scanDay, q.scanGa, q.visits, q.danger, q.highRisk, v, q.kicks, q.endedDay, q.endedKind) }, p.edits, p.lastClock, p.postnatalDone, p.sexLogging) } }
                        Toggle("High risk, per clinic", "Entered by you or your clinic only. The app infers nothing", g.highRisk) { v -> CycleStore.updatePerson(pid) { p -> PersonCycle(p.logs, p.ctx, p.goal, p.preg?.let { q -> PregState(q.lmp, q.scanDay, q.scanGa, q.visits, q.danger, v, q.multiple, q.kicks, q.endedDay, q.endedKind) }, p.edits, p.lastClock, p.postnatalDone, p.sexLogging) } } }
                    Spacer(Modifier.height(14.dp)); Btn("Pregnancy has ended", { CycleSheets.endPreg(pid) }, kind = "plain")
                }
            }
        }
        Pinned("cycle")
        Spacer(Modifier.navigationBarsPadding())
    }
}

@Composable
fun DateFields(initial: Long, onChange: (Long?) -> Unit) {
    val (y0, m0, d0) = Civil.fromDays(initial)
    var d by remember { mutableStateOf(d0.toString()) }; var m by remember { mutableStateOf(m0.toString()) }; var y by remember { mutableStateOf(y0.toString()) }
    fun push() { val dd = d.toIntOrNull(); val mm = m.toIntOrNull(); val yy = y.toIntOrNull(); onChange(if (dd == null || mm == null || yy == null || mm !in 1..12 || dd < 1 || yy < 1990 || yy > 2100 || dd > (Civil.toDays(if (mm == 12) yy + 1 else yy, if (mm == 12) 1 else mm + 1, 1) - Civil.toDays(yy, mm, 1))) null else Civil.toDays(yy, mm, dd)) }
    Row(Modifier.fillMaxWidth()) {
        Box(Modifier.weight(1f)) { Fld(d, { d = it.filter(Char::isDigit).take(2); push() }, "Day", keyboard = KeyboardType.Number, max = 2) }
        Box(Modifier.weight(1f)) { Fld(m, { m = it.filter(Char::isDigit).take(2); push() }, "Month", keyboard = KeyboardType.Number, max = 2) }
        Box(Modifier.weight(1.3f)) { Fld(y, { y = it.filter(Char::isDigit).take(4); push() }, "Year", keyboard = KeyboardType.Number, max = 4) }
    }
}

object CycleSheets {
    fun log(pid: Int, day: Long) = Ui.sheet { close ->
        val pc = CycleStore.data?.of(pid); if (pc == null) { close(); return@sheet }
        val e = pc.logs[day]
        var flow by remember { mutableStateOf(FLOWS.indexOf(e?.flow ?: "none").coerceAtLeast(0)) }; var pain by remember { mutableStateOf((e?.pain ?: -1) + 1) }
        val mucusOpts = listOf("", "dry", "sticky", "creamy", "watery", "egg-white"); var mucus by remember { mutableStateOf(mucusOpts.indexOf(e?.mucus ?: "").coerceAtLeast(0)) }
        val moods = listOf("", "Good", "Low", "Anxious", "Irritable", "Tired"); var mood by remember { mutableStateOf(moods.indexOf(e?.mood ?: "").coerceAtLeast(0)) }
        var temp by remember { mutableStateOf(e?.temp?.toString() ?: "") }; val lhO = listOf("", "negative", "positive"); var lh by remember { mutableStateOf(lhO.indexOf(e?.lh ?: "").coerceAtLeast(0)) }
        val ptO = listOf("", "negative", "positive"); var pt by remember { mutableStateOf(ptO.indexOf(e?.pregTest ?: "").coerceAtLeast(0)) }
        var med by remember { mutableStateOf(e?.medicine ?: false) }; var note by remember { mutableStateOf(e?.note ?: "") }; var sex by remember { mutableStateOf(e?.sex ?: false) }
        SheetBody(dayText(day), close, "Save", {
            val t = temp.replace(',', '.').toDoubleOrNull()
            if (temp.isNotBlank() && t == null) Ui.say("That temperature does not look right.") else {
                val r = CycleFlow.saveDay(pid, DayLog(day, FLOWS[flow], pain - 1, mucusOpts[mucus], moods[mood], t?.let { Math.round(it * 10) / 10.0 }, lhO[lh], ptO[pt], med, note.take(200), sex), Civil.today())
                if (r == "ok" || r == "backdated") {
                    Ui.say(if (r == "backdated") "Saved as a back-dated entry" else "Saved"); close()
                    val preg = CycleStore.data?.of(pid)?.preg
                    if (ptO[pt] == "positive" && preg == null) startPreg(pid, "Start pregnancy tracking?") else if (preg != null && preg.endedDay == null && FLOWS[flow] != "none") danger(pid)
                } else Ui.say(r)
            }
        }) {
            SectionTitle("Flow"); Seg(FLOWS.map { it.replaceFirstChar { c -> c.uppercase() } }, flow, { flow = it })
            SectionTitle("Pain"); Seg(listOf("Not logged", "None", "Mild", "Moderate", "Severe"), pain, { pain = it })
            SectionTitle("Cervical mucus"); Seg(listOf("–", "Dry", "Sticky", "Creamy", "Watery", "Egg-white"), mucus, { mucus = it })
            SectionTitle("Mood"); Seg(moods.mapIndexed { i, s -> if (i == 0) "–" else s }, mood, { mood = it })
            SectionTitle("Basal body temperature (°C)"); Group { Fld(temp, { temp = it }, "36.5", keyboard = KeyboardType.Decimal, max = 5) }
            SectionTitle("Ovulation (LH) test"); Seg(listOf("Not done", "Negative", "Positive"), lh, { lh = it })
            SectionTitle("Pregnancy test"); Seg(listOf("Not done", "Negative", "Positive"), pt, { pt = it })
            Spacer(Modifier.height(8.dp)); Group { Toggle("Medicine taken", "Uses your reminders. Ask a pharmacist or your clinic what to do if you miss a dose.", med) { med = it }; if (pc.sexLogging) Toggle("Sexual activity", "Private. Off by default", sex) { sex = it } }
            SectionTitle("Note"); Group { Fld(note, { note = it }, "Add a short note", max = 200) }
            Foot(Disc.line("cycle", AppStore.state.prefs.lang))
        }
    }

    fun startPreg(pid: Int, title: String = "Start pregnancy tracking") = Ui.sheet { close ->
        var lmp by remember { mutableStateOf<Long?>(Civil.today() - 56) }; var scan by remember { mutableStateOf(false) }; var scanDay by remember { mutableStateOf<Long?>(Civil.today()) }; var w by remember { mutableStateOf("") }; var dd by remember { mutableStateOf("0") }
        SheetBody(title, close, "Start", {
            val cfg = Clinic.cfg; val sd = if (scan) scanDay else null; val ga = (w.toIntOrNull() ?: 0) * 7 + (dd.toIntOrNull() ?: 0)
            val r = Preg.calc(PregIn(Civil.today(), lmp, sd, ga), cfg)
            if (!r.valid) Ui.say("The dates do not look right.") else {
                CycleStore.updatePerson(pid) { p -> PersonCycle(p.logs, p.ctx, p.goal, PregState(lmp, sd, ga), p.edits + "pregnancy started", p.lastClock, false, p.sexLogging) }
                CycleFlow.refreshReminders(pid, Civil.today()); close(); Ui.say("Saved")
            }
        }) {
            Foot("This does not say you are pregnant. It records dates you enter so the app can show weeks and visits.")
            SectionTitle("First day of the last period"); Group { DateFields(Civil.today() - 56) { lmp = it } }
            Group { Toggle("I have a scan date", null, scan) { scan = it } }
            if (scan) { SectionTitle("Scan date"); Group { DateFields(Civil.today()) { scanDay = it } }; SectionTitle("Age at the scan"); Group { Field("Weeks", w, { w = it.filter(Char::isDigit).take(2) }, "10", KeyboardType.Number, max = 2); Field("Days", dd, { dd = it.filter(Char::isDigit).take(1) }, "0", KeyboardType.Number, max = 1) }; Foot("The scan sets the due date only when it differs from the last-period date by more than the clinic’s threshold for that stage. The clinician confirms the rule.") }
        }
    }

    fun danger(pid: Int) = Ui.sheet { close ->
        val cfg = Clinic.cfg; val ids = cfg.list("preg.danger_signs"); val ticked = remember { mutableStateListOf<String>() }
        val labels = mapOf("bleeding" to "Vaginal bleeding", "severe_headache" to "Severe headache", "blurred_vision" to "Blurred vision", "fits" to "Convulsions or fits", "severe_abdominal_pain" to "Severe abdominal pain", "fever" to "Fever", "leaking_fluid" to "Leaking fluid",
            "face_hand_swelling" to "Swelling of the face or hands", "baby_moving_less" to "Baby moving much less than usual", "fainting" to "Fainting", "one_sided_pain" to "Severe one-sided or shoulder pain", "severe_vomiting" to "Severe vomiting, cannot keep fluids down", "breathing_difficulty" to "Difficulty breathing")
        SheetBody("Danger signs", close) {
            Group { ids.forEach { id -> Item(labels[id] ?: id, plain = true, onClick = { if (id in ticked) ticked.remove(id) else ticked.add(id) }, right = { Box(Modifier.size(26.dp).clip(CircleShape).background(if (id in ticked) T.bad else T.surface2), contentAlignment = Alignment.Center) { if (id in ticked) Ico("check", 16.dp, Color.White, stroke = 2.6f) } }) } }
            if (Preg.dangerAny(ticked, ids)) {
                Spacer(Modifier.height(10.dp)); Txt("These can be serious. Please go to a health facility today.", 17.sp, FontWeight.Bold, T.bad, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.mix(T.bad, .12f, T.bg)).padding(14.dp))
                Spacer(Modifier.height(10.dp)); Btn("Emergency", { Sheets.emerg() }, color = T.bad); Spacer(Modifier.height(8.dp)); Btn("My health facility", { Sheets.facility() }, kind = "soft")
                Spacer(Modifier.height(8.dp)); Btn("Record this", { val now = System.currentTimeMillis(); CycleStore.updatePerson(pid) { p -> PersonCycle(p.logs, p.ctx, p.goal, p.preg?.let { q -> PregState(q.lmp, q.scanDay, q.scanGa, q.visits, q.danger + ticked.map { now to it }, q.highRisk, q.multiple, q.kicks, q.endedDay, q.endedKind) }, p.edits, p.lastClock, p.postnatalDone, p.sexLogging) }; Ui.say("Recorded") }, kind = "plain")
            }
        }
    }

    fun postnatal(pid: Int) = Ui.sheet { close ->
        val ids = Clinic.cfg.list("post.danger_signs"); val ticked = remember { mutableStateListOf<String>() }
        val labels = mapOf("heavy_bleeding" to "Heavy bleeding", "fever" to "Fever", "severe_headache" to "Severe headache", "foul_discharge" to "Foul-smelling discharge", "low_mood" to "Low mood that does not lift", "breathing_difficulty" to "Difficulty breathing")
        SheetBody("After the birth", close) {
            Group { ids.forEach { id -> Item(labels[id] ?: id, plain = true, onClick = { if (id in ticked) ticked.remove(id) else ticked.add(id) }, right = { Box(Modifier.size(26.dp).clip(CircleShape).background(if (id in ticked) T.bad else T.surface2), contentAlignment = Alignment.Center) { if (id in ticked) Ico("check", 16.dp, Color.White, stroke = 2.6f) } }) } }
            if (Preg.dangerAny(ticked, ids)) { Spacer(Modifier.height(10.dp)); Txt("These can be serious. Please go to a health facility today.", 17.sp, FontWeight.Bold, T.bad, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.mix(T.bad, .12f, T.bg)).padding(14.dp)); Spacer(Modifier.height(10.dp)); Btn("Emergency", { Sheets.emerg() }, color = T.bad) }
            Spacer(Modifier.height(10.dp)); Btn("Mark recently gave birth", { CycleStore.updatePerson(pid) { p -> PersonCycle(p.logs, p.ctx or Ctx.POSTPARTUM, p.goal, p.preg, p.edits, p.lastClock, true, p.sexLogging) }; Ui.say("Saved"); close() }, kind = "soft")
        }
    }

    fun endPreg(pid: Int) = Ui.sheet { close ->
        SheetBody("Pregnancy record", close) {
            Txt("Whatever happened, take the time you need. You can record the end of the pregnancy here. Nothing is assumed.", 16.sp, lineHeight = 22.sp, modifier = Modifier.padding(vertical = 8.dp))
            for ((k, label) in listOf("birth" to "A baby was born", "other" to "The pregnancy ended in another way")) { Btn(label, { CycleStore.updatePerson(pid) { p -> PersonCycle(p.logs, if (k == "birth") p.ctx or Ctx.POSTPARTUM else p.ctx, p.goal, p.preg?.let { q -> PregState(q.lmp, q.scanDay, q.scanGa, q.visits, q.danger, q.highRisk, q.multiple, q.kicks, Civil.today(), k) }, p.edits + "pregnancy record ended", p.lastClock, p.postnatalDone, p.sexLogging) }; CycleFlow.refreshReminders(pid, Civil.today()); close() }, kind = "soft"); Spacer(Modifier.height(8.dp)) }
        }
    }

    fun symptoms(pid: Int) = Ui.sheet { close ->
        val pc = CycleStore.data?.of(pid) ?: run { close(); return@sheet }; val starts = periodStarts(pc.logs)
        SheetBody("Symptoms by cycle day", close) {
            if (starts.isEmpty()) Foot("Log a period to see symptoms by cycle day.") else Group {
                pc.logs.values.filter { it.flow != "none" || it.pain >= 0 || it.mucus.isNotEmpty() || it.mood.isNotEmpty() }.sortedByDescending { it.day }.take(60).forEach { l ->
                    val s = starts.lastOrNull { it <= l.day }; val cd = if (s != null) (l.day - s + 1).toInt() else 0
                    Item("Day $cd · " + dayText(l.day), listOfNotNull(l.flow.takeIf { it != "none" }, if (l.pain >= 0) "pain ${l.pain}" else null, l.mucus.ifEmpty { null }, l.mood.ifEmpty { null }).joinToString(", "), plain = true, raw = true)
                }
            }
        }
    }
    fun edits(list: List<String>) = Ui.sheet { close -> SheetBody("Edit history", close) { Group { list.asReversed().forEach { Item(it, plain = true, raw = true) } }; Foot("Edits are never silent. Every change is listed here.") } }

    fun settings(pid: Int) = Ui.sheet { close ->
        val pc = CycleStore.data?.of(pid) ?: run { close(); return@sheet }; val p = AppStore.state.prefs; val person = AppStore.state.person(pid)
        SheetBody("Settings and privacy", close) {
            SectionTitle("Things that can change a cycle"); Group { CTX_IDS.filter { it.first in Clinic.cfg.list("cycle.suppress_contexts") }.forEach { (id, bit) -> Toggle(CTX_LABEL[id] ?: id, null, pc.ctx and bit != 0) { v -> CycleStore.updatePerson(pid) { q -> PersonCycle(q.logs, if (v) q.ctx or bit else q.ctx and bit.inv(), q.goal, q.preg, q.edits, q.lastClock, q.postnatalDone, q.sexLogging) }; CycleFlow.refreshReminders(pid, Civil.today()) } } }
            Foot("In these situations ovulation and fertile-window estimates are paused. You can keep logging.")
            SectionTitle("Goal"); Seg(listOf("None", "Trying to conceive"), if (pc.goal == "conceive") 1 else 0, { v -> CycleStore.updatePerson(pid) { q -> PersonCycle(q.logs, q.ctx, if (v == 1) "conceive" else "none", q.preg, q.edits, q.lastClock, q.postnatalDone, q.sexLogging) }; CycleFlow.refreshReminders(pid, Civil.today()) })
            Foot("A fertile-window reminder is only sent if you choose this goal.")
            Spacer(Modifier.height(8.dp)); Group { Toggle("Log sexual activity", "Private. Off by default", pc.sexLogging) { v -> CycleStore.updatePerson(pid) { q -> PersonCycle(q.logs, q.ctx, q.goal, q.preg, q.edits, q.lastClock, q.postnatalDone, v) } } }
            SectionTitle("Privacy")
            Group {
                Toggle("Discreet mode", "Neutral name “Calendar”, neutral reminder text and no sensitive words on the lock screen or in previews", p.discreet) { v -> Actions.prefs { it.copy(discreet = v) }; Platform.setDiscreetLauncher(v) }
                Toggle("Share with health worker view", "Only the due date, next antenatal visit, danger signs and the clinic risk marker. Off by default", person.shareCycle) { v -> Actions.updatePerson(person.copy(shareCycle = v)) }
            }
            Foot("Cycle and pregnancy data stays on this phone in its own encrypted file, outside any automatic backup. Discreet mode is described in the app store listing.")
            Spacer(Modifier.height(10.dp)); Btn("Delete all cycle and pregnancy data", { Sheets.confirm("This removes every cycle and pregnancy record and its reminders from this phone. It cannot be undone.", "Delete") { CycleStore.deleteAll(); CycleReminders.cancelAll(Platform.act); CycleFlow.purge(); Ui.say("Deleted") } }, kind = "plain", color = T.bad)
        }
    }
}

/** What a health worker may see: only people who agreed, and only these four things. Needs the PIN. */
fun chwCycleSummary(): List<String> {
    val d = CycleStore.data ?: return emptyList(); val cfg = Clinic.cfg; val today = Civil.today(); val out = ArrayList<String>()
    for (p in AppStore.state.people.filter { it.shareCycle }) {
        val g = d.of(p.id).preg ?: continue; if (g.endedDay != null) continue
        val r = Preg.calc(PregIn(today, g.lmp, g.scanDay, g.scanGa), cfg); if (!r.valid) continue
        out.add(p.name + ": due " + dayText(r.due) + (if (r.nextAncWeek > 0) ", next visit about " + dayText(r.nextAncDay) else "") + (if (g.danger.isNotEmpty()) ", danger sign recorded" else "") + (if (g.highRisk) ", high risk per clinic" else ""))
    }
    return out
}
