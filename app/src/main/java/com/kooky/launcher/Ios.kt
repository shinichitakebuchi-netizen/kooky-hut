package com.kooky.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

// iPhone 風の部品を描く道具
object Ios {

    // iOS のアイコンの形（角がなめらかにつながる「スーパー楕円」）
    fun squircle(size: Float, inset: Float = 0f): Path {
        val p = Path()
        val r = size / 2f - inset
        val c = size / 2f
        val n = 5.0
        val steps = 96
        for (i in 0..steps) {
            val t = 2 * Math.PI * i / steps
            val ct = cos(t); val st = sin(t)
            val x = c + r * sign(ct) * abs(ct).pow(2.0 / n)
            val y = c + r * sign(st) * abs(st).pow(2.0 / n)
            if (i == 0) p.moveTo(x.toFloat(), y.toFloat()) else p.lineTo(x.toFloat(), y.toFloat())
        }
        p.close()
        return p
    }

    // アプリのアイコンを、iOS の形に切り抜いて描く
    fun appIcon(icon: Drawable?, sizePx: Int): Bitmap {
        val b = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val s = sizePx.toFloat()
        c.save()
        c.clipPath(squircle(s))
        if (icon is AdaptiveIconDrawable) {
            // 108dp のうち見える 72dp が四角いっぱいになるように、1.5倍に広げて描く
            val ext = (s * 0.25f).toInt()
            icon.background?.let { it.setBounds(-ext, -ext, sizePx + ext, sizePx + ext); it.draw(c) }
            icon.foreground?.let { it.setBounds(-ext, -ext, sizePx + ext, sizePx + ext); it.draw(c) }
        } else if (icon != null) {
            // 昔の形のアイコンは、白い板の上に少し小さく置く
            c.drawColor(Color.WHITE)
            val m = (s * 0.14f).toInt()
            icon.setBounds(m, m, sizePx - m, sizePx - m)
            icon.draw(c)
        }
        c.restore()
        return b
    }

    // 色付きの板に白い記号（設定など、Hut の中の項目用）
    fun glyphIcon(sizePx: Int, top: Int, bottom: Int, glyph: (Canvas, Float) -> Unit): Bitmap {
        val b = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val s = sizePx.toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, s, top, bottom, Shader.TileMode.CLAMP)
        c.drawPath(squircle(s), p)
        glyph(c, s)
        return b
    }

    // 歯車（「設定」アプリのような）
    fun gear(c: Canvas, s: Float, color: Int = Color.WHITE) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
        val cx = s / 2f; val cy = s / 2f
        val path = Path()
        val teeth = 12
        val ro = s * 0.34f; val ri = s * 0.28f
        for (i in 0 until teeth * 2) {
            val a1 = Math.PI * i / teeth
            val a2 = Math.PI * (i + 1) / teeth
            val r = if (i % 2 == 0) ro else ri
            val x1 = cx + r * cos(a1); val y1 = cy + r * sin(a1)
            val x2 = cx + r * cos(a2); val y2 = cy + r * sin(a2)
            if (i == 0) path.moveTo(x1.toFloat(), y1.toFloat()) else path.lineTo(x1.toFloat(), y1.toFloat())
            path.lineTo(x2.toFloat(), y2.toFloat())
        }
        path.close()
        path.addCircle(cx, cy, s * 0.13f, Path.Direction.CCW)
        path.fillType = Path.FillType.EVEN_ODD
        c.drawPath(path, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = s * 0.035f
        c.drawCircle(cx, cy, s * 0.2f, p)
    }

    // 虫めがね
    fun magnifier(c: Canvas, x: Float, y: Float, size: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; style = Paint.Style.STROKE; strokeWidth = size * 0.13f; strokeCap = Paint.Cap.ROUND
        }
        val r = size * 0.32f
        c.drawCircle(x + r + size * 0.06f, y + r + size * 0.06f, r, p)
        c.drawLine(x + size * 0.62f, y + size * 0.62f, x + size * 0.92f, y + size * 0.92f, p)
    }

    // 赤い丸の数字バッジ（通知の件数）
    fun badge(c: Canvas, right: Float, top: Float, count: Int, d: Float) {
        val txt = if (count > 99) "99+" else count.toString()
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = 13f * d; textAlign = Paint.Align.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val h = 22f * d
        val w = maxOf(h, tp.measureText(txt) + 12f * d)
        val r = RectF(right - w + 6f * d, top - 6f * d, right + 6f * d, top - 6f * d + h)
        val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF3B30") }
        c.drawRoundRect(r, h / 2, h / 2, bp)
        c.drawText(txt, r.centerX(), r.centerY() - (tp.descent() + tp.ascent()) / 2f, tp)
    }

    fun dp(ctx: Context, v: Float) = v * ctx.resources.displayMetrics.density
}
