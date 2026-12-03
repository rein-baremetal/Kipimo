package app.kipimo.ui

import android.Manifest
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kipimo.core.*
import app.kipimo.data.Actions
import app.kipimo.data.AppStore
import app.kipimo.data.Codec
import app.kipimo.data.CycleStore
import app.kipimo.data.Crypt
import app.kipimo.net.Sync
import app.kipimo.notify.Reminders
import app.kipimo.sensors.Probes

private val D: AppData get() = AppStore.state
private val main = android.os.Handler(android.os.Looper.getMainLooper())
private fun <R> bg(work: () -> R, done: (R) -> Unit) { Thread { val r = work(); main.post { done(r) } }.start() }

object Sheets {
    // ------------------------------------------------------------ reading detail
    fun reading(id: Int) = Ui.sheet { close ->
        val r = AppStore.state.readings.firstOrNull { it.id == id }
        if (r == null) { close(); return@sheet }
        val d = AppStore.state; val c = Tools.get(r.tool)!!; val a = Tools.adviceOf(r); val p = d.person(r.pid)
        var note by remember { mutableStateOf(r.note) }
        SheetBody(c.name, close) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.surface).padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(p.name + " · " + whenStr(r.ts), 13.sp, color = T.fg2, raw = true)
                Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(vertical = 6.dp)) { Txt(r.big, 54.sp, FontWeight.Bold, T.lvl(r.lvl), raw = true); Spacer(Modifier.width(6.dp)); Txt(r.unit, 20.sp, color = T.fg2, modifier = Modifier.padding(bottom = 8.dp)) }
                Chip(r.lvl, r.lab)
            }
            Spacer(Modifier.height(12.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.mix(T.lvl(r.lvl), .1f)).padding(14.dp)) {
                Txt(a.t ?: "", 16.sp, FontWeight.SemiBold); Txt(a.b ?: "", 15.sp, modifier = Modifier.padding(top = 4.dp), lineHeight = 21.sp)
            }
            Foot(Tools.KB)
            if (r.rows.isNotEmpty() || r.q != null) Group {
                r.q?.let { Item("Signal quality", plain = true, right = { Val("$it%") }) }
                r.rows.forEach { (k, v) -> Item(k, plain = true, raw = true, right = { Txt(v, 15.sp, color = T.fg2, raw = true, align = TextAlign.End, modifier = Modifier.widthIn(max = 200.dp)) }) }
                r.refv?.let { Item("Reference value", plain = true, right = { Val(trimNum(it) + " " + r.unit) }) }
            }
            if (r.sym.isNotEmpty()) { SectionTitle("Symptoms"); Group { Item(r.sym.joinToString(", "), plain = true) } }
            SectionTitle("Note"); Group { Fld(note, { note = it }, "Add a short note", max = 80) }
            Spacer(Modifier.height(14.dp))
            Btn("Save note", { Actions.setNote(r.id, note); Ui.say("Saved") }, kind = "soft")
            Spacer(Modifier.height(8.dp))
            Btn("Clinician summary", { close(); summary(r.id) }, kind = "soft")
            Spacer(Modifier.height(8.dp))
            Btn("Referral note", { close(); referral(r.pid) }, kind = "soft")
            if (d.prefs.mode == "chw") { Spacer(Modifier.height(8.dp)); Btn(if (r.rev) "Reviewed" else "Mark as reviewed", { Actions.markReviewed(r.id); Ui.say("Marked reviewed") }, kind = "soft", enabled = !r.rev) }
            Spacer(Modifier.height(8.dp))
            Btn("Why this cut-off", { close(); refs(r.tool) }, kind = "plain")
            Btn("Delete reading", { Actions.deleteReading(r.id); close() }, kind = "plain", color = T.bad)
            if (r.tool == "pd") Txt(Disc.line("pd", d.prefs.lang), 13.sp, FontWeight.Medium, T.fg, Modifier.fillMaxWidth().padding(top = 12.dp), raw = true)
        }
    }

    fun summary(id: Int) = Ui.sheet { close ->
        val r = AppStore.state.readings.firstOrNull { it.id == id } ?: run { close(); return@sheet }
        val lines = Tools.sumLines(AppStore.state, r)
        SheetBody("Clinician summary", close) {
            Group { lines.forEachIndexed { i, l -> Item(l, plain = true, raw = true, titleColor = if (i == 0) T.fg else T.fg) } }
            Spacer(Modifier.height(14.dp))
            Btn("Share as text", { Platform.shareText(lines.joinToString("\n")) })
            Foot("Shared by the system share sheet. Nothing is sent by Kipimo.")
        }
    }

    /** One-page note for the clinic a person is being sent to. Shared by the person themselves; Kipimo sends nothing. */
    fun referral(pid: Int) = Ui.sheet { close ->
        val d = AppStore.state
        var reason by remember { mutableStateOf("") }; var by by remember { mutableStateOf("") }
        val lines = Referral.build(d, pid, Referral.Opts(reason, by), { trNow(it) })
        val whole = lines.joinToString("\n")
        SheetBody("Referral note", close) {
            Group {
                Field("Reason for referral", reason, { reason = it }, "For example: fast breathing for 2 days", max = 120)
                Field("Prepared by", by, { by = it }, "Name or role (optional)", max = 60)
            }
            SectionTitle("Preview")
            Group { lines.filter { it.isNotEmpty() }.forEach { Item(it, plain = true, raw = true) } }
            Spacer(Modifier.height(14.dp))
            Btn("Share note", { Platform.shareText(whole, "Kipimo referral note") })
            Spacer(Modifier.height(8.dp))
            Btn("Copy", { Platform.copy(whole); Ui.say("Copied") }, kind = "soft")
            Foot("You choose who gets this. Nothing is sent by Kipimo. Cycle and pregnancy data are never included.")
        }
    }

    // ------------------------------------------------------------ people
    fun people() = Ui.sheet { close ->
        SheetBody("People", close) {
            val d = AppStore.state
            Group {
                d.people.forEach { p -> Item(p.name, Lists.GP[p.g] + (if (p.tmp) " · Visit" else ""), raw = true, chev = true, onClick = { person(p.id) }, right = { Avatar(p, 34.dp) }) }
                Item("Add a person", tile = "plus" to T.tint, onClick = { person(null) })
            }
            Foot("Each person has their own readings and prescriptions. Nothing is shared between people.")
        }
    }

    fun person(id: Int?) = Ui.sheet { close ->
        val d = AppStore.state; val ex = id?.let { i -> d.people.firstOrNull { it.id == i } }
        var name by remember { mutableStateOf(ex?.name ?: "") }; var g by remember { mutableStateOf(ex?.g ?: 3) }; var s by remember { mutableStateOf(ex?.s ?: 0) }
        var cons by remember { mutableStateOf(ex?.cons ?: false) }; var tmp by remember { mutableStateOf(ex?.tmp ?: false) }
        var cgn by remember { mutableStateOf(ex?.cgName ?: "") }; var cgp by remember { mutableStateOf(ex?.cgPhone ?: "") }
        SheetBody(if (ex == null) "New person" else "Edit person", close, "Save", {
            if (name.isBlank()) Ui.say("Enter a name") else {
                if (ex == null) { val nid = Actions.addPerson(name, g, s, cons, tmp); Actions.updatePerson(AppStore.state.person(nid).copy(cgName = cgn, cgPhone = cgp)) }
                else Actions.updatePerson(ex.copy(name = name, g = g, s = s, cons = cons, tmp = tmp, cgName = cgn, cgPhone = cgp))
                close()
            }
        }) {
            Group { Field("Name", name, { name = it }, "Name or code", max = 30) }
            SectionTitle("Age group"); Seg(Lists.GS, g, { g = it }, raw = false)
            SectionTitle("Skin tone (Fitzpatrick)"); Seg(listOf("Not set", "I", "II", "III", "IV", "V", "VI"), s, { s = it }, raw = true)
            Foot("Optional. Skin tone can change how well the camera reads a fingertip, so it is recorded with study results only.")
            Group { Toggle("Consents to research", "Needed before study mode records this person", cons) { cons = it }; if (d.prefs.mode == "chw") Toggle("Temporary visit", "A one-off patient seen today", tmp) { tmp = it } }
            SectionTitle("Caregiver"); Group { Field("Name", cgn, { cgn = it }, "Who to message", max = 30); Field("Phone", cgp, { cgp = it }, "+254…", KeyboardType.Phone, max = 20) }
            Foot("Used only to pre-fill a text message after missed doses. It is sent from your own SMS app.")
            if (ex != null && d.people.size > 1) { Spacer(Modifier.height(12.dp)); Btn("Delete ${ex.name}", { Sheets.confirm("Delete ${ex.name} and all their readings and prescriptions?", "Delete") { Actions.deletePerson(ex.id); close() } }, kind = "plain", color = T.bad) }
        }
    }

    fun confirm(text: String, action: String, onYes: () -> Unit) = Ui.sheet { close ->
        SheetBody("Are you sure?", close) {
            Txt(text, 16.sp, modifier = Modifier.padding(vertical = 12.dp), lineHeight = 22.sp)
            Btn(action, { onYes(); close() }, color = T.bad); Spacer(Modifier.height(8.dp)); Btn("Cancel", close, kind = "soft")
        }
    }

    // ------------------------------------------------------------ emergency, facility
    fun language() = Ui.sheet { close ->
        val cur = AppStore.state.prefs.lang
        SheetBody("Language", close) {
            Group {
                Langs.all.forEach { l ->
                    Item(l.name, if (l.code == "en") "Default" else null, plain = true, raw = true,
                        right = { if (l.code == cur) Ico("check", 18.dp, T.ok, stroke = 2.6f) },
                        onClick = { Actions.prefs { x -> x.copy(lang = l.code) }; close() })
                }
            }
            Foot("English is the default. Other languages are first drafts and are being reviewed. Any text that is not translated yet stays in English.")
        }
    }

    fun emerg() = Ui.sheet { close ->
        val f = AppStore.state.prefs.fac
        SheetBody("Emergency", close) {
            Group { Item("Call 999 or 112 now if:", plain = true, titleColor = T.bad) }
            Spacer(Modifier.height(6.dp))
            Group {
                listOf("Not breathing, or struggling to breathe", "Fits or convulsions", "Cannot be woken, or very floppy", "Heavy bleeding that will not stop", "Chest pain, or sudden weakness or confusion", "A baby under 2 months with fever or not feeding").forEach { Item(it, plain = true) }
            }
            Spacer(Modifier.height(14.dp))
            Btn("Call 999", { Platform.dial("999") }, color = T.bad); Spacer(Modifier.height(8.dp)); Btn("Call 112", { Platform.dial("112") }, color = T.bad, kind = "soft")
            if (f != null && f.phone.isNotEmpty()) { Spacer(Modifier.height(8.dp)); Btn("Call " + f.name.ifEmpty { f.phone }, { Platform.dial(f.phone) }, kind = "soft", color = T.ok) }
            Foot("Kipimo cannot call for you and works without signal. Dialling needs network coverage.")
        }
    }

    fun facility() = Ui.sheet { close ->
        val f = AppStore.state.prefs.fac
        var n by remember { mutableStateOf(f?.name ?: "") }; var ph by remember { mutableStateOf(f?.phone ?: "") }
        SheetBody("My health facility", close, "Save", { Actions.prefs { it.copy(fac = if (n.isBlank() && ph.isBlank()) null else Facility(n.trim(), ph.trim())) }; close() }) {
            Group { Field("Name", n, { n = it }, "Clinic or hospital", max = 80); Field("Phone", ph, { ph = it }, "+254…", KeyboardType.Phone, max = 30) }
            Foot("Shown on summaries and in the emergency sheet. Stored on this phone only.")
        }
    }

    // ------------------------------------------------------------ phone check
    fun phone() = Ui.sheet { close ->
        val d = AppStore.state; val p = d.prefs; val pr = p.probe; val tier = Tools.tier(p.tier)
        var busy by remember { mutableStateOf(false) }
        SheetBody("Phone check", close) {
            Group {
                Item(tier.name + " phone", tier.ex, plain = true, right = { Chip(if (tier.ae) "ok" else "warn", if (tier.ae) "Full" else "Fallback") })
                Item("Tier was", if (pr != null) "Measured on this phone" else "Not measured yet. Using the default", plain = true)
            }
            if (pr != null) {
                SectionTitle("Capabilities")
                Group {
                    Item("Camera", plain = true, right = { Chip(if (pr.camOk) "ok" else "bad", if (pr.camOk) "${pr.fps.toInt()} fps · ${pr.w}×${pr.h}" else "Not available") })
                    Item("Torch", plain = true, right = { Chip(if (pr.torch) "ok" else "bad", if (pr.torch) "Yes" else "No") })
                    Item("Exposure lock", plain = true, right = { Chip(if (pr.ae) "ok" else "warn", if (pr.ae) "Yes" else "No") })
                    Item("White balance lock", plain = true, right = { Chip(if (pr.awb) "ok" else "warn", if (pr.awb) "Yes" else "No") })
                    Item("Motion sensor", plain = true, right = { Chip(if (pr.accelOk) "ok" else "bad", if (pr.accelOk) "${pr.accelHz} Hz" + (if (pr.gyro) " + gyro" else "") else "No") })
                    Item("Microphone", plain = true, right = { Chip(if (pr.micOk) "ok" else "bad", if (pr.micOk) "${pr.floorDb} dBFS room" else "No") })
                }
                if (pr.err.isNotEmpty()) Foot(pr.err)
            }
            Spacer(Modifier.height(14.dp))
            Btn(if (busy) "Checking…" else "Check this phone now", {
                if (!busy) {
                    val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                    Platform.requestPerms(need) {
                        busy = true
                        Probes.run(Platform.act) { res -> busy = false; Actions.prefs { x -> x.copy(probe = res, tier = res.tier) }; Ui.say("Phone check done") }
                    }
                }
            }, enabled = !busy)
            Foot("Takes about 4 seconds. Kipimo opens the camera, motion sensors and microphone briefly and measures what they really deliver. Nothing is recorded.")
            SectionTitle("Battery and heat")
            Group { Toggle("Low-heat mode", if (p.low) "15 fps, torch on half the time" else "Full rate, torch always on", p.low) { v -> Actions.prefs { it.copy(low = v) } } }
            SectionTitle("Data on this phone")
            Group { Item("${d.people.size} ${if (d.people.size == 1) "person" else "people"}, ${d.readings.size} readings, ${d.meds.size} prescriptions", plain = true, raw = true) }
        }
    }

    // ------------------------------------------------------------ research
    fun consent() = Ui.sheet { close ->
        SheetBody("Research consent", close) {
            Txt("Study mode records a reference value (for example a stopwatch time) beside each result, so we can measure how close the phone is.", 16.sp, lineHeight = 22.sp, modifier = Modifier.padding(vertical = 8.dp))
            Group {
                listOf("Only people who agree should be recorded", "No names are used in exports. People appear as P1, P2…", "Skin tone and phone tier are recorded to check fairness", "Nothing is uploaded unless you turn on Study upload", "You can turn this off at any time").forEach { Item(it, plain = true) }
            }
            Spacer(Modifier.height(14.dp))
            Btn("Everyone here agrees", { AppStore.update { d -> d.copy(people = d.people.map { it.copy(cons = true) }) }; close() }); Spacer(Modifier.height(8.dp))
            Btn("Keep study mode off", { Actions.prefs { it.copy(study = false) }; close() }, kind = "soft")
        }
    }

    fun study() = Ui.sheet { close ->
        val d = AppStore.state; val p = d.prefs
        var msg by remember { mutableStateOf("") }
        SheetBody("Study log", close) {
            val withRef = d.readings.filter { it.refv != null && it.lvl != "fail" && it.big.toDoubleOrNull() != null }
            if (withRef.isEmpty()) Foot("No pairs yet. Turn on Study mode, then enter a reference value after each test.")
            Tools.REF.forEach { (tool, meta) ->
                val rs = withRef.filter { it.tool == tool }
                if (rs.isEmpty() || !meta.third) return@forEach
                val ag = agreement(rs.map { it.big.toDouble() to it.refv!! })
                SectionTitle(Tools.get(tool)!!.name)
                Group {
                    Item("Pairs", plain = true, right = { Val(ag.n.toString()) }); Item("Bias (app − reference)", plain = true, right = { Val(String.format("%+.2f ${meta.second}", ag.bias)) })
                    Item("95% limits of agreement", plain = true, right = { Val(String.format("%.2f to %.2f", ag.lo, ag.hi)) }); Item("Mean absolute error", plain = true, right = { Val(String.format("%.2f ${meta.second}", ag.mae)) })
                }
                Tools.TIERS.forEach { t ->
                    val g = rs.filter { it.tier == t.key }; if (g.size >= 3) { val a2 = agreement(g.map { it.big.toDouble() to it.refv!! }); Foot("${t.name} phones: ${a2.n} pairs, bias ${String.format("%+.2f", a2.bias)}, error ${String.format("%.2f", a2.mae)}") }
                }
            }
            Spacer(Modifier.height(10.dp))
            Btn("Export CSV (names hidden)", { Platform.saveFile("kipimo-study.csv", csvText(d) { it.refv != null }.toByteArray()) }, kind = "soft")
            if (p.syncOn) {
                Spacer(Modifier.height(8.dp))
                Btn("Upload pairs to the study server", { bg({ Sync(Platform.act).uploadStudy(AppStore.state) }) { msg = it; Ui.say(it) } }, kind = "soft")
                Foot("Sends only the test, phone tier, signal quality, skin tone, app value and reference value. No name, no account, no time of day.")
            }
            if (msg.isNotEmpty()) Foot(msg)
        }
    }

    // ------------------------------------------------------------ PIN
    fun pin() = Ui.sheet { close ->
        val has = AppStore.state.prefs.pin != null
        var a by remember { mutableStateOf("") }; var b by remember { mutableStateOf("") }; var cur by remember { mutableStateOf("") }
        SheetBody("Lock with PIN", close) {
            if (has) Group { Field("Current PIN", cur, { cur = it.filter(Char::isDigit) }, "••••", KeyboardType.NumberPassword, true, 6) }
            Spacer(Modifier.height(8.dp))
            Group { Field("New PIN", a, { a = it.filter(Char::isDigit) }, "4 to 6 digits", KeyboardType.NumberPassword, true, 6); Field("Repeat", b, { b = it.filter(Char::isDigit) }, "", KeyboardType.NumberPassword, true, 6) }
            Foot("The PIN protects switching between Family and Health worker mode. It is stored as a salted hash and is not recoverable. Deleting all data removes it.")
            Spacer(Modifier.height(10.dp))
            Btn("Set PIN", {
                val st = AppStore.state.prefs.pin
                if (st != null && !Crypt.checkPin(cur, st)) Ui.say("Current PIN is wrong") else if (a.length < 4) Ui.say("Use 4 to 6 digits") else if (a != b) Ui.say("PINs do not match")
                else if (st != null && app.kipimo.data.CycleStore.exists() && !app.kipimo.data.CycleStore.rekey(cur, a)) Ui.say("The cycle data could not be re-protected with the new PIN. Nothing was changed.")
                else { Actions.prefs { it.copy(pin = Crypt.hashPin(a)) }; Ui.say("PIN set"); close() }
            })
            if (has) { Spacer(Modifier.height(8.dp)); Btn("Turn PIN off", { val st = AppStore.state.prefs.pin; if (AppStore.state.prefs.lock) Ui.say("Turn off App lock first") else if (st != null && app.kipimo.data.CycleStore.exists()) Ui.say("Delete the cycle and pregnancy data first. It is protected by this PIN.") else if (st != null && Crypt.checkPin(cur, st)) { Actions.prefs { it.copy(pin = null) }; close() } else Ui.say("Enter the current PIN") }, kind = "soft", color = T.bad) }
        }
    }

    fun pinCheck(then: () -> Unit) = Ui.sheet { close ->
        var v by remember { mutableStateOf("") }
        SheetBody("Enter PIN", close) {
            Group { Field("PIN", v, { v = it.filter(Char::isDigit) }, "••••", KeyboardType.NumberPassword, true, 6) }
            Spacer(Modifier.height(12.dp))
            Btn("Unlock", { val st = AppStore.state.prefs.pin; if (st != null && Crypt.checkPin(v, st)) { close(); then() } else { Ui.say("Wrong PIN"); v = "" } })
        }
    }

    fun exportVisits() { val d = AppStore.state; Platform.saveFile("kipimo-visits-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) + ".csv", csvText(d) { dayStart(it.ts) == dayStart(System.currentTimeMillis()) }.toByteArray()) }

    // ------------------------------------------------------------ sync
    fun sync() = Ui.sheet { close ->
        val p = AppStore.state.prefs
        var handle by remember { mutableStateOf(p.syncHandle) }; var pw by remember { mutableStateOf("") }; var pass by remember { mutableStateOf("") }
        var create by remember { mutableStateOf(false) }; var busy by remember { mutableStateOf(false) }; var msg by remember { mutableStateOf("") }
        SheetBody("Sync between phones", close) {
            if (!p.syncOn) {
                Txt("Keep your data on two phones, or restore it after losing one. Everything is encrypted on this phone before it leaves. The server stores unreadable blobs and cannot see names, readings or medicines.", 15.sp, color = T.fg2, lineHeight = 21.sp, modifier = Modifier.padding(vertical = 8.dp))
                Seg(listOf("Sign in", "Create account"), if (create) 1 else 0, { create = it == 1 })
                Spacer(Modifier.height(8.dp))
                Group { Field("Email or phone", handle, { handle = it.trim() }, "you@example.org", max = 120); Field("Password", pw, { pw = it }, "8 or more characters", password = true, max = 200); Field("Passphrase", pass, { pass = it }, "Encrypts your data", password = true, max = 200) }
                Foot("The passphrase never leaves this phone and cannot be recovered. If you forget it, synced data cannot be decrypted. Use the same passphrase on every phone.")
                Spacer(Modifier.height(10.dp))
                Btn(if (busy) "Working…" else if (create) "Create account and turn on sync" else "Sign in and turn on sync", {
                    if (handle.length < 3 || pw.length < 8 || pass.length < 8) Ui.say("Check the three fields. Passwords need 8+ characters") else {
                        busy = true
                        bg({ Sync(Platform.act).enable(AppStore.state, handle, pw, pass, create) }) { (np, m) ->
                            busy = false
                            if (np == null) msg = m else { Actions.prefs { np }; Ui.say("Sync is on"); close(); runSync() }
                        }
                    }
                }, enabled = !busy)
            } else {
                Group { Item("Signed in as", plain = true, raw = true, right = { Val(p.syncHandle) }); Item("Sync now", "Sends changes and brings changes from your other phones", plain = true, chev = true, onClick = { runSync() }) }
                SectionTitle("Study")
                Group { Toggle("Allow study upload", "Lets you send de-identified accuracy pairs", p.studyUpload) { v -> Actions.prefs { it.copy(studyUpload = v) } }; if (p.studyUpload) Field("Site code", p.site, { s -> Actions.prefs { it.copy(site = s.filter { c -> c.isLetterOrDigit() || c == '-' }.take(32)) } }, "e.g. KIL-01", max = 32) }
                Foot("When two phones change the same record, the server copy is kept and you are told.")
                Spacer(Modifier.height(10.dp))
                Btn("Turn sync off on this phone", { Sync(Platform.act).forget(); Actions.prefs { it.copy(syncOn = false, syncKey = "", syncRefresh = "", syncRev = 0L) }; close() }, kind = "soft")
                Spacer(Modifier.height(8.dp))
                Btn("Delete my account and server data", { deleteAccount() }, kind = "plain", color = T.bad)
            }
            if (msg.isNotEmpty()) Txt(msg, 14.sp, color = T.bad, modifier = Modifier.padding(top = 10.dp))
        }
    }

    fun runSync() {
        Ui.say("Syncing…")
        bg({ Sync(Platform.act).run(AppStore.state) }) { o -> if (o.ok) { AppStore.update { _ -> o.data }; Ui.say(o.msg) } else Ui.say(o.msg) }
    }

    private fun deleteAccount() = Ui.sheet { close ->
        var pw by remember { mutableStateOf("") }
        SheetBody("Delete account", close) {
            Txt("This permanently removes your account and every synced record from the server. Data on this phone stays.", 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(vertical = 8.dp))
            Group { Field("Password", pw, { pw = it }, "", password = true) }
            Spacer(Modifier.height(10.dp))
            Btn("Delete account", { bg({ Sync(Platform.act).deleteAccount(AppStore.state, pw) }) { r -> if (r == "ok") { Actions.prefs { it.copy(syncOn = false, syncKey = "", syncRefresh = "") }; Ui.say("Account deleted"); close() } else Ui.say(r) } }, color = T.bad)
        }
    }

    // ------------------------------------------------------------ backup and transfer
    fun backup() = Ui.sheet { close ->
        val d = AppStore.state
        var pw by remember { mutableStateOf("") }
        var withCycle by remember { mutableStateOf(true) }
        SheetBody("Export and backup", close) {
            Group { Field("Password", pw, { pw = it }, "Encrypts the file", password = true) }
            if (CycleStore.unlocked) {
                Spacer(Modifier.height(8.dp))
                Group { Toggle("Include cycle and pregnancy data", "Encrypted with the same password. Restoring it needs your PIN.", withCycle) { withCycle = it } }
            } else if (CycleStore.exists()) Foot("Cycle and pregnancy data is locked, so it is not in this backup. Open the cycle tool and enter your PIN first to include it.")
            Foot("Use at least 8 characters. Anyone with the file and password can read it, and there is no way to recover a lost password.")
            Spacer(Modifier.height(8.dp))
            Btn("Save encrypted backup", {
                if (pw.length < 8) Ui.say("Use a password of 8 or more characters") else {
                    val b = Crypt.pack(Codec.backup(d, cycle = if (withCycle) CycleStore.snapshotJson() else null), pw); Platform.saveFile("kipimo-backup.kpbackup", b); Actions.prefs { it.copy(lastBackup = System.currentTimeMillis()) }
                }
            })
            Spacer(Modifier.height(8.dp))
            Btn("Restore from a backup file", {
                if (pw.length < 8) Ui.say("Enter the backup password first") else Platform.pickFile { bytes ->
                    if (bytes == null) Ui.say("Nothing was opened") else try {
                        val imp = Codec.parseBackup(Crypt.unpack(bytes, pw))
                        confirm("Restore ${imp.people.size} people and ${imp.readings.size} readings" + (if (imp.cycle != null) ", and the cycle and pregnancy data" else "") + "? This replaces what is on this phone.", "Replace everything") {
                            CycleStore.deleteAll(); app.kipimo.notify.CycleReminders.cancelAll(Platform.act)   // old cycle data belongs to the old people ids
                            Actions.importAll(imp, true); Ui.say("Restored")
                            if (imp.cycle != null) CycleFlow.restoreCycle(imp.cycle, imp.people.map { it.id }.toSet())
                        }
                    } catch (e: Exception) { Ui.say("Wrong password, or this is not a Kipimo backup") }
                }
            }, kind = "soft")
            SectionTitle("Other exports")
            Group {
                Item("Readings as CSV", "Names are replaced by P1, P2…", plain = true, chev = true, onClick = { Platform.saveFile("kipimo-readings.csv", csvText(d).toByteArray()) })
                Item("Referral note", "One page to share with a clinic", plain = true, chev = true, onClick = { Sheets.referral(d.cur) })
                Item("Everything for one person", "Share a clinician summary", plain = true, chev = true, onClick = { Platform.shareText(weeklyText(d, d.cur)) })
            }
            if (d.prefs.lastBackup > 0) Foot("Last backup: " + whenStr(d.prefs.lastBackup))
        }
    }

    fun transfer() = Ui.sheet { close ->
        val d = AppStore.state
        var who by remember { mutableStateOf(d.cur) }; var code by remember { mutableStateOf("") }; var packed by remember { mutableStateOf("") }; var incoming by remember { mutableStateOf("") }; var inCode by remember { mutableStateOf("") }
        SheetBody("Send or receive", close) {
            SectionTitle("Send"); Group { d.people.forEach { p -> Item(p.name, plain = true, raw = true, onClick = { who = p.id }, right = { if (who == p.id) Ico("check", 20.dp, T.tint, stroke = 2.6f) }) } }
            Spacer(Modifier.height(8.dp))
            Btn("Create encrypted transfer code", { val c = Crypt.code(); code = c; packed = Crypt.textOf(Crypt.pack(Codec.backup(AppStore.state, who), c)) })
            if (code.isNotEmpty()) {
                Spacer(Modifier.height(10.dp)); Group { Item("Passcode", "Tell this to the other person in a call or in person. Do not send it with the code", plain = true, right = { Txt(code, 18.sp, FontWeight.Bold, raw = true) }) }
                Spacer(Modifier.height(8.dp)); Btn("Share the code text", { Platform.shareText(packed, "Kipimo transfer") }, kind = "soft")
            }
            SectionTitle("Receive")
            Group { Field("Code text", incoming, { incoming = it }, "Paste KIPIMO1:…", max = 400_000); Field("Passcode", inCode, { inCode = it.uppercase() }, "XXXX-XXXX-XXXX-XXXX", max = 19) }
            Spacer(Modifier.height(8.dp))
            Btn("Add this person here", {
                try { val imp = Codec.parseBackup(Crypt.unpack(Crypt.bytesOf(incoming), inCode.trim())); Actions.importAll(imp, false); Ui.say("Added ${imp.people.size} person"); close() } catch (e: Exception) { Ui.say("Wrong passcode, or the code is damaged") }
            }, kind = "soft")
            Foot("Transfers are encrypted on this phone with AES-256 and a key made from the passcode. Nothing goes through a server.")
        }
    }

    // ------------------------------------------------------------ info sheets
    fun privacy() = Ui.sheet { close ->
        SheetBody("Privacy", close) {
            Group {
                listOf("Health data is stored on this phone in an encrypted file. The key lives in the Android Keystore.", "Kipimo does not use analytics, ads or trackers.", "Camera, motion sensors and microphone are used only while a test is running. Audio is never recorded to a file, only a loudness level.",
                    "Sync is off until you turn it on. When on, records are encrypted on this phone first and the server cannot read them.", "Study upload is a separate choice and carries no names or account details.", "Android cloud backup is switched off for this app. Use Export and backup instead.").forEach { Item(it, plain = true) }
            }
            Foot("Deleting everything on this phone removes the data file and all reminders.")
        }
    }
    fun about() = Ui.sheet { close ->
        SheetBody("About Kipimo", close) {
            Group { Item("Version", plain = true, right = { Val(app.kipimo.BuildConfig.VERSION_NAME) }); Item("Advice notes", plain = true, right = { Val("0.3") }) }
            Foot("Kipimo is a screening and tracking aid. It is not a diagnosis, not a lab result and not a replacement for a health worker. " + Tools.KB)
        }
    }
    fun refs(tool: String? = null) = Ui.sheet { close ->
        SheetBody("Why these numbers", close) {
            Tools.ALL.filter { it.id != "mozzie" && (tool == null || it.id == tool) }.forEach { c ->
                val w = Tools.whyOf(c.id); SectionTitle(c.name)
                Group { Item(c.ref, w.s, plain = true); w.b.forEach { Item(it, plain = true) } }
            }
            Foot(Tools.KB)
        }
    }
    fun eraseAll() = confirm("This removes every person, reading, prescription, reminder and setting from this phone. Synced data on the server is not touched. This cannot be undone.", "Delete everything") { Actions.eraseEverything(); Ui.say("All data deleted"); Ui.tab = 0 }

    // ------------------------------------------------------------ reminders
    fun background() = Ui.sheet { close ->
        val ctx = Platform.act
        SheetBody("Reminders in the background", close) {
            val notif = Build.VERSION.SDK_INT < 33 || Platform.has(Manifest.permission.POST_NOTIFICATIONS); val exact = Reminders.canExact(ctx)
            Group {
                Item("Notifications", if (notif) "Allowed" else "Needed to show the reminder", plain = true, right = { Chip(if (notif) "ok" else "bad", if (notif) "On" else "Off") })
                Item("Exact alarms", if (exact) "Reminders arrive on the minute" else "Without this, Android may delay reminders by several minutes", plain = true, right = { Chip(if (exact) "ok" else "warn", if (exact) "On" else "Off") })
            }
            Spacer(Modifier.height(12.dp))
            if (!notif) Btn("Allow notifications", { Platform.requestPerms(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) { Ui.say(if (it.values.all { v -> v }) "Notifications on" else "Open Settings to allow them") } })
            if (!exact) { Spacer(Modifier.height(8.dp)); Btn("Allow exact alarms", { Platform.openExactAlarmSettings() }, kind = "soft") }
            Spacer(Modifier.height(8.dp)); Btn("Open app settings", { Platform.openAppSettings() }, kind = "plain")
            Foot("Some phones also stop apps in the background to save battery. If a reminder does not arrive, allow Kipimo to run unrestricted in the battery settings.")
        }
    }

    fun addMed() = Ui.sheet { close ->
        val d = AppStore.state
        var pid by remember { mutableStateOf(d.cur) }; var name by remember { mutableStateOf("") }; var rx by remember { mutableStateOf("") }; var days by remember { mutableStateOf("7") }; var day by remember { mutableStateOf("1") }
        val parsed = RxParser.parse(rx)
        SheetBody("New prescription", close, "Add", {
            val nd = days.toIntOrNull() ?: 0; val dd = day.toIntOrNull() ?: 0
            if (name.isBlank()) Ui.say("Enter the medicine name") else if (parsed !is Rx.Ok) Ui.say("Check the dose pattern") else if (nd < 1 || nd > 365 || dd < 1 || dd > nd) Ui.say("Check the number of days")
            else { Actions.addMed(pid, name, rx, (parsed as Rx.Ok).doses, nd, dd); Ui.say("Reminders set"); close(); if (Build.VERSION.SDK_INT >= 33 && !Platform.has(Manifest.permission.POST_NOTIFICATIONS)) background() }
        }) {
            if (d.multi) { SectionTitle("For"); Group { d.people.forEach { p -> Item(p.name, plain = true, raw = true, onClick = { pid = p.id }, right = { if (pid == p.id) Ico("check", 20.dp, T.tint, stroke = 2.6f) }) } } }
            Group { Field("Medicine", name, { name = it }, "As on the label", max = 60); Field("Doses", rx, { rx = it }, "1×3, 2×1, 1-0-1, BD, TDS", max = 20) }
            when (parsed) {
                is Rx.Ok -> Foot(parsed.doses.joinToString(" · ") { "${fmtU(it.u)} at ${it.t}" })
                is Rx.Err -> Foot(parsed.msg)
                Rx.Empty -> Foot("Type the pattern from the label. 1×3 means one, three times a day.")
            }
            Group { Field("Days", days, { days = it.filter(Char::isDigit) }, "7", KeyboardType.Number, max = 3); Field("Today is day", day, { day = it.filter(Char::isDigit) }, "1", KeyboardType.Number, max = 3) }
            Foot("Dose times are chosen for you. Do not change how you take a medicine without asking the prescriber or pharmacist.")
        }
    }

    fun med(id: Int) = Ui.sheet { close ->
        val d = AppStore.state; val m = d.meds.firstOrNull { it.id == id } ?: run { close(); return@sheet }
        SheetBody(m.name, close) {
            Group { Item(d.person(m.pid).name, plain = true, raw = true, right = { Val(m.rx.ifEmpty { "${m.doses.size} a day" }) }); Item("Course", plain = true, right = { Val("day ${minOf(medDay(m), m.days)} of ${m.days}") }) }
            SectionTitle("Dose times"); Group { m.doses.forEach { x -> Item("${fmtU(x.u)} per dose", plain = true, raw = true, right = { Val(x.t) }) } }
            Spacer(Modifier.height(14.dp))
            Btn("Delete prescription", { Actions.deleteMed(m.id); close() }, kind = "soft", color = T.bad)
        }
    }

    // ------------------------------------------------------------ insights
    fun insights(pid: Int?) = Ui.sheet { close ->
        val d = AppStore.state; val id = pid ?: d.cur; val p = d.person(id)
        val pt = adhPatterns(d, id); val st = pt.st; val run = missRun(d, id)
        SheetBody("Insights", close) {
            Txt(p.name, 17.sp, FontWeight.SemiBold, modifier = Modifier.padding(vertical = 4.dp), raw = true)
            Group {
                Item("Last 4 weeks", plain = true, right = { Val(st.pct?.let { "$it%" } ?: "–") })
                Item("Doses taken", plain = true, right = { Val("${st.t} of ${st.n}") })
                if (pt.streak >= 2) Item("Current streak", plain = true, right = { Val("${pt.streak} days") })
            }
            if (!pt.enough) Foot("Patterns appear after about 10 reminded doses. Keep marking doses as taken.")
            pt.out.forEach { x -> SectionTitle(if (x.lvl == "ok") "Going well" else "Pattern"); Group { Item(x.text, x.tip, plain = true, raw = true, right = { Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(T.lvl(x.lvl))) }) } }
            if (st.per.isNotEmpty()) { SectionTitle("By medicine"); Group { st.per.values.forEach { (m, c, _) -> Item(m.name, plain = true, raw = true, right = { Val("${pc(c[1], c[0])}%") }) } } }
            if (run.n >= 2 && d.prefs.coach) {
                Spacer(Modifier.height(12.dp)); val text = cgText(p, run)
                Btn(if (p.cgPhone.isNotEmpty()) "Message ${p.cgName.ifEmpty { "caregiver" }}" else "Share a check-in message", { if (p.cgPhone.isNotEmpty()) Platform.sms(p.cgPhone, text) else Platform.shareText(text) })
            }
            Spacer(Modifier.height(8.dp)); Btn("Share weekly summary", { Platform.shareText(weeklyText(d, id)) }, kind = "soft")
            Foot("These are reminders about habits, not medical advice. Talk to the prescriber or pharmacist before changing how a medicine is taken.")
        }
    }
}
