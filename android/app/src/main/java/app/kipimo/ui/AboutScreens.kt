package app.kipimo.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kipimo.BuildConfig
import app.kipimo.core.*
import app.kipimo.data.Actions
import app.kipimo.data.AppStore
import app.kipimo.data.Clinic
import app.kipimo.data.DiagStore

/** About and support. The app never sends anything itself: it opens the person's own email app and they press Send. */
object About {
    fun appName(): String = if (AppStore.state.prefs.discreet) "Calendar" else "Kipimo"

    private fun env(): Diag.Env {
        val p = AppStore.state.prefs; val dm = Platform.act.resources.displayMetrics
        return Diag.Env(BuildConfig.VERSION_NAME, AppCfg.ENGINE_VERSION, Clinic.cfg.version, "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})", Build.MODEL ?: "unknown", "${dm.widthPixels}x${dm.heightPixels}", p.lang, p.theme, p.simple, p.hc, p.practice)
    }
    /** In discreet mode the two sensitive tool ids are shown under neutral names. */
    private fun entriesForDiag(): List<DiagEntry> = if (!AppStore.state.prefs.discreet) DiagStore.all() else DiagStore.all().map { e -> DiagEntry(e.ts, e.type, when (e.tool) { "cycle" -> "log1"; "preg" -> "log2"; else -> e.tool }, e.code, e.errorName, e.location, e.stack) }
    fun diagLines(forCrash: Boolean): List<String> = Diag.lines(env(), entriesForDiag(), forCrash)

    fun open() { Ui.push { back -> AboutPage(back) } }

    fun copyAddress() { Platform.copy(AppCfg.SUPPORT_EMAIL); Ui.say("Email address copied") }

    fun sendFlow(kind: SupportKind, userText: String, includeDiag: Boolean, bodyOverride: String? = null) {
        val body = bodyOverride ?: Support.composeBody(userText, includeDiag, diagLines(kind == SupportKind.CRASH))
        val uri = Support.mailto(AppCfg.SUPPORT_EMAIL, Support.subject(kind, appName()), body)
        if (!Platform.mail(uri)) fallback(Support.subject(kind, appName()), body)
    }

    /** No email app: show the address and a copy button. Works fully offline. */
    fun fallback(subject: String, body: String) = Ui.sheet { close ->
        SheetBody("Contact support team", close) {
            Group { Item(AppCfg.SUPPORT_EMAIL, plain = true, raw = true, right = { Txt("Copy", 16.sp, color = T.tint, modifier = Modifier.tap { copyAddress() }.padding(8.dp)) }) }
            Spacer(Modifier.height(10.dp))
            Btn("Copy message", { Platform.copy("$subject\n\n$body"); Ui.say("Copied") }); Foot("Paste this into your email app.")
        }
    }

    fun sheet(kind: SupportKind) = Ui.sheet { close ->
        var text by remember { mutableStateOf(Support.template(kind)) }
        var diag by remember { mutableStateOf(false) }                  // off by default
        val lines = remember { diagLines(kind == SupportKind.CRASH) }
        SheetBody("Message to support", close) {
            Group { Item(kind.titleKey, plain = true); Item(Support.subject(kind, appName()), plain = true, raw = true) }
            if (kind == SupportKind.CUSTOM) Foot("Only you and the developer will see this email.")
            SectionTitle("What happened?")
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.surface).padding(14.dp).heightIn(min = 130.dp)) {
                BasicTextField(text, { text = it.take(4000) }, textStyle = TextStyle(color = T.fg, fontSize = 16.sp), cursorBrush = SolidColor(T.tint), modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions.Default)
            }
            Spacer(Modifier.height(10.dp))
            Group { Toggle("Include diagnostic info (logs)", "Off unless you turn it on. You see exactly what is added", diag) { diag = it } }
            if (diag) { Spacer(Modifier.height(8.dp)); Btn("Preview what will be sent", { preview(kind, text, lines) }, kind = "soft") }
            Spacer(Modifier.height(12.dp))
            Btn("Open email", { sendFlow(kind, text, diag); close() })
            if (diag) { Spacer(Modifier.height(8.dp)); Btn("Copy full logs", { Platform.copy(lines.joinToString("\n")); Ui.say("Copied") }, kind = "soft"); Spacer(Modifier.height(8.dp)); Btn("Save logs as a text file", { Platform.saveFile("kipimo-logs.txt", lines.joinToString("\n").toByteArray()) }, kind = "soft") }
            Foot("Nothing is sent from this app. Your email app sends the message only if you press Send.")
        }
    }

    /** The preview is the exact body that will be sent, and the person can edit or delete lines before sending. */
    fun preview(kind: SupportKind, user: String, lines: List<String>) = Ui.sheet { close ->
        var body by remember { mutableStateOf(Support.composeBody(user, true, lines)) }
        SheetBody("Preview what will be sent", close) {
            Foot("You can edit or delete any line. This is exactly what your email app will receive.")
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.surface).padding(14.dp).heightIn(min = 220.dp)) {
                BasicTextField(body, { body = it.take(6000) }, textStyle = TextStyle(color = T.fg, fontSize = 14.sp), cursorBrush = SolidColor(T.tint), modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(12.dp)); Btn("Open email", { sendFlow(kind, user, true, body); close() })
        }
    }
}

