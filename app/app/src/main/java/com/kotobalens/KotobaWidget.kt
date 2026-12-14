package com.kotobalens

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * Home screen widget (optional: add it by long-pressing the home screen > Widgets > Kotoba Lens).
 * Shows the last sentence, and its buttons work without opening the app.
 */
class KotobaWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = update(ctx)

    companion object {
        private fun actionIntent(ctx: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getForegroundService(ctx, 100 + code,
                Intent(ctx, NarratorService::class.java).setAction(NarratorService.ACTION_DO).putExtra("what", action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        /** Redraws every Kotoba Lens widget with the latest sentence. */
        fun update(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, KotobaWidget::class.java))
            if (ids.isEmpty()) return
            val e = AppState.last.value
            val v = RemoteViews(ctx.packageName, R.layout.widget_kotoba)
            // Assistant answers have no Japanese: the answer itself is the big text
            val plain = e != null && e.ja.isBlank()
            v.setTextViewText(R.id.w_ja, if (e == null) "Kotoba Lens" else if (plain) e.en.ifBlank { e.note } else e.ja)
            v.setTextViewText(R.id.w_reading, if (e != null && !plain && e.reading != e.ja) e.reading else "")
            v.setTextViewText(R.id.w_en, if (e == null) (if (AppState.running.value) "Waiting for the first answer" else "Tap Look to start")
                else if (plain) "" else e.en)
            v.setTextViewText(R.id.w_pause, if (AppState.paused.value) "Resume" else "Pause")
            v.setOnClickPendingIntent(R.id.w_look, actionIntent(ctx, "describe", 1))
            v.setOnClickPendingIntent(R.id.w_repeat, actionIntent(ctx, "repeat", 2))
            v.setOnClickPendingIntent(R.id.w_pause, actionIntent(ctx, "pause", 3))
            v.setOnClickPendingIntent(R.id.w_ja, PendingIntent.getActivity(ctx, 0,
                Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            mgr.updateAppWidget(ids, v)
        }
    }
}
