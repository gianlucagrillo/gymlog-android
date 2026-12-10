package it.gianlucagrillo.gymlog

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The water widget (build 10). The page is the one that keeps the log: it tells the widget today's litres
 * and target (GymlogApp.water) and, when it opens, takes what was added on the widget in the meantime
 * (GymlogApp.takeWater → {date: litres}). Until then the widget shows the page's number plus its own taps.
 */
object WaterStore {
    private const val PREFS = "water"
    private fun p(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun today() = LocalDate.now().toString()
    private fun pending(ctx: Context): JSONObject = try { JSONObject(p(ctx).getString("pending", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }

    @Synchronized fun fromPage(ctx: Context, date: String, litres: Double, target: Double) {
        p(ctx).edit().putString("date", date).putFloat("base", litres.toFloat())
            .apply { if (target > 0) putFloat("target", target.toFloat()) }.apply()
    }

    /** Today's total and target, as the widget shows them. */
    @Synchronized fun state(ctx: Context): Pair<Double, Double> {
        val t = today()
        val base = if (p(ctx).getString("date", "") == t) p(ctx).getFloat("base", 0f).toDouble() else 0.0
        return Pair(max(0.0, base + pending(ctx).optDouble(t, 0.0)), p(ctx).getFloat("target", 3f).toDouble())
    }

    @Synchronized fun add(ctx: Context, delta: Double) {
        val t = today()
        val total = state(ctx).first
        val d = if (total + delta < 0) -total else delta
        if (d == 0.0) return
        val m = pending(ctx)
        m.put(t, m.optDouble(t, 0.0) + d)
        p(ctx).edit().putString("pending", m.toString()).apply()
    }

    /** When to drink: [[minute of the day, litres], …] from the page (5 Dec 2026). */
    @Synchronized fun setPlan(ctx: Context, date: String, json: String) {
        if (try { JSONArray(json); true } catch (_: Exception) { false }) p(ctx).edit().putString("plan", json).putString("planDate", date).apply()
    }

    /** The plan (today's, or the last one: the days are alike), as (minute, litres). */
    @Synchronized fun plan(ctx: Context): List<Pair<Int, Double>> {
        val a = try { JSONArray(p(ctx).getString("plan", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until a.length()).mapNotNull { i -> a.optJSONArray(i)?.let { Pair(it.optInt(0), it.optDouble(1)) } }
    }

    fun fmt(v: Double): String =
        if (v == Math.floor(v)) v.toInt().toString() else String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')

    fun frac(l: Double) = when (l) { 0.25 -> "¼"; 0.5 -> "½"; 0.75 -> "¾"; else -> fmt(l) }

    @Synchronized fun take(ctx: Context): String {
        val s = pending(ctx).toString()
        p(ctx).edit().putString("pending", "{}").apply()
        return s
    }
}

class WaterWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        for (id in ids) mgr.updateAppWidget(id, views(ctx))
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == ACTION_ADD) {
            val from = barOf(ctx)
            WaterStore.add(ctx, intent.getDoubleExtra(EXTRA_DELTA, 0.0))
            // logged from a notification's button: that notification has done its job
            if (intent.getBooleanExtra(EXTRA_DISMISS, false)) DayAlarm.dismiss(ctx)
            slide(ctx, from, goAsync())
        } else if (intent.action == ACTION_REFRESH) updateAll(ctx)
    }

    companion object {
        const val ACTION_ADD = "it.gianlucagrillo.gymlog.WATER_ADD"
        const val ACTION_REFRESH = "it.gianlucagrillo.gymlog.WATER_REFRESH"
        const val EXTRA_DELTA = "delta"
        const val EXTRA_DISMISS = "dismiss"

        private val ui by lazy { Handler(Looper.getMainLooper()) }
        private val SLIDE = Any()
        private const val FRAMES = 14
        private const val SLIDE_MS = 420L
        /** The bar's length on screen while it slides (‰ of the target), -1 when still. */
        private var shown = -1
        private val waiting = mutableListOf<BroadcastReceiver.PendingResult>()

        private fun barOf(ctx: Context): Int {
            val (total, target) = WaterStore.state(ctx)
            return if (target > 0) min(1000, (total / target * 1000).roundToInt()) else 0
        }

        /** After a tap (build 16): the number and the label change at once, the bar slides to its new length. */
        private fun slide(ctx: Context, from0: Int, done: BroadcastReceiver.PendingResult?) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, WaterWidget::class.java))
            val from = if (shown >= 0) shown else from0
            val to = barOf(ctx)
            ui.removeCallbacksAndMessages(SLIDE)
            done?.let { waiting.add(it) }
            if (ids.isEmpty() || from == to) { shown = -1; updateAll(ctx); finishWaiting(); return }
            for (id in ids) mgr.updateAppWidget(id, views(ctx, from))
            val start = SystemClock.uptimeMillis()
            for (i in 1..FRAMES) {
                ui.postAtTime({
                    if (i < FRAMES) {
                        val e = 1 - (1 - i.toDouble() / FRAMES).pow(3)
                        shown = (from + (to - from) * e).roundToInt()
                        val rv = RemoteViews(ctx.packageName, R.layout.widget_water)
                        rv.setProgressBar(R.id.w_bar, 1000, shown, false)
                        for (id in ids) mgr.partiallyUpdateAppWidget(id, rv)
                    } else { shown = -1; updateAll(ctx); finishWaiting() }
                }, SLIDE, start + SLIDE_MS * i / FRAMES)
            }
        }

