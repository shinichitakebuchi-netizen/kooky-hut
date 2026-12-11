package com.kooky.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.abs

// いちばん外側の枠
//  ・アイコンをドラッグしている間は、指の動きを全部ここで受け取る
//  ・画面のいちばん上から下へなぞると、通知（右寄りならクイック設定）を開く
class RootLayout(context: Context) : FrameLayout(context) {
    var dragHandler: ((MotionEvent) -> Boolean)? = null
    var onTopSwipe: ((Float) -> Boolean)? = null
    var topZone = 0
    private var topStart = false
    private var fired = false
    private var sx = 0f; private var sy = 0f
    private val d = resources.displayMetrics.density
    val dragging get() = dragHandler != null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (dragHandler != null) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { topStart = ev.y < topZone; fired = false; sx = ev.x; sy = ev.y }
            MotionEvent.ACTION_MOVE -> if (topStart && !fired && ev.y - sy > 14 * d && abs(ev.x - sx) < ev.y - sy) {
                if (onTopSwipe?.invoke(sx / maxOf(1, width)) == true) { fired = true; return true }
                topStart = false
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        dragHandler?.let { return it(ev) }
        if (fired) return true
        return super.onTouchEvent(ev)
    }
}

// アプリのアイコン1つ（またはフォルダ）。右上に通知の数。押している間は少し暗く
class IconView(context: Context, val iconPx: Int) : View(context) {
    var bitmap: Bitmap? = null
    var folder: List<Bitmap>? = null
    var badge = 0
    var glassRoot: View? = null
    var lightGlass = true
    val pad = (iconPx * 0.15f).toInt()
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shape by lazy { Ios.squircle(iconPx.toFloat()) }

    init { isClickable = true }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(iconPx + pad * 2, iconPx + pad * 2)

    override fun setPressed(pressed: Boolean) { super.setPressed(pressed); invalidate() }

    override fun onDraw(c: Canvas) {
        val s = iconPx.toFloat()
        c.save(); c.translate(pad.toFloat(), pad.toFloat())
        val f = folder
        if (f != null) {
            // フォルダ：すりガラスの板に、小さなアイコンを 3×3
            c.save(); c.clipPath(shape)
            val bl = Glass.blur; val root = glassRoot
            if (bl != null && root != null && root.width > 0) {
                val o = Glass.offsetOf(this, root)
                val ox = o[0] + pad; val oy = o[1] + pad
                c.drawBitmap(bl, null, RectF(-ox, -oy, -ox + root.width, -oy + root.height), p)
            }
            c.drawColor(if (lightGlass) Color.argb(95, 255, 255, 255) else Color.argb(70, 255, 255, 255))
            c.restore()
            val inner = s * 0.13f; val gap = s * 0.065f
            val m = (s - inner * 2 - gap * 2) / 3
            f.take(9).forEachIndexed { i, b ->
                val x = inner + (i % 3) * (m + gap); val y = inner + (i / 3) * (m + gap)
                c.drawBitmap(b, null, RectF(x, y, x + m, y + m), p)
            }
            Ios.shine(c, s)
        } else bitmap?.let { c.drawBitmap(it, null, RectF(0f, 0f, s, s), p) }
        if (isPressed) {
            c.save(); c.clipPath(shape); c.drawColor(Color.argb(90, 0, 0, 0)); c.restore()
        }
        c.restore()
        if (badge > 0) Ios.badge(c, pad + s - 2f * d, pad + 2f * d, badge, d)
    }

    // 親（root）の中での、アイコン本体の四角
    fun iconRect(root: View): RectF {
        val a = IntArray(2); getLocationInWindow(a)
        val b = IntArray(2); root.getLocationInWindow(b)
        val l = (a[0] - b[0] + pad).toFloat(); val t = (a[1] - b[1] + pad).toFloat()
        return RectF(l, t, l + iconPx * scaleX, t + iconPx * scaleY)
    }
}

// 小さな記号
class GlyphView(context: Context, private val type: String, private val color: Int) : View(context) {
    override fun onDraw(c: Canvas) = Ios.glyph(c, type, 0f, 0f, minOf(width, height).toFloat(), color)
}

// 設定の行の左にある、色付きの角丸に白い記号
class GlyphBox(context: Context, private val type: String, private val bg: Int) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val s = minOf(width, height).toFloat()
        p.color = bg
        c.drawPath(Ios.squircle(s), p)
        Ios.glyph(c, type, s * 0.18f, s * 0.18f, s * 0.64f, Color.WHITE)
    }
}

