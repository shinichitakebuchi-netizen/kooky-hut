package com.kooky.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View

// ===== Liquid Glass 風（iOS 26〜27 のガラスの板） =====
// 壁紙を自前で描いているので、その壁紙をぼかしたものを「板の後ろに透けて見えるもの」として使う
//  1. 板の位置に合わせて、ぼかした壁紙を切り出して描く（後ろが透けてにじむ）
//  2. 白（ダークは黒）をうすく重ねる。濃さは設定の「ガラス」：クリア／標準／色付き
//  3. 上側にツヤ（明るい光）、ふちに明るい線、外側にうすい暗い線（iOS 27 の、ふちが少し暗いガラス）
object Glass {
    var wall: Bitmap? = null       // 壁紙
    var blur: Bitmap? = null       // ぼかした壁紙
    var level = 1                  // 0=クリア 1=標準 2=色付き
    var light = true

    val LEVEL_NAMES = listOf("クリア", "標準", "色付き")

    // 壁紙：グラデーションの上に、やわらかい色の丸をいくつか（ガラス越しのにじみが分かるように）
    val PRESET_NAMES = listOf("ブルー", "パープル", "サンセット", "グラファイト")

    // 写真を壁紙にしたとき：画面の大きさに合わせて切り抜いて使う
    fun useBitmap(src: Bitmap, w: Int, h: Int, isLight: Boolean) {
        light = isLight
        val sc = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
        val sw = (src.width * sc).toInt(); val sh = (src.height * sc).toInt()
        val scaled = Bitmap.createScaledBitmap(src, maxOf(1, sw), maxOf(1, sh), true)
        val b = Bitmap.createBitmap(scaled, maxOf(0, (sw - w) / 2), maxOf(0, (sh - h) / 2), minOf(w, sw), minOf(h, sh))
        wall = b
        blur = makeBlur(b)
    }

    fun makeWallpaper(w: Int, h: Int, isLight: Boolean, preset: Int = 0) {
        if (w <= 0 || h <= 0) return
        light = isLight
        val b = renderPreset(w, h, isLight, preset)
        wall = b
        blur = makeBlur(b)
    }

