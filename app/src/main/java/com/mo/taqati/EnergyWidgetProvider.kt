package com.mo.taqati

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.util.Date
import java.util.Locale

/**
 * Home screen widget: a battery filled to the current energy score, the score number,
 * an arrow with today's change since the first reading after waking, and the last update time.
 */
class EnergyWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, build(context))
        EnergyRefreshWorker.enqueue(context)
    }

    override fun onEnabled(context: Context) {
        EnergyRefreshWorker.enqueue(context)
        EnergyRefreshWorker.schedulePeriodic(context)
    }

    companion object {
        private const val GREEN = 0xFF4FD19B.toInt()
        private const val ORANGE = 0xFFF0B349.toInt()
        private const val RED = 0xFFFF7B72.toInt()
        private const val MUTED = 0xFFA4A7AF.toInt()

        fun refresh(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, EnergyWidgetProvider::class.java))
                for (id in ids) manager.updateAppWidget(id, build(context))
            } catch (_: Exception) {
            }
        }

        fun build(context: Context): RemoteViews {
            val store = TaqatiStore(context)
            val views = RemoteViews(context.packageName, R.layout.widget_energy)
            val score = store.lastScore()
            val known = score >= 0

            views.setTextViewText(R.id.w_score, if (known) score.toString() else "--")
            views.setTextColor(R.id.w_score, if (!known) MUTED else if (score >= 65) GREEN else if (score >= 40) ORANGE else RED)

            // Battery: three bars of the level colours, only the matching one is shown.
            val level = when {
                !known -> R.id.bat_green
                score >= 65 -> R.id.bat_green
                score >= 40 -> R.id.bat_orange
                else -> R.id.bat_red
            }
            for (bar in intArrayOf(R.id.bat_green, R.id.bat_orange, R.id.bat_red)) {
                views.setViewVisibility(bar, if (bar == level) View.VISIBLE else View.GONE)
            }
            views.setProgressBar(level, 100, if (known) score else 0, false)

            val base = store.baselineScore()
            if (known && base >= 0) {
                val d = score - base
                views.setTextViewText(R.id.w_delta,
                    if (d > 0) "▲ +$d" else if (d < 0) "▼ $d" else "— 0")
                views.setTextColor(R.id.w_delta, if (d > 0) GREEN else if (d < 0) RED else MUTED)
                views.setViewVisibility(R.id.w_since, View.VISIBLE)
            } else {
                views.setTextViewText(R.id.w_delta, "—")
                views.setTextColor(R.id.w_delta, MUTED)
                views.setViewVisibility(R.id.w_since, View.GONE)
            }

            val t = store.lastTime()
            val time = if (t > 0) SimpleDateFormat("HH:mm", Locale.US).format(Date(t)) else "--:--"
            views.setTextViewText(R.id.w_time,
                if (store.liveRead()) context.getString(R.string.widget_updated, time)
                else context.getString(R.string.widget_cached, time))
            views.setViewVisibility(R.id.w_hint, if (store.liveRead()) View.GONE else View.VISIBLE)

            val intent = Intent(context, MainActivity::class.java)
            val pending = PendingIntent.getActivity(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.widget_root, pending)
            return views
        }
    }
}
