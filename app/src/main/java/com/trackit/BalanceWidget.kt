package com.trackit

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.ColorUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BalanceWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        Store.init(c)
        ids.forEach { push(c, m, it) }
    }

    override fun onReceive(c: Context, i: Intent) {
        if (i.action == ACTION_TOGGLE) {
            val id = i.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
            val providerPackage = if (id != -1) {
                AppWidgetManager.getInstance(c).getAppWidgetInfo(id)?.provider?.packageName
            } else null
            if (id != -1 && providerPackage == c.packageName) {
                val p = c.getSharedPreferences("trackit_widget", Context.MODE_PRIVATE)
                p.edit().putBoolean("hd$id", !p.getBoolean("hd$id", false)).apply()
                Store.init(c)
                push(c, AppWidgetManager.getInstance(c), id)
            }
            return
        }
        super.onReceive(c, i)
    }

    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, newOptions: Bundle) {
        Store.init(c)
        push(c, m, id)
    }

    override fun onDeleted(c: Context, ids: IntArray) {
        val e = c.getSharedPreferences("trackit_widget", Context.MODE_PRIVATE).edit()
        ids.forEach { e.remove("bg$it").remove("al$it").remove("tg$it").remove("hd$it") }
        e.apply()
    }

    companion object {
        const val ACTION_TOGGLE = "com.trackit.WIDGET_TOGGLE"
        fun inkFor(bg: Int): Int = if (ColorUtils.calculateLuminance(bg) < 0.45) 0xFFF2EBDD.toInt() else 0xFF2A1F00.toInt()

        private fun push(c: Context, m: AppWidgetManager, id: Int) {
            val o = m.getAppWidgetOptions(id)
            val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 180).let { if (it <= 0) 180 else it }
            val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 90).let { if (it <= 0) 90 else it }
            m.updateAppWidget(id, build(c, id, w, h))
        }

        fun build(c: Context, id: Int, w: Int, h: Int): RemoteViews {
            val big = w >= 250 && h >= 150
            val small = !big && (w < 130 || h < 80)
            val v = RemoteViews(c.packageName, if (big) R.layout.widget_large else if (small) R.layout.widget_small else R.layout.widget_balance)
            val p = c.getSharedPreferences("trackit_widget", Context.MODE_PRIVATE)
            val bg = p.getInt("bg$id", 0xFFFFC53D.toInt())
            val al = p.getInt("al$id", 100)
            val ink = inkFor(bg)
            val tg = p.getBoolean("tg$id", false)
            val hidden = tg && p.getBoolean("hd$id", false)
            val inkC = if (hidden) 0 else ink
            v.setInt(R.id.w_bg, "setColorFilter", bg)
            v.setInt(R.id.w_bg, "setImageAlpha", if (hidden) 0 else al * 255 / 100)
            val cyc = Store.cycle.value
            val hide = Store.hideBal.value
            val now = System.currentTimeMillis()
            var amount = "Set up salary"
            var sub = "Open Track It!"
            var l1 = ""; var l2 = ""; var l3 = ""
            if (cyc != null) {
                val safe = Store.cycleLeft()
                val dl = cyc.takeIf { it.next > now }?.let { Math.ceil((it.next - now) / 86400000.0).toInt().coerceAtLeast(1) }
                if (hide) {
                    amount = "RM ••••"; sub = "Balance hidden"
                } else {
                    amount = rm(safe)
                    sub = "Balance ${rm(Store.cashLeft())}" + (if (dl != null && safe > 0) " · ${rm(safe / dl)}/day" else "")
                    l1 = "Balance ${rm(Store.cashLeft())}"
                    l2 = "Unpaid commitments ${rm(Store.unpaid())}"
                    val tr = Store.toReceive()
                    l3 = if (tr > 0.005) "To receive ${rm(tr)}" else if (cyc.next > 0) "Next salary ${SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(cyc.next))}" else ""
                }
            }
            val size = if (big) 38f else if (small) (w / 5f).coerceIn(16f, 26f) else (w / 7f).coerceIn(24f, 36f)
            v.setTextViewText(R.id.w_amount, amount)
            v.setTextColor(R.id.w_amount, inkC)
            v.setTextViewTextSize(R.id.w_amount, TypedValue.COMPLEX_UNIT_SP, size)
            v.setTextColor(R.id.w_title, inkC)
            if (!small) {
                v.setTextViewText(R.id.w_sub, sub)
                v.setTextColor(R.id.w_sub, inkC)
                v.setInt(R.id.w_cfg, "setColorFilter", ink)
                v.setInt(R.id.w_open, "setColorFilter", ink)
                v.setViewVisibility(R.id.w_cfg, if (hidden) View.INVISIBLE else View.VISIBLE)
                v.setViewVisibility(R.id.w_open, if (hidden) View.INVISIBLE else View.VISIBLE)
                v.setOnClickPendingIntent(R.id.w_open, PendingIntent.getActivity(c, 4004, Intent(c, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                v.setOnClickPendingIntent(R.id.w_cfg, PendingIntent.getActivity(c, 5000 + id,
                    Intent(c, WidgetConfigActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
            if (big) {
                listOf(R.id.w_l1 to l1, R.id.w_l2 to l2, R.id.w_l3 to l3).forEach { (rid, t) ->
                    v.setTextViewText(rid, t); v.setTextColor(rid, inkC)
                    v.setViewVisibility(rid, if (t.isBlank()) View.GONE else View.VISIBLE)
                }
            }
            v.setOnClickPendingIntent(R.id.w_root, if (tg) PendingIntent.getBroadcast(c, 6000 + id,
                Intent(c, BalanceWidget::class.java).setAction(ACTION_TOGGLE).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                else PendingIntent.getActivity(c, 4004, Intent(c, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            return v
        }

        fun refresh(c: Context) {
            val m = AppWidgetManager.getInstance(c)
            m.getAppWidgetIds(ComponentName(c, BalanceWidget::class.java)).forEach { push(c, m, it) }
        }
    }
}
