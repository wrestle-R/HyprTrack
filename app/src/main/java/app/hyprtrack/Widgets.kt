package app.hyprtrack

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

fun openPage(context: Context, page: String): PendingIntent =
    PendingIntent.getActivity(context, page.hashCode(),
        Intent(context, MainActivity::class.java).putExtra("page", page)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

open class TodayWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        refreshAsync(context)
    override fun onDisabled(context: Context) = context.tracker.reschedule()
}
class FocusWidget : TodayWidget()

fun duration(ms: Long): String {
    val m = ms / MINUTE
    return when {
        ms in 1L until MINUTE -> "<1m"
        m < 60 -> "${m}m"
        m % 60 == 0L -> "${m / 60}h"
        else -> "${m / 60}h ${m % 60}m"
    }
}
fun clock(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("h:mm a"))

private val kinds = listOf(TodayWidget::class.java, FocusWidget::class.java)
fun widgetsInstalled(context: Context): Boolean = kinds.any {
    AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, it)).isNotEmpty()
}

fun updateWidgets(context: Context, snapshot: State) {
    val manager = AppWidgetManager.getInstance(context)
    for (kind in kinds) {
        val ids = manager.getAppWidgetIds(ComponentName(context,kind))
        if (ids.isEmpty()) continue
        val focus = kind == FocusWidget::class.java
        val views = RemoteViews(context.packageName, R.layout.summary)
        val timer = snapshot.timer
        views.setTextViewText(R.id.widget_title, if (focus) "Focus" else "Screen time")
        views.setTextViewText(R.id.value, when {
            focus && timer != null -> "Until " + clock(timer.started + timer.duration)
            focus -> duration(snapshot.current.focusMs)
            !snapshot.allowed -> "Set up"
            else -> duration(snapshot.current.total)
        })
        views.setTextViewText(R.id.caption, when {
            focus && timer != null -> "Session in progress"
            focus -> "Today · Start a session"
            !snapshot.allowed -> "Allow Usage Access"
            snapshot.updated > 0 -> "Today · " + clock(snapshot.updated)
            else -> "Open HyprTrack"
        })
        views.setOnClickPendingIntent(R.id.widget, openPage(context, if (focus) FOCUS else TODAY))
        manager.updateAppWidget(ids,views)
    }
}
