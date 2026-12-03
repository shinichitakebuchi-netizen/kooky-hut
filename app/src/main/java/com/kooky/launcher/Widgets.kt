package com.kooky.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

// iPhone 風のウィジェット（板は Glass.Panel、中身をここで描く）
abstract class WidgetView(context: Context) : View(context) {
    var light = true
        set(v) { field = v; invalidate() }
    var font: Typeface = Typeface.DEFAULT
    protected val d = resources.displayMetrics.density
    protected val tp = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val pp = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val ink get() = if (light) Color.BLACK else Color.WHITE
    protected val sub get() = if (light) Color.parseColor("#8A8A8E") else Color.parseColor("#98989F")
    protected fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false,
                       align: Paint.Align = Paint.Align.LEFT) {
        tp.textSize = size * d; tp.color = color; tp.textAlign = align
        tp.typeface = Typeface.create(font, if (bold) Typeface.BOLD else Typeface.NORMAL)
        c.drawText(s, x, y, tp)
    }
}

// カレンダー（小）：赤い曜日、大きな日付、予定の行
class CalendarWidget(context: Context) : WidgetView(context) {
    override fun onDraw(c: Canvas) {
        val cal = Calendar.getInstance()
        val wd = SimpleDateFormat("EEEE", Locale.JAPANESE).format(cal.time)
        val p = 16f * d
        text(c, wd, p, p + 14f * d, 13f, Color.parseColor("#FF3B30"), bold = true)
        text(c, cal.get(Calendar.DAY_OF_MONTH).toString(), p - 2f * d, p + 66f * d, 50f, ink)
        text(c, "${cal.get(Calendar.MONTH) + 1}月", p, height - p - 22f * d, 13f, ink, bold = true)
        text(c, "今日の予定はありません", p, height - p, 12f, sub)
    }
}

// バッテリー（小）：緑の輪（20%以下は赤）、真ん中に数字、充電中は稲妻
class BatteryWidget(context: Context) : WidgetView(context) {
    var level = 100
        set(v) { field = v; invalidate() }
    var charging = false
        set(v) { field = v; invalidate() }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f - 8f * d
        val r = minOf(width, height) * 0.30f
        pp.style = Paint.Style.STROKE; pp.strokeWidth = 7f * d; pp.strokeCap = Paint.Cap.ROUND
        pp.color = if (light) Color.parseColor("#1F000000") else Color.parseColor("#2EFFFFFF")
        c.drawCircle(cx, cy, r, pp)
        pp.color = if (level <= 20 && !charging) Color.parseColor("#FF3B30") else Color.parseColor("#34C759")
        c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * level / 100f, false, pp)
        text(c, if (charging) "⚡" else "$level", cx, cy + 9f * d, if (charging) 22f else 24f, ink, bold = true, align = Paint.Align.CENTER)
        text(c, "$level%", cx, height - 16f * d, 13f, sub, align = Paint.Align.CENTER)
    }
}

// 時計（中）：大きな時刻と日付
class ClockWidget(context: Context) : WidgetView(context) {
    override fun onDraw(c: Canvas) {
        val now = Calendar.getInstance()
        val t = SimpleDateFormat("H:mm", Locale.JAPANESE).format(now.time)
        val dt = SimpleDateFormat("M月d日 EEEE", Locale.JAPANESE).format(now.time)
        val p = 18f * d
        text(c, dt, p, p + 16f * d, 14f, sub, bold = true)
        text(c, t, p - 2f * d, height - p, 64f, ink, bold = true)
    }
}
