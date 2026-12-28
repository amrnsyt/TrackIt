package com.trackit

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class WidgetConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val id = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        val widgetInfo = if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
            AppWidgetManager.getInstance(this).getAppWidgetInfo(id)
        } else null
        if (widgetInfo?.provider?.packageName != packageName) { finish(); return }
        Store.init(this)
        val p = getSharedPreferences("trackit_widget", Context.MODE_PRIVATE)
        setContent {
            TrackItTheme(Store.theme.value) {
                ConfigScreen(p.getInt("bg$id", 0xFFFFC53D.toInt()), p.getInt("al$id", 100), p.getBoolean("tg$id", false)) { bg, al, tg ->
                    p.edit().putInt("bg$id", bg).putInt("al$id", al).putBoolean("tg$id", tg).putBoolean("hd$id", false).apply()
                    BalanceWidget.refresh(this)
                    setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                    finish()
                }
            }
        }
    }
}

private val swatches = listOf(0xFFFFC53D, 0xFFF0EEEA, 0xFFFFFFFF, 0xFFF6D5CC, 0xFFDCD6FA, 0xFFD3E8CF, 0xFF80D5D6, 0xFF26221D, 0xFF000000).map { it.toInt() }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConfigScreen(initialBg: Int, initialAlpha: Int, initialToggle: Boolean, onSave: (Int, Int, Boolean) -> Unit) {
    var bg by remember { mutableIntStateOf(initialBg) }
    var al by remember { mutableFloatStateOf(initialAlpha / 100f) }
    var tg by remember { mutableStateOf(initialToggle) }
    val ink = Color(BalanceWidget.inkFor(bg))
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { pad ->
        Column(Modifier.padding(pad).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text("Widget style", style = MaterialTheme.typography.headlineLarge)
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(16.dp)) {
                Surface(color = Color(bg).copy(alpha = al), shape = RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp)) {
                        Text("Safe to spend", color = ink, fontSize = 12.sp)
                        Text("RM 1,234.00", color = ink, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                        Text("Balance RM 1,560.00 · RM 90.00/day", color = ink, fontSize = 12.sp)
                    }
                }
            }
            Text("Colour", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                swatches.forEach { c ->
                    Box(Modifier.size(46.dp).clip(CircleShape).background(Color(c))
                        .border(if (c == bg) 3.dp else 1.dp, if (c == bg) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                        .clickable { bg = c })
                }
            }
            Text("Transparency", style = MaterialTheme.typography.titleMedium)
            Slider(value = al, onValueChange = { al = it }, valueRange = 0.1f..1f)
            Text("Opacity ${(al * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Tap to hide or show", style = MaterialTheme.typography.titleMedium)
                    Text("Tap the widget to make it invisible, tap again to bring it back. Use the small open icon in the corner to open the app.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(tg, { tg = it })
            }
            Spacer(Modifier.weight(1f))
            PrimaryButton("Save") { onSave(bg, (al * 100).toInt(), tg) }
        }
    }
}
