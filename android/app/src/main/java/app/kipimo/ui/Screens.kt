package app.kipimo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kipimo.core.*
import app.kipimo.data.Actions
import app.kipimo.data.AppStore
import app.kipimo.data.CycleStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val D: AppData get() = AppStore.state

@Composable
fun ReadingRow(r: Reading, withName: Boolean) {
    val c = Tools.get(r.tool) ?: return
    val d = D
    Item(c.name, (if (withName) d.person(r.pid).name + " · " else "") + whenStr(r.ts) + (if (r.rev) " · Reviewed" else ""), tile = c.icon to Color(c.color), raw = false, onClick = { Sheets.reading(r.id) }, right = {
        Column(horizontalAlignment = Alignment.End) {
            Row(verticalAlignment = Alignment.Bottom) { Txt(r.big, 17.sp, FontWeight.Medium, raw = true); Spacer(Modifier.width(4.dp)); Txt(r.unit, 13.sp, color = T.fg2) }
            val st = Integrity.status(r)
            if (r.tool == "pd" && r.lvl != "fail" && st == "failed") Chip("bad", "Edited or damaged. Not counted") else if (r.tool == "pd" && r.lvl != "fail" && st == "unverified") Chip("warn", "Unverified") else if (r.tool == "pd" && (r.meta["source"] ?: r.src) == "demo") Chip("info", "Demo signal") else Chip(r.lvl, r.lab)
        }
    })
}

@Composable
fun PeopleChips() {
    val d = D
    if (!d.multi) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        d.people.forEach { p ->
            val on = p.id == d.cur
            Row(Modifier.clip(CircleShape).background(if (on) T.tint else T.surface).tap { Actions.setCur(p.id) }.padding(start = 5.dp, end = 12.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(p, 24.dp); Spacer(Modifier.width(7.dp)); Txt(p.name, 14.sp, FontWeight.Medium, if (on) Color.White else T.fg, raw = true, maxLines = 1)
            }
        }
    }
}

