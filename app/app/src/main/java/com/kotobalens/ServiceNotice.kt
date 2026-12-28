package com.kotobalens

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.kotobalens.AppState.Conn

/** The notification that shows [NarratorService] is running, with its buttons. */
internal class ServiceNotice(private val ctx: Context) {
    private val startedAt = System.currentTimeMillis()

    fun createChannel() {
        val ch = NotificationChannel(CHANNEL, "Kotoba Lens", NotificationManager.IMPORTANCE_LOW)
        ch.description = "Shows that the narrator is running"
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    fun build(text: String): Notification {
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getService(ctx, 1,
            Intent(ctx, NarratorService::class.java).setAction(NarratorService.ACTION_PAUSE), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(ctx, 2,
            Intent(ctx, NarratorService::class.java).setAction(NarratorService.ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val capture = PendingIntent.getService(ctx, 3,
            Intent(ctx, NarratorService::class.java).setAction(NarratorService.ACTION_CAPTURE), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Kotoba Lens")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            // One fixed time and sort key, silent updates: the notification stays put in the shade
            // instead of jumping around and re-expanding whenever it (or another notification) updates.
            .setWhen(startedAt)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setSortKey("kotobalens")
            .setCategory(Notification.CATEGORY_SERVICE)
            .apply {
                // The same choices as the Home screen: while capturing, Pause/Resume and Stop capturing;
                // otherwise Start capturing. Only with the clip connected. Disconnect always.
                if (AppState.conn.value == Conn.READY) {
                    val capturing = AppState.capturing.value
                    if (capturing) addAction(Notification.Action.Builder(null,
                        if (AppState.paused.value) "Resume" else "Pause", pause).build())
                    addAction(Notification.Action.Builder(null, if (capturing) "Stop capturing" else "Start capturing", capture).build())
                }
                addAction(Notification.Action.Builder(null, "Disconnect", stop).build())
            }
            .build()
    }

    companion object { const val CHANNEL = "narrator" }
}
