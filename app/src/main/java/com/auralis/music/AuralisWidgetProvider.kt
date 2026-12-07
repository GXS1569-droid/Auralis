package com.auralis.music

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken

class AuralisWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { id -> updateWidget(context, manager, id) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PLAY_PAUSE) {
            super.onReceive(context, intent)
            return
        }
        val pendingResult = goAsync()
        val token = SessionToken(context, ComponentName(context, MusicPlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            try {
                val controller = future.get()
                if (controller.isPlaying) controller.pause() else controller.play()
                MediaController.releaseFuture(future)
            } catch (_: Exception) {
                try { MediaController.releaseFuture(future) } catch (_: Exception) {}
            } finally {
                pendingResult.finish()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun updateWidget(context: Context, manager: AppWidgetManager, widgetId: Int) {
        val views = RemoteViews(context.packageName, R.layout.auralis_widget)
        val preferences = context.getSharedPreferences("auralis_preferences", Context.MODE_PRIVATE)
        val title = preferences.getString("widget_track_title", null)
        views.setTextViewText(R.id.widget_track, title ?: "Your music, your space")
        val isPlaying = preferences.getBoolean("widget_is_playing", false)
        views.setTextViewText(R.id.widget_play, if (isPlaying) "PAUSE" else "PLAY")
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            context, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val toggleIntent = Intent(context, AuralisWidgetProvider::class.java).setAction(ACTION_PLAY_PAUSE)
        val togglePendingIntent = PendingIntent.getBroadcast(
            context, 1, toggleIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.widget_open, openPendingIntent)
        views.setOnClickPendingIntent(R.id.widget_play, togglePendingIntent)
        manager.updateAppWidget(widgetId, views)
    }

    companion object {
        const val ACTION_PLAY_PAUSE = "com.auralis.music.WIDGET_PLAY_PAUSE"
    }
}