// ドックの上の「検索」。ページをめくった直後と編集中は、ページの点
class PillView(context: Context) : View(context) {
    var label = "検索"
    var wide = false
    var ink = Color.WHITE
    var persistentDots = false
        set(v) { field = v; invalidate() }
    var font: Typeface = Typeface.DEFAULT
    private var dotsUntil = 0L
    private var page = 0; private var pages = 1
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init { isClickable = true }

    fun showDots(cur: Int, total: Int, quiet: Boolean = false) {
        page = cur; pages = total
        if (!quiet && cur in 0 until total && total > 1) {
            dotsUntil = System.currentTimeMillis() + 1400
            postDelayed({ invalidate() }, 1450)
        }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val dots = !wide && pages > 1 && (persistentDots || System.currentTimeMillis() < dotsUntil)
        if (dots) {
            val gap = 13f * d
            val x0 = w / 2 - (pages - 1) * gap / 2
            for (i in 0 until pages) {
                p.color = if (i == page) ink else (ink and 0x00FFFFFF) or 0x66000000
                c.drawCircle(x0 + i * gap, h / 2, 3.5f * d, p)
            }
            return
        }
        p.color = ink
        p.textSize = if (wide) 16.5f * d else h * 0.5f
        p.typeface = Typeface.create(font, if (wide) Typeface.NORMAL else Typeface.BOLD)
        p.alpha = if (wide) 200 else 255
        val tw = p.measureText(label)
        val iconW = if (wide) 15f * d else h * 0.46f
        val x = if (wide) 12f * d else (w - (iconW + 5f * d + tw)) / 2
        Ios.magnifier(c, x, h / 2 - iconW / 2, iconW, p.color)
        c.drawText(label, x + iconW + 6f * d, h / 2 - (p.descent() + p.ascent()) / 2, p)
    }
}

// アプリを開くとき・戻るときの、アイコンが広がる／縮む板
class ZoomView(context: Context) : View(context) {
    var from = RectF()
    var color = Color.WHITE
    var icon: Bitmap? = null
    var k = 0f
        set(v) { field = v; invalidate() }
    var startRadius = 0f
    var iconAlpha = 1f       // 板の上のアイコンの濃さ（開くときは消え、戻るときは現れる）
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        // k=0 でアイコンの形、k=1 で画面いっぱい（ばねで 0 より小さく／1 より大きくなることもある）
        val l = from.left * (1 - k); val t = from.top * (1 - k)
        val r = from.right + (w - from.right) * k; val b = from.bottom + (h - from.bottom) * k
        if (r - l < 2f) return
        val rad = (startRadius + (44f * d - startRadius) * k.coerceIn(0f, 1f)).coerceAtMost(minOf(r - l, b - t) / 2)
        p.color = color; p.alpha = 255
        c.drawRoundRect(l, t, r, b, rad, rad, p)
        val ic = icon ?: return
        if (iconAlpha <= 0.01f) return
        // アイコンは板の真ん中で、少しふくらむ
        val s = from.width() * (1 + 0.8f * k)
        val cx = (l + r) / 2; val cy = (t + b) / 2
        p.alpha = (iconAlpha.coerceIn(0f, 1f) * 255).toInt()
        c.drawBitmap(ic, null, RectF(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2), p)
    }
}

// ばね（iOS のアニメーションのような、ふわっと止まる動き）
// damping：1 に近いほど揺れない／speed：大きいほど速く落ち着く
class Spring(private val damping: Float, private val speed: Float) : android.view.animation.Interpolator {
    override fun getInterpolation(t: Float): Float {
        val z = damping.toDouble(); val w = speed.toDouble()
        val wd = w * kotlin.math.sqrt(1 - z * z)
        val e = kotlin.math.exp(-z * w * t)
        return (1 - e * (kotlin.math.cos(wd * t) + z * w / wd * kotlin.math.sin(wd * t))).toFloat()
    }
}

// ほかのアプリのウィジェットを包む枠
//  ・ふつうのとき：中のボタンはそのまま押せる。長押しだけ横取りしてメニューを出す
//  ・編集中：指の動きを全部横取り（ドラッグ用の OnTouchListener に渡す）
class WidgetFrame(context: Context) : FrameLayout(context) {
    var editMode = false
    var onLong: (() -> Unit)? = null
    private var fired = false
    private var sx = 0f; private var sy = 0f
    private val slop = 10 * resources.displayMetrics.density
    private val longR = Runnable { fired = true; performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); onLong?.invoke() }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (editMode) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { fired = false; sx = ev.x; sy = ev.y; removeCallbacks(longR); postDelayed(longR, 450) }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - sx) > slop || abs(ev.y - sy) > slop) removeCallbacks(longR)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(longR)
        }
        return fired
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) removeCallbacks(longR)
        return editMode || fired || super.onTouchEvent(ev)
    }
}

