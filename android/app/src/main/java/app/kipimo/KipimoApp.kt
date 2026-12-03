package app.kipimo

import android.app.Application
import app.kipimo.data.AppStore
import app.kipimo.notify.Reminders
import app.kipimo.sensors.CamSource
import app.kipimo.ui.Voice

class KipimoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CamSource.appCtx = applicationContext
        app.kipimo.data.AppStoreFlags.init(this)
        app.kipimo.data.DiagStore.init(this)
        app.kipimo.data.DiagStore.installCrashHandler()
        Reminders.createChannels(this)
        app.kipimo.notify.CycleReminders.createChannel(this)
        app.kipimo.data.CycleStore.init(this)
        app.kipimo.data.Clinic.init(this)
        AppStore.init(this)
        Voice.init(this)
    }
}
