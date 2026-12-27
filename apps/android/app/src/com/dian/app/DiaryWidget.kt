package com.dian.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

internal const val WRITE_NOW = "com.dian.app.WRITE_NOW"

class DiaryWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val intent =
            Intent(context, MainActivity::class.java)
                .setAction(WRITE_NOW)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val action = PendingIntent.getActivity(context, 0, intent, flags)
        val views = RemoteViews(context.packageName, R.layout.diary_widget)
        views.setOnClickPendingIntent(R.id.diary_capture, action)
        manager.updateAppWidget(ids, views)
    }
}
