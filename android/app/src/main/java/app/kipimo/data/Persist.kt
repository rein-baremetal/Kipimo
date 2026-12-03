package app.kipimo.data

import android.content.Context
import app.kipimo.core.AppData
import java.io.File

/** Atomic, Keystore-encrypted state file. A crash during a write never loses the previous good copy. */
class Persist(ctx: Context) {
    private val main = File(ctx.filesDir, "kipimo.state")
    private val bak = File(ctx.filesDir, "kipimo.state.bak")
    private val tmp = File(ctx.filesDir, "kipimo.state.tmp")

    fun load(): AppData {
        for (f in listOf(main, bak)) {
            if (!f.exists()) continue
            try { return Codec.decode(String(Crypt.openLocal(f.readBytes()), Charsets.UTF_8)) } catch (e: Exception) { /* try the backup copy */ }
        }
        return AppData.fresh()
    }

    @Synchronized fun save(d: AppData) {
        val bytes = Crypt.sealLocal(Codec.encode(d).toByteArray(Charsets.UTF_8))
        tmp.outputStream().use { it.write(bytes); it.fd.sync() }
        if (main.exists()) { bak.delete(); main.renameTo(bak) }
        if (!tmp.renameTo(main)) { tmp.copyTo(main, overwrite = true); tmp.delete() }
    }

    fun wipe() { main.delete(); bak.delete(); tmp.delete() }
}
