package app.kipimo.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/** Bridges to Android features that need an Activity: file pickers, sharing, dialer, permission prompts. Registered once in MainActivity. */
object Platform {
    lateinit var act: ComponentActivity
    private var pendingSave: ByteArray? = null
    private var openCb: ((ByteArray?) -> Unit)? = null
    private var permCb: ((Map<String, Boolean>) -> Unit)? = null
    private lateinit var saveL: androidx.activity.result.ActivityResultLauncher<String>
    private lateinit var openL: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private lateinit var permL: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private var mime = "application/octet-stream"

    fun register(a: ComponentActivity) {
        act = a
        saveL = a.registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri? ->
            val b = pendingSave; pendingSave = null
            if (uri != null && b != null) try { a.contentResolver.openOutputStream(uri)?.use { it.write(b) }; Ui.say("Saved") } catch (e: Exception) { Ui.say("Could not save the file") }
        }
        openL = a.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            val cb = openCb; openCb = null
            val bytes = try { if (uri != null) a.contentResolver.openInputStream(uri)?.use { it.readBytes().takeIf { b -> b.size <= 40_000_000 } } else null } catch (e: Exception) { null }
            cb?.invoke(bytes)
        }
        permL = a.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r: Map<String, Boolean> -> val cb = permCb; permCb = null; cb?.invoke(r) }
    }

    fun saveFile(name: String, bytes: ByteArray) { pendingSave = bytes; saveL.launch(name) }
    fun pickFile(cb: (ByteArray?) -> Unit) { openCb = cb; openL.launch(arrayOf("*/*")) }
    fun requestPerms(perms: Array<String>, cb: (Map<String, Boolean>) -> Unit) { permCb = cb; permL.launch(perms) }
    fun has(p: String) = androidx.core.content.ContextCompat.checkSelfPermission(act, p) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun shareText(text: String, subject: String = "Kipimo") {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, subject)
        act.startActivity(Intent.createChooser(i, subject))
    }
    fun sms(number: String, text: String) {
        try { act.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))).putExtra("sms_body", text)) } catch (e: Exception) { shareText(text) }
    }
    fun copy(text: String) { val cm = act.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager; cm.setPrimaryClip(android.content.ClipData.newPlainText("Kipimo", text)) }
    /** Opens the person's own email app with a ready message. Returns false when no email app can handle it. Nothing is sent by Kipimo. */
    fun openUrl(u: String): Boolean = try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))); true } catch (e: Exception) { Ui.say("Could not open that link"); false }
    fun mail(uri: String): Boolean = try { act.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(uri))); true } catch (e: Exception) { false }
    fun setSecure(on: Boolean) { if (on) act.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) else act.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    fun setDiscreetLauncher(on: Boolean) {
        val pm = act.packageManager
        val main = android.content.ComponentName(act, "app.kipimo.MainActivity"); val alias = android.content.ComponentName(act, "app.kipimo.DiscreetAlias")
        pm.setComponentEnabledSetting(alias, if (on) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, android.content.pm.PackageManager.DONT_KILL_APP)
        pm.setComponentEnabledSetting(main, if (on) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED, android.content.pm.PackageManager.DONT_KILL_APP)
    }
    fun dial(number: String) { try { act.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number)))) } catch (e: Exception) { Ui.say("No dialer found") } }
    fun openExactAlarmSettings() {
        try { act.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + act.packageName))) } catch (e: Exception) { act.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + act.packageName))) }
    }
    fun openAppSettings() { act.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + act.packageName))) }
}
