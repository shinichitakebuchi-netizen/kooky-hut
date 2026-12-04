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
    fun appIcon(icon: Drawable?, sizePx: Int, shine: Boolean = false): Bitmap {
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
        if (shine) shine(c, s)
        return b
    }

    // iOS 26〜27 の、ふちに光が当たったアイコン
    //  ・左上と右下のふちが明るく光る（ガラスのふちのハイライト）
    //  ・上のほうにうっすらツヤ
    //  ・いちばん外側にごく細い影の線（白いアイコンでも形が分かる）
    fun shine(c: Canvas, s: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val shape = squircle(s)
        // ツヤ
        c.save(); c.clipPath(shape)
        p.shader = LinearGradient(0f, 0f, 0f, s * 0.55f, Color.argb(60, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, s, s, p)
        // 下のふちに、ほんのり影（立体感）
        p.shader = LinearGradient(0f, s * 0.78f, 0f, s, Color.argb(0, 0, 0, 0), Color.argb(28, 0, 0, 0), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, s, s, p)
        c.restore()
        // ふちの光
        val w = s * 0.026f
        p.style = Paint.Style.STROKE; p.strokeWidth = w
        p.shader = LinearGradient(0f, 0f, s, s,
            intArrayOf(Color.argb(235, 255, 255, 255), Color.argb(90, 255, 255, 255), Color.argb(0, 255, 255, 255), Color.argb(70, 255, 255, 255), Color.argb(190, 255, 255, 255)),
            floatArrayOf(0f, 0.22f, 0.5f, 0.78f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(squircle(s, w / 2 + s * 0.006f), p)
        // 外側の細い線
        p.shader = null; p.strokeWidth = s * 0.008f; p.color = Color.argb(38, 0, 0, 0)
        c.drawPath(squircle(s, s * 0.004f), p)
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
        shine(c, s)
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


    // アイコンの地の色（開くときに広がる板の色に使う）：ふちの近くを何か所か拾って平均
    fun iconBg(b: Bitmap): Int {
        val s = b.width
        val pts = listOf(0.5f to 0.14f, 0.14f to 0.5f, 0.86f to 0.5f, 0.5f to 0.86f, 0.25f to 0.25f, 0.75f to 0.75f)
        var r = 0; var g = 0; var bl = 0; var n = 0
        for ((x, y) in pts) {
            val c = b.getPixel((s * x).toInt().coerceIn(0, s - 1), (s * y).toInt().coerceIn(0, s - 1))
            if (Color.alpha(c) < 200) continue
            r += Color.red(c); g += Color.green(c); bl += Color.blue(c); n++
        }
        return if (n == 0) Color.WHITE else Color.rgb(r / n, g / n, bl / n)
    }

    // メニューや設定の行に添える小さな記号（線で描く）
    fun glyph(c: Canvas, type: String, l: Float, t: Float, s: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; style = Paint.Style.STROKE; strokeWidth = s * 0.085f
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val cx = l + s / 2; val cy = t + s / 2
        when (type) {
            "grid" -> { // ホーム画面を編集（小さな四角が4つ）
                val q = s * 0.36f; val g = s * 0.1f; val o = (s - q * 2 - g) / 2
                for (i in 0..1) for (j in 0..1) {
                    val x = l + o + i * (q + g); val y = t + o + j * (q + g)
                    c.drawRoundRect(x, y, x + q, y + q, q * 0.3f, q * 0.3f, p)
                }
            }
            "info" -> { c.drawCircle(cx, cy, s * 0.42f, p); c.drawLine(cx, cy - s * 0.02f, cx, cy + s * 0.2f, p); c.drawCircle(cx, cy - s * 0.17f, s * 0.05f, f) }
            "minus" -> { c.drawCircle(cx, cy, s * 0.42f, p); c.drawLine(cx - s * 0.18f, cy, cx + s * 0.18f, cy, p) }
            "check" -> {
                val path = Path()
                path.moveTo(l + s * 0.2f, t + s * 0.52f); path.lineTo(l + s * 0.42f, t + s * 0.74f); path.lineTo(l + s * 0.82f, t + s * 0.26f)
                p.strokeWidth = s * 0.11f; c.drawPath(path, p)
            }
            "mic" -> {
                c.drawRoundRect(cx - s * 0.13f, t + s * 0.1f, cx + s * 0.13f, t + s * 0.58f, s * 0.13f, s * 0.13f, p)
                c.drawArc(cx - s * 0.26f, t + s * 0.3f, cx + s * 0.26f, t + s * 0.72f, 0f, 180f, false, p)
                c.drawLine(cx, t + s * 0.72f, cx, t + s * 0.88f, p)
            }
            "brush" -> {
                // 編集メニュー用（ペン先）
                val path = Path()
                path.moveTo(l + s * 0.78f, t + s * 0.14f); path.lineTo(l + s * 0.86f, t + s * 0.22f)
                path.lineTo(l + s * 0.48f, t + s * 0.62f); path.lineTo(l + s * 0.38f, t + s * 0.52f); path.close()
                c.drawPath(path, p)
                val tip = Path()
                tip.moveTo(l + s * 0.36f, t + s * 0.56f); tip.quadTo(l + s * 0.2f, t + s * 0.58f, l + s * 0.16f, t + s * 0.86f)
                tip.quadTo(l + s * 0.42f, t + s * 0.82f, l + s * 0.45f, t + s * 0.65f); tip.close()
                c.drawPath(tip, f)
            }
            "plus" -> { c.drawLine(cx - s * 0.3f, cy, cx + s * 0.3f, cy, p); c.drawLine(cx, cy - s * 0.3f, cx, cy + s * 0.3f, p) }
            "pencil" -> {
                val path = Path()
                path.moveTo(l + s * 0.2f, t + s * 0.8f); path.lineTo(l + s * 0.24f, t + s * 0.62f)
                path.lineTo(l + s * 0.68f, t + s * 0.18f); path.lineTo(l + s * 0.82f, t + s * 0.32f)
                path.lineTo(l + s * 0.38f, t + s * 0.76f); path.close()
                c.drawPath(path, p)
            }
            "trash" -> {
                c.drawLine(l + s * 0.18f, t + s * 0.26f, l + s * 0.82f, t + s * 0.26f, p)
                c.drawLine(l + s * 0.4f, t + s * 0.14f, l + s * 0.6f, t + s * 0.14f, p)
                val path = Path(); path.moveTo(l + s * 0.26f, t + s * 0.26f); path.lineTo(l + s * 0.3f, t + s * 0.86f)
                path.lineTo(l + s * 0.7f, t + s * 0.86f); path.lineTo(l + s * 0.74f, t + s * 0.26f); c.drawPath(path, p)
            }
            "gear" -> { c.drawCircle(cx, cy, s * 0.14f, p); for (i in 0 until 8) { val a = Math.PI * i / 4
                c.drawLine(cx + (s * 0.26f * cos(a)).toFloat(), cy + (s * 0.26f * sin(a)).toFloat(), cx + (s * 0.42f * cos(a)).toFloat(), cy + (s * 0.42f * sin(a)).toFloat(), p) }
                c.drawCircle(cx, cy, s * 0.27f, p) }
            "bell" -> {
                val path = Path(); path.moveTo(l + s * 0.2f, t + s * 0.72f); path.quadTo(l + s * 0.28f, t + s * 0.6f, l + s * 0.28f, t + s * 0.44f)
                path.quadTo(l + s * 0.3f, t + s * 0.16f, cx, t + s * 0.16f); path.quadTo(l + s * 0.7f, t + s * 0.16f, l + s * 0.72f, t + s * 0.44f)
                path.quadTo(l + s * 0.72f, t + s * 0.6f, l + s * 0.8f, t + s * 0.72f); path.close(); c.drawPath(path, p)
                c.drawLine(cx - s * 0.08f, t + s * 0.86f, cx + s * 0.08f, t + s * 0.86f, p)
            }
            "sun" -> { c.drawCircle(cx, cy, s * 0.17f, f); for (i in 0 until 8) { val a = Math.PI * i / 4
                c.drawLine(cx + (s * 0.29f * cos(a)).toFloat(), cy + (s * 0.29f * sin(a)).toFloat(), cx + (s * 0.42f * cos(a)).toFloat(), cy + (s * 0.42f * sin(a)).toFloat(), p) } }
            "photo" -> { c.drawRoundRect(l + s * 0.12f, t + s * 0.2f, l + s * 0.88f, t + s * 0.8f, s * 0.1f, s * 0.1f, p)
                c.drawCircle(l + s * 0.34f, t + s * 0.4f, s * 0.07f, f)
                val path = Path(); path.moveTo(l + s * 0.16f, t + s * 0.74f); path.lineTo(l + s * 0.42f, t + s * 0.5f); path.lineTo(l + s * 0.58f, t + s * 0.64f)
                path.lineTo(l + s * 0.68f, t + s * 0.56f); path.lineTo(l + s * 0.86f, t + s * 0.74f); c.drawPath(path, p) }
            "drop" -> { val path = Path(); path.moveTo(cx, t + s * 0.12f); path.cubicTo(l + s * 0.82f, t + s * 0.5f, l + s * 0.82f, t + s * 0.88f, cx, t + s * 0.88f)
                path.cubicTo(l + s * 0.18f, t + s * 0.88f, l + s * 0.18f, t + s * 0.5f, cx, t + s * 0.12f); c.drawPath(path, p) }
            "search" -> magnifier(c, l + s * 0.1f, t + s * 0.1f, s * 0.8f, color)
            "calendar" -> { c.drawRoundRect(l + s * 0.14f, t + s * 0.2f, l + s * 0.86f, t + s * 0.84f, s * 0.1f, s * 0.1f, p)
                c.drawLine(l + s * 0.14f, t + s * 0.38f, l + s * 0.86f, t + s * 0.38f, p) }
            "share" -> { c.drawLine(cx, t + s * 0.12f, cx, t + s * 0.58f, p); c.drawLine(cx - s * 0.16f, t + s * 0.28f, cx, t + s * 0.12f, p)
                c.drawLine(cx + s * 0.16f, t + s * 0.28f, cx, t + s * 0.12f, p)
                val path = Path(); path.moveTo(l + s * 0.34f, t + s * 0.42f); path.lineTo(l + s * 0.2f, t + s * 0.42f); path.lineTo(l + s * 0.2f, t + s * 0.88f)
                path.lineTo(l + s * 0.8f, t + s * 0.88f); path.lineTo(l + s * 0.8f, t + s * 0.42f); path.lineTo(l + s * 0.66f, t + s * 0.42f); c.drawPath(path, p) }
            "folder" -> { val path = Path(); path.moveTo(l + s * 0.1f, t + s * 0.8f); path.lineTo(l + s * 0.1f, t + s * 0.22f); path.lineTo(l + s * 0.4f, t + s * 0.22f)
                path.lineTo(l + s * 0.48f, t + s * 0.32f); path.lineTo(l + s * 0.9f, t + s * 0.32f); path.lineTo(l + s * 0.9f, t + s * 0.8f); path.close(); c.drawPath(path, p) }
            "arrow" -> { // 位置情報の矢印（塗り）
                val path = Path(); path.moveTo(l + s * 0.85f, t + s * 0.15f); path.lineTo(l + s * 0.15f, t + s * 0.45f)
                path.lineTo(l + s * 0.48f, t + s * 0.52f); path.lineTo(l + s * 0.55f, t + s * 0.85f); path.close(); c.drawPath(path, f) }
        }
    }

    fun dp(ctx: Context, v: Float) = v * ctx.resources.displayMetrics.density
}
