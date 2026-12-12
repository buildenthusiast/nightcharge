package bg.solar.nightcharge.ui

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import bg.solar.nightcharge.R
import bg.solar.nightcharge.core.AppPrefs
import bg.solar.nightcharge.core.Planner
import bg.solar.nightcharge.core.pick
import bg.solar.nightcharge.data.Store
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** Уиджет на началния екран: SOC, слънце сега и целта за тази нощ. */
class SolarWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        ids.forEach { render(ctx, mgr, it) }
    }

    companion object {
        /** Обновява всички уиджети. Вика се, когато приложението вземе нови показания. */
        fun update(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, SolarWidget::class.java))
            ids.forEach { render(ctx, mgr, it) }
        }

        private fun render(ctx: Context, mgr: AppWidgetManager, id: Int) {
            val store = Store(ctx)
            AppPrefs.language = store.appPref("lang", "auto")
            AppPrefs.theme = store.appPref("theme", "auto")

            val live = store.lastLive()
            val pending = store.pending()
            val views = RemoteViews(ctx.packageName, R.layout.widget_solar)
            views.setTextViewText(R.id.widget_title, "Solar Enthusiast")
            views.setTextViewText(R.id.widget_soc, live?.let { "${it.first}%" } ?: "–")
            views.setTextViewText(R.id.widget_soc_label, "SOC")
            views.setTextViewText(R.id.widget_solar_now, live?.let { "${it.second.roundToInt()} W" } ?: "–")
            views.setTextViewText(R.id.widget_solar_label, pick("Слънце сега", "Solar now"))
            views.setTextViewText(
                R.id.widget_tonight,
                pending?.let { if (it.charge) pick("Тази нощ → ${it.targetSoc}%", "Tonight → ${it.targetSoc}%") else pick("Тази нощ без зареждане", "Tonight no grid charging") }
                    ?: pick("Още няма предложение", "No proposal yet"),
            )
            val updated = live?.let {
                Instant.ofEpochMilli(it.third).atZone(Planner.ZONE).format(DateTimeFormatter.ofPattern("HH:mm"))
            } ?: "–"
            views.setTextViewText(R.id.widget_updated, pick("обновено $updated", "updated $updated"))
            mgr.updateAppWidget(id, views)
        }
    }
}
