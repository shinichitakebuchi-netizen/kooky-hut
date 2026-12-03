package com.kooky.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.os.SystemClock
import android.view.View
import kotlin.math.min
import kotlin.math.sin

// Hut の通知エフェクト：画面のふちが、Apple Intelligence（Siri）のような虹色にやわらかく光る
// 庵では「四季のカラクリ」だった部品。呼び出し方（play / stop / isPlaying）は同じ
class SeasonView(context: Context) : View(context) {

    var lightMode = false

    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val mtx = Matrix()
    private var start = 0L
    private val dur = 2.8f
    private var shader: SweepGradient? = null

    // 青→紫→ピンク→オレンジ→青（Apple のシステムカラーから）
    private val colors = intArrayOf(
        Color.parseColor("#0A84FF"), Color.parseColor("#BF5AF2"), Color.parseColor("#FF375F"),
        Color.parseColor("#FF9F0A"), Color.parseColor("#0A84FF"))

    init {
        isClickable = false; isFocusable = false
        visibility = INVISIBLE
    }

    fun seasonNow(): Int = 0

    fun isPlaying() = visibility == VISIBLE

    fun play(s: Int = 0) {
        if (width == 0 || height == 0) return
        shader = SweepGradient(width / 2f, height / 2f, colors, null)
        start = SystemClock.uptimeMillis()
        visibility = VISIBLE
        postInvalidateOnAnimation()
    }

    fun stop() { visibility = INVISIBLE }

    override fun onDraw(canvas: Canvas) {
        if (visibility != VISIBLE) return
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        if (t > dur) { stop(); return }
        // 0.4秒で光り、最後の0.9秒で消える。途中はゆっくり息をするように強弱
        val a = min(1f, t / 0.4f) * min(1f, (dur - t) / 0.9f)
        val breathe = 0.85f + 0.15f * sin(t * 4f)
        mtx.setRotate(t * 120f, width / 2f, height / 2f)
        shader?.setLocalMatrix(mtx)
        paint.shader = shader
        val corner = 36f * d   // スマホの画面の角に合わせた丸み
        // 外側ほど太く・うすく重ねて、ぼかしたような光にする
        val layers = floatArrayOf(22f, 14f, 8f, 3.5f)
        val alphas = floatArrayOf(0.10f, 0.18f, 0.32f, 0.85f)
        for (i in layers.indices) {
            val w = layers[i] * d * breathe
            paint.strokeWidth = w
            paint.alpha = (alphas[i] * a * 255).toInt().coerceIn(0, 255)
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawRoundRect(rect, corner, corner, paint)
        }
        postInvalidateOnAnimation()
    }
}
