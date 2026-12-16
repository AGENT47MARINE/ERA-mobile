package app.era.android

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The two home-screen widgets (PLAN.md §12): "Next for you" (one card, tap to open) and "Your taste" (top 3 tastes with
 * this week's trend). They read only the sealed snapshot BrainEngine writes; sensitive interests are never in it.
 */
class NextForYouWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = withContext(Dispatchers.IO) { BrainEngine.readSnapshot(context) }
        val next = snap?.optJSONObject("next")
        val suggest = snap?.optJSONObject("suggest")
        provideContent {
            GlanceTheme {
                Column(GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).padding(12.dp)
                    .clickable(actionStartActivity(open(context)))) {
                    Text(if (suggest != null) "ERA noticed" else "Next for you", style = TextStyle(fontSize = 12.sp, color = GlanceTheme.colors.secondary))
                    if (suggest != null) {
                        Text(suggest.optString("title"), maxLines = 3, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, color = GlanceTheme.colors.onSurface))
                        Text(suggest.optString("why"), maxLines = 2, style = TextStyle(fontSize = 12.sp, color = GlanceTheme.colors.onSurfaceVariant))
                    } else if (next == null) Text("Open ERA to see what's new.", style = TextStyle(fontSize = 14.sp, color = GlanceTheme.colors.onSurface))
                    else {
                        Text(next.optString("title"), maxLines = 3, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, color = GlanceTheme.colors.onSurface))
                        Text(next.optString("because"), maxLines = 2, style = TextStyle(fontSize = 12.sp, color = GlanceTheme.colors.onSurfaceVariant))
                    }
                }
            }
        }
    }
}

class YourTasteWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = withContext(Dispatchers.IO) { BrainEngine.readSnapshot(context) }
        val tastes = snap?.optJSONArray("tastes")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
        val interests = snap?.optJSONArray("interests")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        provideContent {
            GlanceTheme {
                Column(GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).padding(12.dp)
                    .clickable(actionStartActivity(open(context)))) {
                    Text("Your taste", style = TextStyle(fontSize = 12.sp, color = GlanceTheme.colors.secondary))
                    if (tastes.isEmpty() && interests.isEmpty()) Text("Share a few things to ERA and your tastes appear here.",
                        style = TextStyle(fontSize = 13.sp, color = GlanceTheme.colors.onSurface))
                    tastes.forEach { t -> Text("${t.optString("name")}  ${arrow(t)}", maxLines = 1,
                        style = TextStyle(fontSize = 14.sp, color = GlanceTheme.colors.onSurface)) }
                    if (tastes.isEmpty() && interests.isNotEmpty()) interests.forEach { Text(it, style = TextStyle(fontSize = 14.sp, color = GlanceTheme.colors.onSurface)) }
                }
            }
        }
    }

    private fun arrow(t: JSONObject) = when (t.optString("trend")) { "up" -> "↑ this week"; "quiet" -> "· quiet"; else -> "" }
}

private fun open(context: Context) = Intent(context, MainActivity::class.java).putExtra("tab", "FOR_YOU")
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

class NextForYouReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = NextForYouWidget() }
class YourTasteReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = YourTasteWidget() }