@Composable
fun AboutPage(back: () -> Unit) {
    val p = AppStore.state.prefs; val discreet = p.discreet
    Page("About", back) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(72.dp).clip(RoundedCornerShape(18.dp)).background(if (discreet) Color(0xFF3A7BD5) else T.tint), contentAlignment = Alignment.Center) { Ico(if (discreet) "today" else "wave", 40.dp, Color.White, stroke = 2f) }
            Txt(About.appName(), 24.sp, FontWeight.Bold, modifier = Modifier.padding(top = 10.dp), raw = true)
            Txt("Version ${BuildConfig.VERSION_NAME} · engine ${AppCfg.ENGINE_VERSION} · config ${Clinic.cfg.version}", 13.sp, color = T.fg2, raw = true, modifier = Modifier.padding(top = 2.dp))
            Txt("Prototype. Not clinically validated.", 13.sp, FontWeight.Medium, T.warn, modifier = Modifier.padding(top = 4.dp))
        }
        if (Clinic.manager.version > 0 && Clinic.manager.unsignedBanner) Txt("Unsigned config", 14.sp, FontWeight.SemiBold, T.warn, Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(T.mix(T.warn, .14f, T.bg)).padding(12.dp))
        if (Clinic.cfg.notice.isNotEmpty()) Foot(Clinic.cfg.notice)
        SectionTitle("Developer")
        Group {
            Item("Questions, bugs or ideas? Contact the developer.", plain = true)
            if (!discreet) Item("LinkedIn", AppCfg.DEV_LINKEDIN.removePrefix("https://www."), plain = true, chev = true, raw = false, onClick = { Platform.openUrl(AppCfg.DEV_LINKEDIN) })
            Item("Email", AppCfg.SUPPORT_EMAIL, plain = true, chev = true, onClick = { About.sheet(SupportKind.HELP) })
        }
        SectionTitle("Contact support team")
        Group {
            Item(AppCfg.SUPPORT_EMAIL, plain = true, raw = true, right = { Txt("Copy", 16.sp, FontWeight.SemiBold, T.tint, Modifier.tap { About.copyAddress() }.defaultMinSize(minWidth = 48.dp, minHeight = 44.dp).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 8.dp)) })
            Item("Send email to support", plain = true, chev = true, onClick = { About.sheet(SupportKind.HELP) })
        }
        SectionTitle("What can we help with?")
        Group { for (k in listOf(SupportKind.HELP, SupportKind.FEATURE, SupportKind.BUG, SupportKind.CRASH)) Item(k.titleKey, plain = true, chev = true, onClick = { About.sheet(k) }) }
        SectionTitle("Private custom features")
        Group { Item("Request a private custom feature", plain = true, chev = true, onClick = { About.sheet(SupportKind.CUSTOM) }) }
        Foot("Only you and the developer will see this email.")
        SectionTitle("Diagnostics")
        Group {
            val n = DiagStore.all().size
            Item("Clear diagnostic log", if (n == 0) "No logs yet" else "$n entries on this phone", plain = true, onClick = { if (n > 0) { DiagStore.clear(); Ui.say("Cleared") } })
        }
        if (!discreet) {
            SectionTitle("Clinical content")
            Group { Item("Clinical content register", "Every clinical number and its status", plain = true, chev = true, onClick = { Ui.push { b -> RegisterPage(b) } }); Item("Import config bundle", "Signed settings from your clinic", plain = true, chev = true, onClick = { ConfigSheets.import() }) }
        }
        Foot("Nothing is sent from this app. Your email app sends the message only if you press Send.")
    }
}