    // 壁紙の絵だけを作る（設定画面の見本にも使う）
    fun renderPreset(w: Int, h: Int, isLight: Boolean, preset: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val base = when (preset) {
            1 -> if (isLight) intArrayOf(Color.parseColor("#7A5CF0"), Color.parseColor("#B45CE0"), Color.parseColor("#F0A0D0"))
                 else intArrayOf(Color.parseColor("#1A0B3D"), Color.parseColor("#3A1060"), Color.parseColor("#0A0512"))
            2 -> if (isLight) intArrayOf(Color.parseColor("#FF8A5C"), Color.parseColor("#F35C8A"), Color.parseColor("#7A5CF0"))
                 else intArrayOf(Color.parseColor("#3D1408"), Color.parseColor("#4A0E2E"), Color.parseColor("#120A24"))
            3 -> if (isLight) intArrayOf(Color.parseColor("#8E8E93"), Color.parseColor("#C7C7CC"), Color.parseColor("#636366"))
                 else intArrayOf(Color.parseColor("#2C2C2E"), Color.parseColor("#1C1C1E"), Color.parseColor("#000000"))
            else -> if (isLight) intArrayOf(Color.parseColor("#3F7BF2"), Color.parseColor("#8A6CE6"), Color.parseColor("#F08BBE"))
                 else intArrayOf(Color.parseColor("#081536"), Color.parseColor("#24104A"), Color.parseColor("#05050A"))
        }
        p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), base, null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        // やわらかい色の丸（光の玉）
        val blobs = if (isLight) listOf(
            Triple(0.15f to 0.18f, 0.55f, "#CC5AC8FA"), Triple(0.85f to 0.30f, 0.50f, "#CCFF9F0A"),
            Triple(0.30f to 0.70f, 0.60f, "#B3BF5AF2"), Triple(0.90f to 0.88f, 0.55f, "#B3FF375F"))
        else listOf(
            Triple(0.15f to 0.18f, 0.55f, "#992B5CFF"), Triple(0.85f to 0.32f, 0.50f, "#80BF5AF2"),
            Triple(0.25f to 0.75f, 0.60f, "#6630B0C7"), Triple(0.90f to 0.90f, 0.55f, "#66FF375F"))
        for ((pos, r, col) in blobs) {
            val cx = w * pos.first; val cy = h * pos.second; val rr = w * r
            val cc = Color.parseColor(col)
            p.shader = RadialGradient(cx, cy, rr, intArrayOf(cc, cc and 0x00FFFFFF), null, Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, rr, p)
        }
        return b
    }

    // 画面の写しをぼかす（メニューやフォルダの後ろ用）
    fun blurSnapshot(src: Bitmap): Bitmap = makeBlur(src)

    // ちゃんとしたぼかし：半分ずつ縮めて（色が平均される）1/8 にしてから、ならし（ボックスぼかし）を3回
    // 小さいまま持っておき、描くときになめらかに引き伸ばす
    private fun makeBlur(src: Bitmap): Bitmap {
        var b = src
        var w = src.width; var h = src.height
        val target = maxOf(1, src.width / 8)
        while (w / 2 >= target) { w /= 2; h = maxOf(1, h / 2); b = Bitmap.createScaledBitmap(b, w, h, true) }
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        val r = maxOf(2, w / 22)
        repeat(3) { boxBlur(px, w, h, r) }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun boxBlur(px: IntArray, w: Int, h: Int, r: Int) {
        val out = IntArray(px.size)
        val n = r * 2 + 1
        // 横
        for (y in 0 until h) {
            val row = y * w
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) { val c = px[row + i.coerceIn(0, w - 1)]; sa += c ushr 24; sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255 }
            for (x in 0 until w) {
                out[row + x] = ((sa / n) shl 24) or ((sr / n) shl 16) or ((sg / n) shl 8) or (sb / n)
                val o = px[row + (x - r).coerceIn(0, w - 1)]; val a = px[row + (x + r + 1).coerceIn(0, w - 1)]
                sa += (a ushr 24) - (o ushr 24); sr += ((a shr 16) and 255) - ((o shr 16) and 255)
                sg += ((a shr 8) and 255) - ((o shr 8) and 255); sb += (a and 255) - (o and 255)
            }
        }
        // 縦
        for (x in 0 until w) {
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) { val c = out[i.coerceIn(0, h - 1) * w + x]; sa += c ushr 24; sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255 }
            for (y in 0 until h) {
                px[y * w + x] = ((sa / n) shl 24) or ((sr / n) shl 16) or ((sg / n) shl 8) or (sb / n)
                val o = out[(y - r).coerceIn(0, h - 1) * w + x]; val a = out[(y + r + 1).coerceIn(0, h - 1) * w + x]
                sa += (a ushr 24) - (o ushr 24); sr += ((a shr 16) and 255) - ((o shr 16) and 255)
                sg += ((a shr 8) and 255) - ((o shr 8) and 255); sb += (a and 255) - (o and 255)
            }
        }
    }

    // root の中での、その View の置かれている位置（拡大・移動のアニメーションは含めない）
    fun offsetOf(v: View, root: View): FloatArray {
        var x = 0f; var y = 0f
        var cur: View? = v
        while (cur != null && cur !== root) {
            x += cur.left; y += cur.top
            val p = cur.parent as? View ?: break
            x -= p.scrollX; y -= p.scrollY
            cur = p
        }
        return floatArrayOf(x, y)
    }

    // ガラスの板
    class Panel(private val host: View, private val root: View, private val radiusPx: Float, private val levelOverride: Int = -1, private val dark: Boolean = false) : Drawable() {
        private val d = host.resources.displayMetrics.density
        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val path = Path()
        private val r = RectF()

        init {
            host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> invalidateSelf() }
        }

        override fun draw(c: Canvas) {
            val bw = bounds.width().toFloat(); val bh = bounds.height().toFloat()
            if (bw <= 0f || bh <= 0f) return
            val rad = minOf(radiusPx, bh / 2f)
            r.set(0f, 0f, bw, bh)
            path.reset(); path.addRoundRect(r, rad, rad, Path.Direction.CW)
            c.save(); c.clipPath(path)
            // 1. ぼかした壁紙（板の位置に合わせて）
            val bl = blur
            if (bl != null && root.width > 0) {
                val o = offsetOf(host, root)
                val ox = o[0]; val oy = o[1]
                c.drawBitmap(bl, null, RectF(-ox, -oy, -ox + root.width, -oy + root.height), bmpPaint)
            }
            // 2. うすい色を重ねる（クリア／標準／色付き）
            val tint = when (if (levelOverride >= 0) levelOverride else level) { 0 -> 0.06f; 2 -> 0.55f; 3 -> 0.72f; else -> 0.22f }
            fill.shader = null
            fill.color = if (light && !dark) Color.WHITE else Color.BLACK
            fill.alpha = if (dark) 150 else (tint * 255).toInt()
            c.drawRect(r, fill)
            // 3. 上側のツヤ
            fill.shader = LinearGradient(0f, 0f, 0f, bh * 0.55f,
                Color.argb(if (dark) 30 else if (light) 90 else 55, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            fill.alpha = 255
            c.drawRect(r, fill)
            fill.shader = null
            c.restore()
            // 4. ふち：内側に明るい線（上ほど明るい）、外側にうすい暗い線
            val half = d * 0.6f
            stroke.strokeWidth = d * 1.1f
            stroke.shader = LinearGradient(0f, 0f, bw * 0.4f, bh,
                Color.argb(200, 255, 255, 255), Color.argb(40, 255, 255, 255), Shader.TileMode.CLAMP)
            c.drawRoundRect(half, half, bw - half, bh - half, rad - half, rad - half, stroke)
            stroke.shader = null
            stroke.strokeWidth = d * 0.6f
            stroke.color = Color.argb(if (light) 45 else 90, 0, 0, 0)
            c.drawRoundRect(0f, 0f, bw, bh, rad, rad, stroke)
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
