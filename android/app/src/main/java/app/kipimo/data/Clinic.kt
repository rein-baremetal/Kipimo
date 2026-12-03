package app.kipimo.data

import android.content.Context
import app.kipimo.BuildConfig
import app.kipimo.core.*
import org.json.JSONObject
import java.io.File

/** The clinic configuration in force, the kill switch, the shared strings and the integrity key. One place, loaded once. */
object Clinic {
    private lateinit var ctx: Context
    private lateinit var defaultsJson: String
    lateinit var manager: Gov.ConfigManager; private set
    var strings: Map<String, String> = emptyMap(); private set
    var notice: String = ""; private set
    private val bundleFile get() = File(ctx.filesDir, "config.bundle.json")

    fun init(c: Context) {
        ctx = c.applicationContext
        defaultsJson = ctx.assets.open("clinic_defaults.json").bufferedReader().use { it.readText() }
        val s = ctx.assets.open("clinical_strings.json").bufferedReader().use { it.readText() }
        Disc.init(s)
        try { Langs.init(ctx.assets.open("translations.json").bufferedReader().use { it.readText() }) } catch (_: Exception) {}
        val o = JSONObject(s).getJSONObject("strings"); strings = o.keys().asSequence().associateWith { o.getString(it) }
        manager = Gov.ConfigManager(defaultsJson, BuildConfig.CONFIG_PUBKEY)
        // the stored bundle is verified again at every start: the file itself is never trusted
        try { if (bundleFile.exists()) manager.apply(bundleFile.readText(), Civil.today(), "app-start") } catch (_: Exception) {}
        loadIntegrityKey()
    }

    val cfg: ClinicCfg get() = manager.cfg
    fun toolEnabled(id: String) = manager.toolEnabled(id, BuildConfig.VERSION_NAME)
    fun toolMessage(id: String, lang: String) = manager.toolMessage(id, lang)

    /** Install a bundle after the person has seen the preview. Returns an error text, or null on success. */
    fun apply(text: String): String? {
        val err = manager.apply(text, Civil.today(), "user")
        if (err == null) try { bundleFile.writeText(text) } catch (_: Exception) {}
        return err
    }
    fun rollback(): String? { val e = manager.rollback(Civil.today(), "user"); return e }

    // ---- per-install random key that seals readings (stored wrapped by the Android Keystore) ----
    private fun loadIntegrityKey() {
        val f = File(ctx.filesDir, "seal.key")
        try {
            if (f.exists()) Integrity.key = Crypt.openLocal(f.readBytes())
            else { val k = Crypt.random(32); f.writeBytes(Crypt.sealLocal(k)); Integrity.key = k }
        } catch (e: Exception) { val k = Crypt.random(32); try { f.writeBytes(Crypt.sealLocal(k)) } catch (_: Exception) {}; Integrity.key = k }
    }
}

/** Persistent diagnostics ring buffer and crash capture. Only allow-listed fields are ever stored. */
object DiagStore {
    private lateinit var f: File
    @Volatile private var entries: List<DiagEntry> = emptyList()
    fun init(c: Context) { f = File(c.applicationContext.filesDir, "diag.json"); entries = try { if (f.exists()) Diag.decodeAll(f.readText()) else emptyList() } catch (_: Exception) { emptyList() } }
    @Synchronized fun add(e: DiagEntry?) { if (e == null) return; entries = Diag.push(entries, e); try { f.writeText(Diag.encodeAll(entries)) } catch (_: Exception) {} }
    fun all(): List<DiagEntry> = entries
    @Synchronized fun clear() { entries = emptyList(); try { f.delete() } catch (_: Exception) {} }
    fun failure(tool: String, code: String, practice: Boolean) = add(Diag.failure(System.currentTimeMillis(), tool, code, practice))
    fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { add(Diag.crash(System.currentTimeMillis(), e)); AppStoreFlags.markCrash() } catch (_: Throwable) {}
            prev?.uncaughtException(t, e)
        }
    }
}

/** A tiny plain flag file: the crash banner must work even if the encrypted state cannot be opened. */
object AppStoreFlags {
    private lateinit var f: File
    fun init(c: Context) { f = File(c.applicationContext.filesDir, "crash.flag") }
    fun markCrash() { try { f.writeText("1") } catch (_: Exception) {} }
    fun consumeCrash(): Boolean { val r = try { f.exists() } catch (_: Exception) { false }; if (r) try { f.delete() } catch (_: Exception) {}; return r }
}
