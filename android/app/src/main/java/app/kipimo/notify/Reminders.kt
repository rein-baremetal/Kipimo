package app.kipimo.notify

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.kipimo.MainActivity
import app.kipimo.R
import app.kipimo.core.*
import app.kipimo.data.AppStore
import java.util.Calendar

object Reminders {
    private const val ACT_FIRE = "app.kipimo.FIRE"
    private const val ACT_TAKEN = "app.kipimo.TAKEN"
    private const val ACT_SNOOZE = "app.kipimo.SNOOZE"

    fun channelId(snd: Boolean, vib: Boolean) = "dose_" + (if (snd) "s" else "") + (if (vib) "v" else "") + (if (!snd && !vib) "q" else "")

    fun createChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        for ((snd, vib) in listOf(true to true, true to false, false to true, false to false)) {
            val ch = NotificationChannel(channelId(snd, vib), ctx.getString(R.string.channel_doses) + (if (snd) "" else " (no sound)") + (if (vib) "" else " (no vibration)"), NotificationManager.IMPORTANCE_HIGH)
            ch.enableVibration(vib); if (vib) ch.vibrationPattern = longArrayOf(0, 200, 100, 200)
            if (!snd) ch.setSound(null, null)
            nm.createNotificationChannel(ch)
        }
    }

    private fun code(medId: Int, t: String) = medId * 10000 + tmin(t)

    private fun pi(ctx: Context, action: String, medId: Int, t: String, flags: Int = PendingIntent.FLAG_UPDATE_CURRENT): PendingIntent {
        val i = Intent(ctx, DoseReceiver::class.java).setAction(action).putExtra("med", medId).putExtra("t", t)
        return PendingIntent.getBroadcast(ctx, code(medId, t) + (if (action == ACT_FIRE) 0 else if (action == ACT_TAKEN) 1 else 2) * 100_000_000, i, flags or PendingIntent.FLAG_IMMUTABLE)
    }

    fun canExact(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    private fun nextTrigger(m: Med, t: String, now: Long): Long {
        val c = Calendar.getInstance(); c.timeInMillis = now
        val p = t.split(":"); c.set(Calendar.HOUR_OF_DAY, p[0].toInt()); c.set(Calendar.MINUTE, p[1].toInt()); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    private fun arm(ctx: Context, am: AlarmManager, at: Long, p: PendingIntent) {
        try {
            if (canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
        } catch (e: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p) }
    }

    /** One alarm per dose time. Course end is honoured: no alarm is armed for a day after the last course day. */
    @Synchronized fun scheduleAll(ctx: Context, d: AppData, now: Long = System.currentTimeMillis()) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val keep = HashSet<Int>()
        d.meds.forEach { m -> m.doses.forEach { x ->
            val at = nextTrigger(m, x.t, now)
            if (medDay(m, at) <= m.days) { arm(ctx, am, at, pi(ctx, ACT_FIRE, m.id, x.t)); keep.add(code(m.id, x.t)) }
            else am.cancel(pi(ctx, ACT_FIRE, m.id, x.t))
        } }
        // cancel alarms of stopped medicines
        val old = ctx.getSharedPreferences("alarms", Context.MODE_PRIVATE)
        old.getStringSet("codes", emptySet())!!.forEach { s ->
            val c = s.toInt(); if (c !in keep) { val mid = c / 10000; val mm = c % 10000; am.cancel(pi(ctx, ACT_FIRE, mid, pad2(mm / 60) + ":" + pad2(mm % 60))) }
        }
        old.edit().putStringSet("codes", keep.map { it.toString() }.toSet()).apply()
    }

    fun cancelAll(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java); val old = ctx.getSharedPreferences("alarms", Context.MODE_PRIVATE)
        old.getStringSet("codes", emptySet())!!.forEach { s -> val c = s.toInt(); val mid = c / 10000; val mm = c % 10000; am.cancel(pi(ctx, ACT_FIRE, mid, pad2(mm / 60) + ":" + pad2(mm % 60))) }
        old.edit().clear().apply()
    }

    fun show(ctx: Context, d: AppData, med: Med, t: String) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val dose = med.doses.firstOrNull { it.t == t } ?: return
        val p = d.person(med.pid)
        val who = if (d.multi) "${p.name}’s " else ""
        val open = PendingIntent.getActivity(ctx, 7, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, channelId(d.prefs.snd, d.prefs.vib))
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Time for $who${med.name}")
            .setContentText("Take ${fmtU(dose.u)} · $t · as prescribed")
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, "Snooze 10 min", pi(ctx, ACT_SNOOZE, med.id, t))
            .addAction(0, "Taken", pi(ctx, ACT_TAKEN, med.id, t))
            .build()
        try { NotificationManagerCompat.from(ctx).notify(code(med.id, t), n) } catch (_: SecurityException) {}
    }

    fun handle(ctx: Context, i: Intent) {
        if (i.action == CycleReminders.ACT) { AppStore.init(ctx); CycleReminders.show(ctx, i.getStringExtra("kind") ?: ""); return }
        val medId = i.getIntExtra("med", -1); val t = i.getStringExtra("t") ?: return
        AppStore.init(ctx)
        val d = AppStore.state
        val med = d.meds.firstOrNull { it.id == medId }
        when (i.action) {
            ACT_FIRE -> { if (med != null) { show(ctx, d, med, t); scheduleAll(ctx, d, System.currentTimeMillis() + 60_000) } }
            ACT_TAKEN -> { AppStore.update { s -> s.copy(taken = s.taken + ("$medId|$t" to true)) }; NotificationManagerCompat.from(ctx).cancel(code(medId, t)) }
            ACT_SNOOZE -> {
                NotificationManagerCompat.from(ctx).cancel(code(medId, t))
                val am = ctx.getSystemService(AlarmManager::class.java)
                arm(ctx, am, System.currentTimeMillis() + 10 * 60_000, pi(ctx, ACT_FIRE, medId, t, PendingIntent.FLAG_UPDATE_CURRENT).also { })
            }
        }
    }
}

class DoseReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val pending = goAsync()
        Thread { try { Reminders.handle(ctx.applicationContext, i) } finally { pending.finish() } }.start()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val pending = goAsync()
        Thread { try { Reminders.createChannels(ctx.applicationContext); CycleReminders.createChannel(ctx.applicationContext); AppStore.init(ctx.applicationContext); Reminders.scheduleAll(ctx.applicationContext, AppStore.state); CycleReminders.rescheduleFromStore(ctx.applicationContext) } finally { pending.finish() } }.start()
    }
}