// ウィジェットのスタック（iPhone の「スタック」）：同じ大きさのウィジェットを重ね、上下にはらって切り替える
//  ・ふつうのとき：上下にはらうと次／前へ。長押しでメニュー。タップは中のウィジェットへ
//  ・編集中：指の動きを全部横取り（ドラッグ用）
//  ・切り替えた直後だけ、右側に縦の点（いま何枚目か）を出す
class StackFrame(context: Context) : FrameLayout(context) {
    var editMode = false
    var onLong: (() -> Unit)? = null
    var count = 1
    var index = 0
    var builder: ((Int) -> View)? = null
    var onIndex: ((Int) -> Unit)? = null
    private var curView: View? = null
    private var sx = 0f; private var sy = 0f
    private var vertical = false; private var fired = false
    private val d = resources.displayMetrics.density
    private val slop = 10 * d
    private var dotsOn = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val longR = Runnable { fired = true; performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); onLong?.invoke() }
    private val hideDots = Runnable { dotsOn = false; invalidate() }

    init { setWillNotDraw(false) }

    fun start() {
        curView?.let { removeView(it) }
        val v = builder?.invoke(index) ?: return
        v.animate().cancel(); (v.parent as? android.view.ViewGroup)?.removeView(v)
        v.alpha = 1f; v.translationY = 0f
        curView = v
        addView(v, 0, LayoutParams(-1, -1))
    }

    private fun showDots() { dotsOn = true; invalidate(); removeCallbacks(hideDots); postDelayed(hideDots, 1400) }

    private fun go(dir: Int) {
        val b = builder ?: return
        val ni = (index + dir + count) % count
        val old = curView
        val nv = b(ni)
        // 同じウィジェットが使い回されることがあるので、前の動きを止めて、透明度と位置を元に戻してから入れる
        // （これをしないと、続けてスライドしたときに半透明のまま残る）
        nv.animate().cancel(); old?.animate()?.cancel()
        (nv.parent as? android.view.ViewGroup)?.removeView(nv)
        nv.alpha = 1f
        addView(nv, LayoutParams(-1, -1))
        val h = height.toFloat()
        nv.translationY = h * dir
        nv.animate().translationY(0f).alpha(1f).setDuration(320).setInterpolator(android.view.animation.PathInterpolator(0.25f, 1f, 0.35f, 1f)).start()
        if (old != null && old !== nv) old.animate().translationY(-h * dir).alpha(0.4f).setDuration(320).withEndAction {
            if (old !== curView) { removeView(old); old.alpha = 1f; old.translationY = 0f }
        }.start()
        curView = nv; index = ni
        onIndex?.invoke(ni)
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        showDots()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (editMode) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { sx = ev.x; sy = ev.y; vertical = false; fired = false; removeCallbacks(longR); postDelayed(longR, 450) }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - sx; val dy = ev.y - sy
                if (abs(dx) > slop || abs(dy) > slop) removeCallbacks(longR)
                if (!vertical && count > 1 && abs(dy) > slop && abs(dy) > abs(dx)) {
                    vertical = true; parent?.requestDisallowInterceptTouchEvent(true); showDots(); return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(longR)
        }
        return fired || vertical
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (vertical) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> curView?.translationY = (ev.y - sy) * 0.5f
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = ev.y - sy
                    if (abs(dy) > 34 * d && ev.actionMasked == MotionEvent.ACTION_UP) go(if (dy < 0) 1 else -1)
                    else curView?.animate()?.translationY(0f)?.alpha(1f)?.setDuration(200)?.start()
                    vertical = false
                }
            }
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) removeCallbacks(longR)
        return editMode || fired || super.onTouchEvent(ev)
    }

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        if (!dotsOn || count < 2) return
        val gap = 8 * d; val r = 2.6f * d
        val x = width - 7 * d
        val y0 = height / 2f - (count - 1) * gap / 2
        for (i in 0 until count) {
            p.color = if (i == index) Color.WHITE else Color.argb(110, 255, 255, 255)
            c.drawCircle(x, y0 + i * gap, if (i == index) r * 1.15f else r, p)
        }
    }
}

// 編集中の上の丸いボタン（iOS 26 のように記号だけ）
class IconPill(context: Context, private val type: String) : View(context) {
    var color = Color.WHITE
        set(v) { field = v; invalidate() }
    override fun onDraw(c: Canvas) {
        val s = height * 0.52f
        Ios.glyph(c, type, (width - s) / 2f, (height - s) / 2f, s, color)
    }
}
