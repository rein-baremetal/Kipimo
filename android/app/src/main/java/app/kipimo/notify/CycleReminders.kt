package app.kipimo.notify

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.kipimo.MainActivity
import app.kipimo.core.Civil
import app.kipimo.data.AppStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * Period expected, fertile-window start (only with the goal "trying to conceive"), late period and antenatal contact reminders, through the same alarms as medicine reminders.
 * Only the reminder kind and time are stored (no dates of cycles, no readings). Notification text is neutral in discreet mode.
 */
object CycleReminders {
    const val ACT = "app.kipimo.EVENT"
    private const val CH = "events"
    class Ev(val atMs: Long, val kind: String)

    fun createChannel(ctx: Context) { if (Build.VERSION.SDK_INT >= 26) ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(android.app.NotificationChannel(CH, "Reminders", NotificationManager.IMPORTANCE_DEFAULT)) }

    fun at9(day: Long): Long { val (y, m, d) = Civil.fromDays(day); val c = Calendar.getInstance(); c.set(y, m - 1, d, 9, 0, 0); c.set(Calendar.MILLISECOND, 0); return c.timeInMillis }

    @Synchronized fun schedule(ctx: Context, events: List<Ev>) {
        val am = ctx.getSystemService(AlarmManager::class.java); val prefs = ctx.getSharedPreferences("cycle_events", Context.MODE_PRIVATE)
        val old = try { JSONArray(prefs.getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        for (i in 0 until old.length()) am.cancel(pi(ctx, i, old.getJSONObject(i).optString("k")))
        val now = System.currentTimeMillis(); val keep = events.filter { it.atMs > now }.take(12)
        val arr = JSONArray()
        keep.forEachIndexed { i, e -> arr.put(JSONObject().put("t", e.atMs).put("k", e.kind)); arm(ctx, am, e.atMs, pi(ctx, i, e.kind)) }
        prefs.edit().putString("list", arr.toString()).apply()
    }
    fun cancelAll(ctx: Context) { schedule(ctx, emptyList()); ctx.getSharedPreferences("cycle_events", Context.MODE_PRIVATE).edit().clear().apply() }
    fun rescheduleFromStore(ctx: Context) {
        val prefs = ctx.getSharedPreferences("cycle_events", Context.MODE_PRIVATE)
        val a = try { JSONArray(prefs.getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        schedule(ctx, (0 until a.length()).map { Ev(a.getJSONObject(it).getLong("t"), a.getJSONObject(it).getString("k")) })
    }

    private fun pi(ctx: Context, i: Int, kind: String): PendingIntent =
        PendingIntent.getBroadcast(ctx, 9_000_000 + i, Intent(ctx, DoseReceiver::class.java).setAction(ACT).putExtra("kind", kind), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun arm(ctx: Context, am: AlarmManager, at: Long, p: PendingIntent) {
        try { if (Reminders.canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p) } catch (e: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p) }
    }

    fun text(kind: String, discreet: Boolean): Pair<String, String> = if (discreet) "Reminder" to "Open the app when you are ready." else when (kind) {
        "period_soon" -> "Period expected soon" to "This is an estimate."
        "fertile" -> "Fertile window (estimate) starts soon" to "This is an estimate."
        "late" -> "Your period is late" to "A pregnancy test or a visit to your clinic can help."
        "anc" -> "Antenatal visit due" to "Check your visit schedule."
        else -> "Reminder" to ""
    }

    fun show(ctx: Context, kind: String) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val (title, body) = text(kind, AppStore.state.prefs.discreet)
        val open = PendingIntent.getActivity(ctx, 8, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CH).setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle(title).setContentText(body).setAutoCancel(true).setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build()     // nothing sensitive on the lock screen
        try { NotificationManagerCompat.from(ctx).notify(9_100_000 + kind.hashCode().and(0xFFFF), n) } catch (_: SecurityException) {}
    }
}
