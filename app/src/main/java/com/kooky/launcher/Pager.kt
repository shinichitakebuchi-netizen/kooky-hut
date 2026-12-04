package com.kooky.launcher

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import kotlin.math.abs

// 横にめくるページ（iPhone のホーム画面のページ）
// 子 View が 1ページずつ、横に並ぶ。指で横にめくると、ページの位置にぴったり止まる
// 下にスワイプすると onPullDown（検索）を呼ぶ
class Pager(context: Context) : ViewGroup(context) {

    var onPageChanged: ((Int) -> Unit)? = null
    var onScrollFraction: ((Float) -> Unit)? = null   // 今のページ位置（小数）
    var onPullDown: (() -> Unit)? = null
    var locked = false                                 // 編集中のドラッグ中などは止める

    var current = 0
        private set

    private val scroller = OverScroller(context, DecelerateInterpolator(2f))
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity * 3
    private var vt: VelocityTracker? = null
    private var downX = 0f; private var downY = 0f; private var lastX = 0f
    private var dragging = false
    private var pulled = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec); val h = MeasureSpec.getSize(heightMeasureSpec)
        for (i in 0 until childCount) getChildAt(i).measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l; val h = b - t
        for (i in 0 until childCount) getChildAt(i).layout(i * w, 0, (i + 1) * w, h)
        if (changed) scrollTo(current * w, 0)
    }

    fun snapTo(page: Int, animate: Boolean = true) {
        val p = page.coerceIn(0, maxOf(0, childCount - 1))
        val w = width
        if (w == 0) { current = p; return }
        if (animate) {
            val dist = abs(p * w - scrollX).toFloat() / w
            scroller.startScroll(scrollX, 0, p * w - scrollX, 0, (230 + 170 * dist.coerceAtMost(1f)).toInt())
            postInvalidateOnAnimation()
        } else scrollTo(p * w, 0)
        if (p != current) { current = p; onPageChanged?.invoke(p) }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.currX, 0)
            postInvalidateOnAnimation()
        }
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (width > 0) onScrollFraction?.invoke(l.toFloat() / width)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (locked) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; lastX = e.x; dragging = false; pulled = false
                if (!scroller.isFinished) { scroller.abortAnimation(); dragging = true }
                vt?.recycle(); vt = VelocityTracker.obtain(); vt?.addMovement(e)
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dx = e.x - downX; val dy = e.y - downY
                if (abs(dx) > slop && abs(dx) > abs(dy)) { dragging = true; lastX = e.x; parent?.requestDisallowInterceptTouchEvent(true) }
                else if (dy > slop * 2 && dy > abs(dx) * 1.5f && !pulled) {
                    // 下にスワイプ → 検索
                    pulled = true; onPullDown?.invoke(); return false
                }
            }
        }
        return dragging
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (locked) return false
        if (vt == null) vt = VelocityTracker.obtain()
        vt?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; lastX = e.x; return true }
            MotionEvent.ACTION_MOVE -> {
                val dx = lastX - e.x; lastX = e.x
                var nx = scrollX + dx
                val max = (childCount - 1) * width.toFloat()
                if (nx < 0f) nx = scrollX + dx * 0.35f       // 端はゴムのように
                if (nx > max) nx = scrollX + dx * 0.35f
                scrollTo(nx.toInt(), 0)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.computeCurrentVelocity(1000)
                val v = vt?.xVelocity ?: 0f
                val w = width.coerceAtLeast(1)
                var target = Math.round(scrollX.toFloat() / w)
                if (v < -minFling) target = (scrollX / w) + 1
                else if (v > minFling) target = scrollX / w
                snapTo(target)
                vt?.recycle(); vt = null; dragging = false
            }
        }
        return true
    }

    fun pageView(i: Int): View? = if (i in 0 until childCount) getChildAt(i) else null
}
