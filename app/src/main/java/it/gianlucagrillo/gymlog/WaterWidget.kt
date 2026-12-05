package it.gianlucagrillo.gymlog

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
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
            WaterStore.add(ctx, intent.getDoubleExtra(EXTRA_DELTA, 0.0))
            updateAll(ctx)
        }
    }

    companion object {
        const val ACTION_ADD = "it.gianlucagrillo.gymlog.WATER_ADD"
        const val EXTRA_DELTA = "delta"

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            for (id in mgr.getAppWidgetIds(ComponentName(ctx, WaterWidget::class.java))) mgr.updateAppWidget(id, views(ctx))
        }

        private fun fmt(v: Double): String =
            if (v == Math.floor(v)) v.toInt().toString() else String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')

        private fun tap(ctx: Context, req: Int, delta: Double): PendingIntent =
            PendingIntent.getBroadcast(ctx, req, Intent(ctx, WaterWidget::class.java).setAction(ACTION_ADD).putExtra(EXTRA_DELTA, delta),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        fun views(ctx: Context): RemoteViews {
            val (total, target) = WaterStore.state(ctx)
            val pct = if (target > 0) min(100, (total / target * 100).roundToInt()) else 0
            val ok = target > 0 && total >= target
            return RemoteViews(ctx.packageName, R.layout.widget_water).apply {
                setTextViewText(R.id.w_val, fmt(total))
                setTextViewText(R.id.w_of, "/ " + fmt(target) + " L")
                setProgressBar(R.id.w_bar, 100, pct, false)
                setViewVisibility(R.id.w_bar, if (ok) View.GONE else View.VISIBLE)
                setViewVisibility(R.id.w_bar_ok, if (ok) View.VISIBLE else View.GONE)
                setOnClickPendingIntent(R.id.w_add, tap(ctx, 41, 0.5))
                setOnClickPendingIntent(R.id.w_less, tap(ctx, 42, -0.5))
                setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(ctx, 43,
                    Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
        }
    }
}
