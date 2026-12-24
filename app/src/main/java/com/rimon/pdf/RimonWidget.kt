package com.rimon.pdf

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews

/** Home-screen widget: scan, open, and the last files. */
class RimonWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, m: AppWidgetManager, ids: IntArray) { ids.forEach { m.updateAppWidget(it, build(ctx)) } }

    companion object {
        fun refresh(ctx: Context) {
            try {
                val m = AppWidgetManager.getInstance(ctx) ?: return
                val ids = m.getAppWidgetIds(ComponentName(ctx, RimonWidget::class.java))
                if (ids.isNotEmpty()) m.updateAppWidget(ids, build(ctx))
            } catch (e: Exception) { }
        }

        private fun open(ctx: Context, code: Int, action: String, data: Uri? = null) = PendingIntent.getActivity(ctx, code,
            Intent(ctx, MainActivity::class.java).setAction(action).setData(data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        fun build(ctx: Context): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget)
            v.setTextViewText(R.id.w_scan_t, ctx.getString(R.string.scan)); v.setTextViewText(R.id.w_open_t, ctx.getString(R.string.open_pdf))
            v.setOnClickPendingIntent(R.id.w_scan, open(ctx, 11, MainActivity.ACTION_SCAN))
            v.setOnClickPendingIntent(R.id.w_open, open(ctx, 12, MainActivity.ACTION_OPEN))
            // names of protected files never appear outside the app
            val files = if (Prefs.appLock) emptyList() else Prefs.recents().filter { !Prefs.isLocked(it.uri) }.take(3)
            val rows = listOf(R.id.w_r1, R.id.w_r2, R.id.w_r3)
            rows.forEachIndexed { i, id ->
                val f = files.getOrNull(i)
                v.setViewVisibility(id, if (f == null) View.GONE else View.VISIBLE)
                if (f != null) { v.setTextViewText(id, f.name); v.setOnClickPendingIntent(id, open(ctx, 20 + i, MainActivity.ACTION_RECENT, Uri.parse(f.uri))) }
            }
            v.setViewVisibility(R.id.w_empty, if (files.isEmpty()) View.VISIBLE else View.GONE)
            v.setTextViewText(R.id.w_empty, ctx.getString(if (Prefs.appLock) R.string.widget_locked else R.string.no_recent))
            return v
        }
    }
}
