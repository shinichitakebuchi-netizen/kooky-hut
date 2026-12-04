package com.kooky.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

// ロック画面の時計（iOS 26 風）
//  ・縦に伸ばせる（stretch）。編集中は右下のつまみ／下のふちを引っぱって伸ばす
//  ・ふつうの文字と、ガラス（半透明＋光るふち）を選べる
//  ・奥行き：写真から切り抜いた人物（fg）を時計の上に重ねて、時計が人の後ろに回り込んで見える
class LockClock(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    var text = "0:00"
        set(v) { if (field != v) { field = v; requestLayout(); invalidate() } }
    var face: Typeface = Typeface.DEFAULT_BOLD
        set(v) { field = v; requestLayout(); invalidate() }
    var color = Color.WHITE
        set(v) { field = v; invalidate() }
    var sizePx = 96f * d
        set(v) { field = v; requestLayout(); invalidate() }
    var stretch = 1f
        set(v) { field = v.coerceIn(MIN, MAX); requestLayout(); invalidate() }
    var glass = false
        set(v) { field = v; invalidate() }
    var editMode = false
        set(v) { field = v; invalidate() }

    // 奥行き用：切り抜いた人物と、それをこの時計の上に合わせる行列（呼ぶ側が計算）
    var fg: Bitmap? = null
    var fgMatrix: (() -> Matrix?)? = null
    var fgFilter: ColorFilter? = null

    var onTap: (() -> Unit)? = null
    var onStretch: ((Float) -> Unit)? = null   // 指を離したとき

    companion object { const val MIN = 1f; const val MAX = 2.6f }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val r = Rect()
    private val padH get() = 12 * d
    private val padV get() = 10 * d

    // 数字の高さ（ふちの上から下まで）
    private fun digitH(): Float {
        p.typeface = face; p.textSize = sizePx; p.letterSpacing = -0.03f
        p.getTextBounds("0123456789", 0, 10, r)
        return r.height().toFloat()
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val dh = digitH()
        val w = (p.measureText(text) + padH * 2).toInt()
        val h = (dh * stretch + padV * 2).toInt()
        setMeasuredDimension(resolveSize(w, wSpec), h)
    }

    override fun onDraw(c: Canvas) {
        val dh = digitH()
        p.textAlign = Paint.Align.CENTER
        val cx = width / 2f
        c.save()
        c.translate(cx, padV + dh * stretch)
        c.scale(1f, stretch)
        if (glass) {
            // ガラス：うすい白の中身＋上が明るいグラデ、ふちに光る線
            p.style = Paint.Style.FILL; p.shader = null
            p.color = Color.argb(70, Color.red(color), Color.green(color), Color.blue(color))
            p.setShadowLayer(6 * d, 0f, 1.5f * d, Color.argb(40, 0, 0, 0))
            c.drawText(text, 0f, 0f, p)
            p.clearShadowLayer()
            p.shader = LinearGradient(0f, -dh, 0f, 0f, Color.argb(120, 255, 255, 255), Color.argb(10, 255, 255, 255), Shader.TileMode.CLAMP)
            c.drawText(text, 0f, 0f, p)
            p.shader = LinearGradient(0f, -dh, 0f, 0f, Color.argb(235, 255, 255, 255), Color.argb(120, 255, 255, 255), Shader.TileMode.CLAMP)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.3f * d / stretch.coerceAtLeast(1f)
            c.drawText(text, 0f, 0f, p)
            p.shader = null; p.style = Paint.Style.FILL
        } else {
            p.style = Paint.Style.FILL; p.shader = null; p.color = color
            p.setShadowLayer(10 * d, 0f, 0f, Color.argb(45, 0, 0, 0))
            c.drawText(text, 0f, 0f, p)
            p.clearShadowLayer()
        }
        c.restore()
        // 奥行き：人物を時計の上に重ねる
        val b = fg
        val m = fgMatrix?.invoke()
        if (b != null && m != null && !b.isRecycled) {
            fgPaint.colorFilter = fgFilter
            c.drawBitmap(b, m, fgPaint)
        }
        if (editMode) {
            // 右下のつまみ（引っぱると縦に伸びる）
            val rad = 16 * d
            val o = 5 * d
            val rect = RectF(width - o - rad * 2, height - o - rad * 2, width - o, height - o)
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            p.strokeWidth = 4.5f * d; p.color = Color.argb(240, 255, 255, 255)
            c.drawArc(rect, 5f, 80f, false, p)
            p.style = Paint.Style.FILL
        }
    }

    private var dragging = false
    private var sx = 0f; private var sy = 0f
    private var lastSnap = 0

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editMode) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sx = e.x; sy = e.y
                // 下のふち（下 40dp）か右下をつかんだら伸ばす
                dragging = e.y > height - 40 * d || (e.x > width - 56 * d && e.y > height * 0.55f)
                if (dragging) parent?.requestDisallowInterceptTouchEvent(true)
                lastSnap = (stretch * 10).toInt()
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                val dh = digitH()
                if (dh > 0) {
                    stretch = (e.y - padV) / dh
                    val snap = (stretch * 10).toInt()
                    if (snap != lastSnap) { lastSnap = snap; if (snap % 3 == 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) onStretch?.invoke(stretch)
                else if (abs(e.x - sx) < 12 * d && abs(e.y - sy) < 12 * d) onTap?.invoke()
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> { if (dragging) onStretch?.invoke(stretch); dragging = false }
        }
        return true
    }
}
