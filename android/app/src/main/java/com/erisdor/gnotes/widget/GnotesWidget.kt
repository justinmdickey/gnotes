package com.erisdor.gnotes.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.erisdor.gnotes.MainActivity
import com.erisdor.gnotes.data.LaunchActions

/** Two big buttons on the home screen: a new note, and today's note. Needs no data, so it never shows stale words. */
class GnotesWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            Row(GlanceModifier.fillMaxSize().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(context, "New note", LaunchActions.NEW_NOTE, Color(0xFF3584E4), Color.White, GlanceModifier.defaultWeight())
                Spacer(GlanceModifier.width(6.dp))
                Button(context, "Today", LaunchActions.TODAY, Color(0xFFE5A50A), Color(0xFF241F00), GlanceModifier.defaultWeight())
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun Button(context: Context, label: String, action: String, bg: Color, fg: Color, modifier: GlanceModifier) {
        val intent = Intent(context, MainActivity::class.java).setAction(action)
        Box(
            modifier.fillMaxWidth().height(48.dp).cornerRadius(16.dp).background(ColorProvider(bg)).clickable(actionStartActivity(intent)),
            contentAlignment = Alignment.Center,
        ) { Text(label, style = TextStyle(color = ColorProvider(fg), fontSize = 15.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)) }
    }
}

class GnotesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = GnotesWidget()
}
