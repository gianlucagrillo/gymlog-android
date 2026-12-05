package it.gianlucagrillo.gymlog

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import org.json.JSONArray
import org.json.JSONObject

/**
 * The day's reminders (build 8): the page sends the items of today and tomorrow that take its Now card
 * ([{at, end, title, text}], epoch ms) every time they change; this keeps the list and rings at each one.
 * With the app on screen the page shows the card itself, so only in the background is there a notification.
 * The next alarm is set again every time the app opens, so it survives a reboot as soon as the app is used.
 */
object DayAlarm {
    private const val CHANNEL = "day"
    private const val NOTIF_ID = 400
    private const val PREFS = "day"

    private fun pending(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(ctx, 4, Intent(ctx, DayAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun list(ctx: Context): JSONArray = try {
        JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("list", "[]"))
    } catch (_: Exception) { JSONArray() }

    fun set(ctx: Context, json: String) {
        val ok = try { JSONArray(json); true } catch (_: Exception) { false }
        if (!ok) return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("list", json).apply()
        scheduleNext(ctx)
    }

    fun scheduleNext(ctx: Context) {
        val now = System.currentTimeMillis()
        val a = list(ctx)
        var next = Long.MAX_VALUE
        for (i in 0 until a.length()) {
            val at = a.optJSONObject(i)?.optLong("at") ?: continue
            if (at > now + 1000 && at < next) next = at
        }
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pending(ctx)
        if (next == Long.MAX_VALUE) { am.cancel(pi); return }
        if (android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        else
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
    }

    fun fire(ctx: Context) {
        val now = System.currentTimeMillis()
        val a = list(ctx)
        // the item due now (a late alarm still counts for 10 minutes); two at the same minute: the last one
        var due: JSONObject? = null
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val at = o.optLong("at")
            if (at <= now + 1000 && at > now - 10 * 60 * 1000L) due = o
        }
        if (due != null && !MainActivity.foreground && !drunkAlready(ctx, due)) notify(ctx, due, now)
        scheduleNext(ctx)
    }

    // a water-only reminder (it has an aim) stays quiet if you've already drunk that much today
    private fun drunkAlready(ctx: Context, o: JSONObject): Boolean {
        if (!o.has("aim")) return false
        if (o.optString("date") != java.time.LocalDate.now().toString()) return false
        return WaterStore.state(ctx).first >= o.optDouble("aim", 0.0)
    }

    private fun notify(ctx: Context, o: JSONObject, now: Long) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Your day", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Meals, the gym and the checks, at their time"
        })
        // a card closed by Done (build 15): tapping the notification marks it done, without opening the app
        val doneId = o.optString("done", "")
        val open = if (doneId.isNotEmpty())
            PendingIntent.getBroadcast(ctx, 46, Intent(ctx, DayDoneReceiver::class.java)
                .putExtra("day", o.optString("day", java.time.LocalDate.now().toString())).putExtra("id", doneId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        else PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(0xFFFB5607.toInt())
            .setContentTitle(o.optString("title", "Winter Arc"))
            .setContentIntent(open)
            .setAutoCancel(true)
        var text = o.optString("text", "")
        val water = o.optDouble("water", 0.0)
        if (o.has("aim")) {
            val (total, target) = WaterStore.state(ctx)
            text += " · " + WaterStore.fmt(total) + " of " + WaterStore.fmt(target) + " L so far"
        }
        if (water > 0) b.addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat),
            "+" + WaterStore.frac(water) + " L", WaterWidget.addIntent(ctx, water)).build())
        if (text.isNotEmpty()) b.setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
        // gone when its time is over
        val end = o.optLong("end", 0)
        if (end > now) b.setTimeoutAfter(end - now)
        try { nm.notify(NOTIF_ID, b.build()) } catch (_: SecurityException) {}
    }

    fun dismiss(ctx: Context) {
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
    }
}

class DayAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = DayAlarm.fire(ctx)
}

/** The cards done from their notification ([[date, id]]), kept until the page takes them when it opens. */
object DayDone {
    private const val PREFS = "daydone"

    fun add(ctx: Context, day: String, id: String) {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val a = try { JSONArray(sp.getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        a.put(JSONArray().put(day).put(id))
        sp.edit().putString("list", a.toString()).apply()
    }

    fun take(ctx: Context): String {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val s = sp.getString("list", "[]") ?: "[]"
        sp.edit().remove("list").apply()
        return s
    }
}

class DayDoneReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        DayDone.add(ctx, intent.getStringExtra("day") ?: java.time.LocalDate.now().toString(), id)
        DayAlarm.dismiss(ctx)
    }
}