// ------------------------------------------------------------------------ Today
@Composable
fun TodayScreen() {
    val d = D; val cur = d.person(d.cur); val nd = nextDose(d); val tier = Tools.tier(d.prefs.tier)
    if (d.prefs.simple) { SimpleHome(); return }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(horizontal = 16.dp).padding(bottom = 110.dp)) {
        val date = SimpleDateFormat("EEEE d MMMM", Locale.UK).format(Date())
        Txt(date.uppercase(), 12.5.sp, FontWeight.SemiBold, T.fg2, spacing = .6.sp, raw = true, modifier = Modifier.padding(top = 10.dp))
        Txt("Today", 32.sp, FontWeight.Bold, modifier = Modifier.padding(top = 2.dp, bottom = 14.dp))
        PeopleChips()
        // Next dose card
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(T.tint).defaultMinSize(minHeight = 132.dp)) {
            EcgWatermark(Modifier.align(Alignment.BottomEnd))
            Column(Modifier.padding(18.dp)) {
                if (nd != null) {
                    Txt(tr("Next dose") + (if (d.multi) " · " + d.person(nd.m.pid).name else ""), 12.5.sp, FontWeight.SemiBold, Color.White.copy(alpha = .78f), spacing = .6.sp, raw = true)
                    Txt(nd.m.name, 22.sp, FontWeight.Bold, Color.White, Modifier.padding(top = 4.dp), raw = true)
                    Txt(fmtU(nd.d.u) + " " + tr("per dose") + " · " + nd.d.t + " · " + untilStr(nd), 15.sp, color = Color.White.copy(alpha = .9f), modifier = Modifier.padding(top = 2.dp, bottom = 14.dp), raw = true)
                    Txt("Mark as taken", 17.sp, FontWeight.SemiBold, Color.White, Modifier.clip(CircleShape).background(Color.White.copy(alpha = .22f)).tap { Actions.take(nd.key); Voice.vibrate(20) }.defaultMinSize(minHeight = 52.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 22.dp))
                } else {
                    Txt("Reminders", 12.5.sp, FontWeight.SemiBold, Color.White.copy(alpha = .78f), spacing = .6.sp)
                    Txt("All done for today", 22.sp, FontWeight.Bold, Color.White, Modifier.padding(top = 4.dp))
                    Txt("No more doses until tomorrow.", 15.sp, color = Color.White.copy(alpha = .9f), modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
        val flag = d.readings.filter { (it.lvl == "warn" || it.lvl == "bad") && System.currentTimeMillis() - it.ts < 2 * DAY_MS }.sortedByDescending { it.ts }
        if (flag.isNotEmpty()) { SectionTitle("Needs follow-up"); Group { flag.forEach { ReadingRow(it, true) } } }
        Watching()
        SectionTitle(tr("Quick triage for") + " " + cur.name)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (id in listOf("crt", "rr")) {
                val c = Tools.get(id)!!
                Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(T.surface).tap { MeasureFlow.open(id) }.padding(14.dp).defaultMinSize(minHeight = 118.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile(c.icon, Color(c.color), 34.dp)
                    Txt(c.name, 16.sp, FontWeight.Bold)
                    Txt(if (id == "crt") "About 10 seconds" else "About 1 minute", 12.5.sp, color = T.fg2)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt((tr("Recent for") + " " + cur.name).uppercase(), 13.sp, color = T.fg2, spacing = .3.sp, modifier = Modifier.weight(1f).padding(start = 16.dp), raw = true)
            Txt("See all", 15.sp, color = T.tint, modifier = Modifier.tap { Ui.tab = 2 })
        }
        val mine = d.readings.filter { it.pid == d.cur }.sortedByDescending { it.ts }.take(4)
        Group { if (mine.isEmpty()) Item(tr("No readings yet for") + " " + cur.name + ". " + tr("Start with a quick triage above."), plain = true, raw = true) else mine.forEach { ReadingRow(it, false) } }
        SectionTitle("Emergency")
        Group { Item("Emergency and danger signs", "999 or 112" + (d.prefs.fac?.name?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""), tile = "warn" to T.bad, chev = true, onClick = { Sheets.emerg() }) }
        SectionTitle("This phone")
        val fb = !tier.ae
        Group { Item(tier.name + " phone", "${Tools.fps(tier, d.prefs.low)} fps · ${tier.res} · " + if (fb) "exposure fallback" else "full exposure lock", plain = true, chev = true, onClick = { Sheets.phone() }, right = { Chip(if (fb) "warn" else "ok", if (fb) "Fallback mode" else "Ready") }) }
    }
}

@Composable
fun EcgWatermark(modifier: Modifier) {
    Canvas(modifier.size(190.dp, 70.dp).offset(x = 6.dp, y = (-6).dp)) {
        val k = size.width / 190f
        val p = Path(); p.moveTo(0f, 40f * k); p.lineTo(50f * k, 40f * k); p.lineTo(58f * k, 32f * k); p.lineTo(66f * k, 40f * k); p.lineTo(80f * k, 40f * k); p.lineTo(86f * k, 14f * k)
        p.lineTo(96f * k, 66f * k); p.lineTo(104f * k, 40f * k); p.lineTo(190f * k, 40f * k)
        drawPath(p, Color.White.copy(alpha = .38f), style = Stroke(width = 2.5f * k * 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun Watching() {
    val al = computeAlerts(D)
    if (al.isEmpty()) return
    SectionTitle("Watching")
    Group {
        al.forEach { a ->
            val click: (() -> Unit)? = when (a.act) { "insights" -> ({ Sheets.insights(a.pid) }); "backup" -> ({ Sheets.backup() }); else -> null }
            Item(a.text, plain = true, raw = true, onClick = click, right = { Box(Modifier.size(10.dp).clip(CircleShape).background(T.lvl(a.lvl))) })
        }
    }
}

// ------------------------------------------------------------------------ Measure
@Composable
fun MeasureScreen() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(horizontal = 16.dp).padding(bottom = 110.dp)) {
        Txt("Measure", 32.sp, FontWeight.Bold, modifier = Modifier.padding(top = 10.dp, bottom = 14.dp))
        for ((g, label) in Tools.GROUPS) {
            SectionTitle(label)
            Group {
                Tools.ALL.filter { it.group == g }.forEach { c ->
                    Item(c.name, c.sub, tile = c.icon to Color(c.color), chev = true, onClick = { MeasureFlow.route(c.id) }, right = { Txt(c.n.toString(), 13.sp, color = T.fg3) })
                }
            }
        }
        Foot("Each tool refuses to show a number when the signal is poor. Small numbers on the right match your feature list.")
    }
}

// ------------------------------------------------------------------------ History
@Composable
fun Spark(v: List<Double>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(46.dp)) {
        if (v.size < 2) return@Canvas
        val lo = v.min(); val hi = v.max(); val span = if (hi - lo == 0.0) 1.0 else hi - lo
        val p = Path()
        v.forEachIndexed { i, y -> val x = size.width * i / (v.size - 1); val yy = size.height - 6f - (((y - lo) / span).toFloat() * (size.height - 12f)); if (i == 0) p.moveTo(x, yy) else p.lineTo(x, yy) }
        drawPath(p, color, style = Stroke(width = 2.4f * density, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val ly = size.height - 6f - (((v.last() - lo) / span).toFloat() * (size.height - 12f))
        drawCircle(color, 4f * density, Offset(size.width, ly))
    }
}

@Composable
fun HistoryScreen() {
    val d = D; val p = d.prefs
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(horizontal = 16.dp).padding(bottom = 110.dp)) {
        Txt("History", 32.sp, FontWeight.Bold, modifier = Modifier.padding(top = 10.dp, bottom = 10.dp))
        PeopleChips()
        Seg(listOf("List", "Trends"), if (p.hv == "trends") 1 else 0, { Actions.prefs { x -> x.copy(hv = if (it == 1) "trends" else "list") } })
        Spacer(Modifier.height(8.dp))
        val mine = d.readings.filter { it.pid == d.cur }.sortedByDescending { it.ts }
        if (p.hv == "trends") {
            Seg(listOf("7 days", "30 days"), if (p.tw == 7) 0 else 1, { Actions.prefs { x -> x.copy(tw = if (it == 0) 7 else 30) } })
            val since = System.currentTimeMillis() - p.tw * DAY_MS
            val tools = Tools.ALL.filter { it.id != "mozzie" && it.id != "pupil" && it.id != "cycle" && it.id != "preg" }
            var any = false
            tools.forEach { c ->
                val rs = mine.filter { it.tool == c.id && it.lvl != "fail" && it.ts >= since && it.big.toDoubleOrNull() != null && Integrity.countable(it) && (it.meta["scale_source"] ?: "card") != "iris estimate" }.sortedBy { it.ts }
                if (rs.isEmpty()) return@forEach
                any = true
                val v = rs.map { it.big.toDouble() }; val tl = trendLabel(c.id, v)
                SectionTitle(c.name)
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.surface).padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Txt(rs.last().big + " " + rs.last().unit, 22.sp, FontWeight.Bold, raw = true, modifier = Modifier.weight(1f)); Chip(tl.cls.ifEmpty { "info" }, tl.label)
                    }
                    Spark(v, Color(c.color), Modifier.padding(vertical = 8.dp))
                    Txt("${rs.size} readings · lowest ${trimNum(v.min())} · highest ${trimNum(v.max())} ${rs.last().unit}", 13.sp, color = T.fg2, raw = true)
                }
            }
            if (!any) Foot("No readings in this period yet. Trends appear after a few measurements.")
        } else {
            if (mine.isEmpty()) { Group { Item("No readings yet for ${d.person(d.cur).name}", plain = true, raw = true) } }
            var last = -1L
            mine.forEach { r ->
                val ds = dayStart(r.ts)
                if (ds != last) { last = ds; SectionTitle(dayLabel(r.ts)) }
                Group { ReadingRow(r, false) }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}
fun trimNum(v: Double): String = if (v == Math.floor(v)) v.toInt().toString() else String.format(Locale.US, "%.1f", v)

// ------------------------------------------------------------------------ Reminders
@Composable
fun MedsScreen() {
    val d = D; val ex = if (d.multi) d.meds else d.meds.filter { it.pid == d.cur }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(horizontal = 16.dp).padding(bottom = 110.dp)) {
        Txt("Reminders", 32.sp, FontWeight.Bold, modifier = Modifier.padding(top = 10.dp, bottom = 14.dp))
        PeopleChips()
        val st = adhStats(d, 7, if (d.multi) d.cur else null)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.surface).padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Txt("Last 7 days", 13.sp, color = T.fg2); Txt(st.pct?.let { "$it%" } ?: "–", 28.sp, FontWeight.Bold, raw = true) }
                Txt("Insights", 15.sp, color = T.tint, modifier = Modifier.tap { Sheets.insights(d.cur) })
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
                st.perDay.forEachIndexed { i, x ->
                    val frac = if (x[0] > 0) x[1].toFloat() / x[0] else 0f
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(4.dp)).background(T.surface2), contentAlignment = Alignment.BottomCenter) { if (x[0] > 0) Box(Modifier.fillMaxWidth().fillMaxHeight(frac.coerceAtLeast(.06f)).background(if (frac >= .99f) T.ok else if (frac >= .5f) T.warn else T.bad)) }
                        Txt(Lists.WD[java.util.Calendar.getInstance().also { it.timeInMillis = st.dayTs[i] }.get(java.util.Calendar.DAY_OF_WEEK) - 1].take(1), 11.sp, color = T.fg2, modifier = Modifier.padding(top = 3.dp), raw = true)
                    }
                }
            }
        }
        SectionTitle("Today")
        val items = todayDoses(d).filter { d.multi || d.person(it.m.pid).id == d.cur }
        Group {
            if (items.isEmpty()) Item("No medicines set up yet.", plain = true)
            items.forEach { x ->
                val s = doseStat(d, x)
                Item(x.m.name + (if (d.multi) " · " + d.person(x.m.pid).name else ""), "${fmtU(x.d.u)} per dose · ${x.d.t}", plain = true, raw = true, onClick = { Actions.take(x.key, s != "taken") }, right = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (s == "missed") Chip("bad", "Missed") else if (s == "due") Chip("warn", "Due now") else if (s == "up") Chip("info", "Upcoming")
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.size(26.dp).clip(CircleShape).background(if (s == "taken") T.ok else T.surface2), contentAlignment = Alignment.Center) { if (s == "taken") Ico("check", 16.dp, Color.White, stroke = 2.6f) }
                    }
                })
            }
        }
        SectionTitle("Prescriptions")
        Group {
            ex.forEach { m -> Item(m.name, (if (d.multi) d.person(m.pid).name + " · " else "") + m.rx.ifEmpty { "${m.doses.size} a day" } + " · day ${minOf(medDay(m), m.days)} of ${m.days}", plain = true, raw = true, chev = true, onClick = { Sheets.med(m.id) }) }
            Item("Add a prescription", tile = "plus" to T.tint, onClick = { Sheets.addMed() })
        }
        Foot("Reminders are local notifications set on this phone and keep working with no signal. They are reminders only and not medical advice.")
        Item2Bg()
    }
}
@Composable private fun Item2Bg() { Group { Item("Reminders in the background", "Make sure alarms can fire when the phone is idle", plain = true, chev = true, onClick = { Sheets.background() }) } }

