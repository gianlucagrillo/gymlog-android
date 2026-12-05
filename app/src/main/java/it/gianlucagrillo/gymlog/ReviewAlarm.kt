package it.gianlucagrillo.gymlog

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * Tuesday 12:30: Scout writes the weekly review at 09:00 (coach/review.json in the data repo) and the
 * page shows it on Today. The alarm is set again every time the app opens, so it survives a reboot as
 * soon as the app is used.
 */
object ReviewAlarm {
    private const val CHANNEL = "review"
    private const val NOTIF_ID = 300

    private fun pending(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(ctx, 3, Intent(ctx, ReviewAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun schedule(ctx: Context) {
        val zone = ZoneId.systemDefault()
        val now = java.time.ZonedDateTime.now(zone)
        var at = LocalDate.now(zone).with(TemporalAdjusters.nextOrSame(DayOfWeek.TUESDAY)).atTime(LocalTime.of(12, 30)).atZone(zone)
        if (!at.isAfter(now)) at = at.plusWeeks(1)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val ms = at.toInstant().toEpochMilli()
        if (android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pending(ctx))
        else
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pending(ctx))
    }

    fun fire(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Weekly review", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Tuesday: Scout's review of the past week"
        })
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(0xFFFB5607.toInt())
            .setContentTitle("Weekly review")
            .setContentText("Scout's look at last week is in Winter Arc")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { nm.notify(NOTIF_ID, n) } catch (_: SecurityException) {}
        schedule(ctx)
    }
}

class ReviewAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = ReviewAlarm.fire(ctx)
}
