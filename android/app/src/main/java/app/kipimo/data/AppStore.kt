package app.kipimo.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kipimo.core.AppData
import app.kipimo.core.rollDay
import app.kipimo.notify.Reminders
import java.util.concurrent.Executors

/** Single source of truth for the app state. The UI reads `state`; every change is saved and reminders are re-armed. */
object AppStore {
    private lateinit var ctx: Context
    private lateinit var persist: Persist
    private val io = Executors.newSingleThreadExecutor()
    var state by mutableStateOf(AppData.fresh())
        private set
    private var ready = false

    @Synchronized fun init(c: Context) {
        if (ready) return
        ctx = c.applicationContext; persist = Persist(ctx)
        state = rollDay(persist.load())
        ready = true
        persist.save(state)
        Reminders.scheduleAll(ctx, state)
    }

    @Synchronized fun update(f: (AppData) -> AppData) {
        if (!ready) return
        val before = state
        val next = f(before)
        if (next === before) return
        state = next
        val snap = next
        io.execute { try { persist.save(snap) } catch (_: Exception) {} }
        if (next.meds != before.meds || next.taken != before.taken || next.prefs.vib != before.prefs.vib || next.prefs.snd != before.prefs.snd || next.people != before.people)
            io.execute { Reminders.scheduleAll(ctx, snap) }
    }

    fun refreshDay() = update { rollDay(it) }

    @Synchronized fun wipe() { persist.wipe(); state = AppData.fresh(); persist.save(state); Reminders.cancelAll(ctx) }
    fun replace(d: AppData) { state = d; io.execute { persist.save(d); Reminders.scheduleAll(ctx, d) } }
}