// ------------------------------------------------------------------------ Settings
@Composable
fun SettingsScreen() {
    val d = D; val p = d.prefs; val f = p.fac
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(horizontal = 16.dp).padding(bottom = 110.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt("Settings", 32.sp, FontWeight.Bold, modifier = Modifier.weight(1f))
            Box(Modifier.size(44.dp).clip(CircleShape).tap { About.open() }, contentAlignment = Alignment.Center) { Ico("info", 26.dp, T.tint) }   // About, top right
        }
        Group { Item("People", d.people.joinToString(", ") { it.name }, tile = "person" to T.info, chev = true, raw = true, onClick = { Sheets.people() }) }
        SectionTitle("Emergency and care")
        Group {
            Item("Emergency and danger signs", "999 or 112, when not to wait", tile = "warn" to T.bad, chev = true, onClick = { Sheets.emerg() })
            Item("My health facility", if (f != null && (f.name.isNotEmpty() || f.phone.isNotEmpty())) f.name + (if (f.phone.isNotEmpty()) " · " + f.phone else "") else "Add the clinic you use. Works offline", tile = "pin" to T.ok, chev = true, raw = f != null, onClick = { Sheets.facility() })
        }
        SectionTitle("Preferences")
        Group {
            Item("Simple mode", "Big pictures, few buttons, everything spoken aloud", plain = true, right = { Sw(p.simple) { v -> Actions.prefs { x -> x.copy(simple = v, voice = if (v) true else x.voice, big = if (v) true else x.big, size = if (v) "l" else x.size) }; Ui.tab = 0 } })
            Item("Language", Langs.nameOf(p.lang), plain = true, chev = true, raw = false, onClick = { Sheets.language() })
            Item("Text size", plain = true, right = { Seg(listOf("Normal", "Large"), if (p.size == "l") 1 else 0, { Actions.prefs { x -> x.copy(size = if (it == 1) "l" else "m") } }, Modifier.width(170.dp)) })
            Item("Colour and font", if (p.accent in 0..359) "Custom colour" else "Default colour", plain = true, chev = true, onClick = { LockSheets.appearance() })
            Item("Appearance", plain = true, right = { Seg(listOf("Auto", "Light", "Dark"), listOf("system", "light", "dark").indexOf(p.theme), { Actions.prefs { x -> x.copy(theme = listOf("system", "light", "dark")[it]) } }, Modifier.width(200.dp)) })
            Toggle("High contrast", "Stronger text and borders", p.hc) { v -> Actions.prefs { it.copy(hc = v) } }
            Toggle("Spoken prompts", "Read test steps and results aloud", p.voice) { v -> Actions.prefs { it.copy(voice = v) } }
            Toggle("Sound cues", "A tone at key moments", p.snd) { v -> Actions.prefs { it.copy(snd = v) } }
            Toggle("Vibration", "Haptic taps and reminders", p.vib) { v -> Actions.prefs { it.copy(vib = v) } }
            Toggle("Trend alerts", "Show what to watch on Today", p.alerts) { v -> Actions.prefs { it.copy(alerts = v) } }
            Toggle("Caregiver check-ins", "Suggest a message after missed doses", p.coach) { v -> Actions.prefs { it.copy(coach = v) } }
            Toggle("Practice mode", "Runs the whole flow with every check and saves nothing", p.practice) { v -> Actions.prefs { it.copy(practice = v) } }
            Toggle("Quick test (rehearsal)", "Shorter windows, no verdict. For practice only", p.fast) { v -> Actions.prefs { it.copy(fast = v) } }
        }
        SectionTitle("Research")
        Group {
            Toggle("Study mode", "Record a reference value beside each result", p.study) { v -> Actions.prefs { it.copy(study = v) }; if (v && d.people.any { !it.cons }) Sheets.consent() }
            Item("Study log and agreement", "Bias, limits of agreement, error by phone tier", plain = true, chev = true, onClick = { Sheets.study() })
        }
        SectionTitle("Who uses this phone")
        Group {
            Seg(listOf("Family", "Health worker"), if (p.mode == "chw") 1 else 0, { v -> val want = if (v == 1) "chw" else "family"; if (p.pin != null && p.mode != want) Sheets.pinCheck { Actions.prefs { x -> x.copy(mode = want) } } else Actions.prefs { x -> x.copy(mode = want) } }, Modifier.padding(14.dp))
            Item("App lock", if (p.lock) (if (p.bio) "On. Fingerprint or face, PIN as backup" else "On. PIN and recovery word") else "Off. Protect the app with a fingerprint, face or PIN", tile = "lock" to T.info, plain = false, chev = true, onClick = { LockSheets.open() })
            Item("Lock with PIN", if (p.pin != null) "On. Needed to change mode" else "Off", plain = true, chev = true, onClick = { Sheets.pin() })
            if (p.mode == "chw") Item("Antenatal visits (people who agreed)", "Needs the PIN", plain = true, chev = true, onClick = { if (p.pin == null) Ui.say("Set a PIN first") else CycleFlow.unlockSheet { val l = chwCycleSummary(); Ui.sheet { close -> SheetBody("Antenatal visits", close) { Group { if (l.isEmpty()) Item("No one has agreed to share, or no active pregnancies.", plain = true) else l.forEach { Item(it, plain = true, raw = true) } }; Foot("Only people who agreed are listed, with these details only."); }; CycleStore.lock() } } })
            if (p.mode == "chw") Item("Export today’s visits (CSV)", d.readings.count { dayStart(it.ts) == dayStart(System.currentTimeMillis()) }.toString() + " readings today", plain = true, chev = true, onClick = { Sheets.exportVisits() })
        }
        SectionTitle("Your data")
        Group {
            Item("Sync between phones", if (p.syncOn) "On · " + p.syncHandle else "Off. End-to-end encrypted, you choose the passphrase", tile = "sync" to T.info, chev = true, raw = false, onClick = { Sheets.sync() })
            Item("Export and backup", "Encrypted file, CSV, or a clinician summary", tile = "down" to T.ok, chev = true, onClick = { Sheets.backup() })
            Item("Send or receive a person", "Move one person to another phone", tile = "share" to T.info, chev = true, onClick = { Sheets.transfer() })
            Item("Privacy", "What is stored and what never leaves this phone", tile = "lock" to GREY, chev = true, onClick = { Sheets.privacy() })
        }
        SectionTitle("About")
        Group {
            Item("Phone check", "What this phone can measure", plain = true, chev = true, onClick = { Sheets.phone() })
            Item("Why these numbers", "Cut-offs and references", plain = true, chev = true, onClick = { Sheets.refs() })
            Item("About & support", "Version ${app.kipimo.BuildConfig.VERSION_NAME}. Contact the developer", plain = true, chev = true, onClick = { About.open() })
            Item("About Kipimo", "What it is and what it is not", plain = true, chev = true, onClick = { Sheets.about() })
        }
        Spacer(Modifier.height(18.dp))
        Group { Item("Delete everything on this phone", plain = true, titleColor = T.bad, onClick = { Sheets.eraseAll() }) }
    }
}

@Suppress("unused") private fun unusedA(a: TextAlign) = a