@Composable
fun RegisterPage(back: () -> Unit) {
    val c = Clinic.cfg
    Page("Clinical content register", back) {
        Foot("Every clinical number and wording item with its status. Only a signed bundle can mark an item clinic-approved or fitted-by-study.")
        Btn("Save as CSV", { Platform.saveFile("kipimo-clinical-register.csv", c.registerCsv().toByteArray()) }, kind = "soft")
        Spacer(Modifier.height(8.dp))
        Group { c.items.forEach { i -> Item(i.key, i.source, plain = true, raw = true, right = { Column(horizontalAlignment = Alignment.End) { Txt(if (i.isText) "list" else (if (i.value == Math.floor(i.value)) i.value.toLong().toString() else i.value.toString()), 15.sp, raw = true); Chip(if (i.status == "clinic-approved" || i.status == "published") "ok" else if (i.status == "fitted-by-study") "info" else "warn", i.status) } }) } }
    }
}

object ConfigSheets {
    fun import() = Ui.sheet { close ->
        var text by remember { mutableStateOf("") }
        SheetBody("Import config bundle", close) {
            Foot("Paste a bundle or choose a file. You see exactly what would change before anything is applied.")
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.surface).padding(14.dp).heightIn(min = 110.dp)) { BasicTextField(text, { text = it.take(2_000_000) }, textStyle = TextStyle(color = T.fg, fontSize = 13.sp), modifier = Modifier.fillMaxWidth()) }
            Spacer(Modifier.height(10.dp))
            Btn("Choose a file", { Platform.pickFile { b -> if (b != null) text = String(b) } }, kind = "soft"); Spacer(Modifier.height(8.dp))
            Btn("Preview changes", { if (text.isNotBlank()) { close(); previewSheet(text) } })
            Spacer(Modifier.height(8.dp)); Btn("Roll back to the previous config", { val e = Clinic.rollback(); Ui.say(e ?: "Rolled back"); if (e == null) close() }, kind = "plain", color = T.bad)
        }
    }
    fun previewSheet(text: String) = Ui.sheet { close ->
        val a = remember { Clinic.manager.preview(text, Civil.today()) }
        SheetBody("Preview changes", close) {
            if (!a.accepted) { Chip("bad", "Not accepted"); Txt(a.reason, 15.sp, modifier = Modifier.padding(vertical = 8.dp), raw = true); return@SheetBody }
            Group {
                Item("Version", plain = true, right = { Val(a.version.toString()) })
                Item("Signature", plain = true, right = { Chip(if (a.signatureOk && !a.expired) "ok" else "warn", if (a.signatureOk && !a.expired) "Verified" else "Unsigned") })
            }
            if (a.notice.isNotEmpty()) Foot(a.notice)
            if (a.ignoredFitted.isNotEmpty()) Foot("Ignored because the bundle is not verified: " + a.ignoredFitted.joinToString(", "))
            SectionTitle("Changes"); Group { if (a.diff.isEmpty()) Item("No changes", plain = true) else a.diff.forEach { d -> Item(d.key, d.old + " → " + d.new + (if (d.oldStatus != d.newStatus && d.newStatus.isNotEmpty()) "  (" + d.oldStatus + " → " + d.newStatus + ")" else ""), plain = true, raw = true) } }
            Spacer(Modifier.height(14.dp)); Btn("Apply", { val e = Clinic.apply(text); Ui.say(e ?: "Config applied"); if (e == null) close() })
        }
    }
}

/** A calm banner on the next launch after a crash. Never sends anything by itself. */
@Composable
fun CrashBanner() {
    var show by remember { mutableStateOf(Ui.crashBanner) }
    if (!show || !Ui.crashBanner) return
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp).clip(RoundedCornerShape(14.dp)).background(T.surface).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt("Kipimo closed unexpectedly. Send a report?", 15.sp, modifier = Modifier.weight(1f))
        Txt("Report", 15.sp, FontWeight.SemiBold, T.tint, Modifier.tap { Ui.crashBanner = false; show = false; About.sheet(SupportKind.CRASH) }.padding(8.dp))
        Txt("Dismiss", 15.sp, color = T.fg2, modifier = Modifier.tap { Ui.crashBanner = false; show = false }.padding(8.dp))
    }
}