        private fun finishWaiting() {
            waiting.forEach { try { it.finish() } catch (_: Exception) {} }
            waiting.clear()
        }

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, WaterWidget::class.java))
            for (id in ids) mgr.updateAppWidget(id, views(ctx))
            if (ids.isNotEmpty()) refreshAtNextDrink(ctx)
        }

        // the label changes at each drink of the plan, at 21:00 and at midnight: wake the widget then
        private fun refreshAtNextDrink(ctx: Context) {
            val now = LocalTime.now().let { it.hour * 60 + it.minute }
            val marks = WaterStore.plan(ctx).map { it.first } + listOf(SIPS, 24 * 60)
            val next = marks.filter { it > now }.minOrNull() ?: (24 * 60)
            val at = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).plusMinutes(next.toLong()).toInstant().toEpochMilli() + 5000
            val pi = PendingIntent.getBroadcast(ctx, 44, Intent(ctx, WaterWidget::class.java).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).set(AlarmManager.RTC, at, pi)
        }

        private const val SIPS = 21 * 60
        private const val CREAM = 0xFFEADCC8.toInt()
        private const val ORANGE = 0xFFFB5607.toInt()
        private const val GREY = 0xFF9C9384.toInt()

        private fun frac(l: Double) = WaterStore.frac(l)

        /** The +½ L button of a notification: logs the drink like the widget, then closes the notification. */
        fun addIntent(ctx: Context, litres: Double): PendingIntent =
            PendingIntent.getBroadcast(ctx, 45, Intent(ctx, WaterWidget::class.java).setAction(ACTION_ADD)
                .putExtra(EXTRA_DELTA, litres).putExtra(EXTRA_DISMISS, true),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        /** What the label says: done, behind, sips only, or the next drink. */
        private fun label(total: Double, target: Double, plan: List<Pair<Int, Double>>): Pair<String, Int> {
            val now = LocalTime.now().let { it.hour * 60 + it.minute }
            val aim = plan.filter { it.first <= now }.sumOf { it.second }
            val next = plan.filter { it.first > now }.minByOrNull { it.first }
            val behind = Math.round((aim - total) * 4) / 4.0
            return when {
                target > 0 && total >= target -> Pair("DONE FOR TODAY", CREAM)
                // late in the evening, catching up would cost sleep
                now >= SIPS -> Pair("SIPS ONLY NOW", GREY)
                behind >= 0.5 -> Pair(frac(behind) + " L BEHIND", ORANGE)
                next != null -> Pair("NEXT " + frac(next.second) + " L · " + String.format(Locale.US, "%02d:%02d", next.first / 60, next.first % 60), CREAM)
                else -> Pair("WATER", CREAM)
            }
        }

        private fun fmt(v: Double) = WaterStore.fmt(v)

        private fun tap(ctx: Context, req: Int, delta: Double): PendingIntent =
            PendingIntent.getBroadcast(ctx, req, Intent(ctx, WaterWidget::class.java).setAction(ACTION_ADD).putExtra(EXTRA_DELTA, delta),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        /** [bar] set: the bar is sliding and shows that length (‰); the full cream bar waits for the end. */
        fun views(ctx: Context, bar: Int? = null): RemoteViews {
            val (total, target) = WaterStore.state(ctx)
            val plan = WaterStore.plan(ctx)
            val pm = if (target > 0) min(1000, (total / target * 1000).roundToInt()) else 0
            val ok = target > 0 && total >= target && bar == null
            val now = LocalTime.now().let { it.hour * 60 + it.minute }
            val aim = plan.filter { it.first <= now }.sumOf { it.second }
            val (lab, col) = label(total, target, plan)
            return RemoteViews(ctx.packageName, R.layout.widget_water).apply {
                setTextViewText(R.id.w_lab, lab)
                setTextColor(R.id.w_lab, col)
                setProgressBar(R.id.w_pace, 1000, if (target > 0) min(1000, (aim / target * 1000).roundToInt()) else 0, false)
                setTextViewText(R.id.w_val, fmt(total))
                setTextViewText(R.id.w_of, "/ " + fmt(target) + " L")
                setProgressBar(R.id.w_bar, 1000, bar ?: pm, false)
                setViewVisibility(R.id.w_bar, if (ok) View.GONE else View.VISIBLE)
                setViewVisibility(R.id.w_bar_ok, if (ok) View.VISIBLE else View.GONE)
                // a quarter litre at a time, like the app's tile (build 19); the notifications' button stays at ½ L
                setOnClickPendingIntent(R.id.w_add, tap(ctx, 41, 0.25))
                setOnClickPendingIntent(R.id.w_less, tap(ctx, 42, -0.25))
                // the root is @android:id/background: on Android 12+ the widget grows into the app when tapped
                setOnClickPendingIntent(android.R.id.background, PendingIntent.getActivity(ctx, 43,
                    Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
        }
    }
}
