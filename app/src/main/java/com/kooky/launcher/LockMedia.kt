package com.kooky.launcher

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

// ロック画面の「再生中」（iOS のロック画面の音楽プレーヤー）
//  ・ジャケット／曲名／アーティスト、進み具合（指でなぞって位置を変えられる）
//  ・戻る／再生・一時停止／次へ はロックを外さずに使える
//  ・ジャケットか曲名をタップすると、ロックを外してそのアプリを開く
class LockMedia(context: Context, private val font: Typeface, private val openApp: (PendingIntent?) -> Unit) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private var msm: MediaSessionManager? = null
    private var ctl: MediaController? = null
    private val main = Handler(Looper.getMainLooper())

    private val art = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
        background = GradientDrawable().apply { cornerRadius = 10 * d; setColor(Color.argb(60, 255, 255, 255)) } }
    private val title = TextView(context).apply { textSize = 16f; setTypeface(font, Typeface.BOLD); setTextColor(Color.WHITE); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val artist = TextView(context).apply { textSize = 14f; typeface = font; setTextColor(Color.argb(180, 255, 255, 255)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val bar = Progress()
    private val btns = Buttons()

    private var playing = false
    private var pos = 0L; private var posAt = 0L; private var speed = 1f; private var dur = 0L

    init {
        orientation = VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(8))
        background = GradientDrawable().apply { cornerRadius = 24 * d; setColor(Color.argb(105, 30, 30, 32)) }
        val top = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(art, LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(12) })
        val col = LinearLayout(context).apply { orientation = VERTICAL }
        col.addView(title); col.addView(artist)
        top.addView(col, LayoutParams(0, -2, 1f))
        top.setOnClickListener { openApp(ctl?.sessionActivity) }
        addView(top)
        addView(bar, LayoutParams(-1, dp(30)).apply { topMargin = dp(6) })
        addView(btns, LayoutParams(-1, dp(54)))
        visibility = GONE
    }

    private val listener = MediaSessionManager.OnActiveSessionsChangedListener { pick(it) }
    private val cb = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) { read() }
        override fun onMetadataChanged(metadata: MediaMetadata?) { read() }
        override fun onSessionDestroyed() { ctl = null; read(); refresh() }
    }

    fun start() {
        try {
            val m = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val comp = ComponentName(context, NotificationService::class.java)
            m.addOnActiveSessionsChangedListener(listener, comp, main)
            msm = m
            pick(m.getActiveSessions(comp))
        } catch (e: Exception) { msm = null; visibility = GONE }
        main.post(tick)
    }

    fun stop() {
        try { msm?.removeOnActiveSessionsChangedListener(listener) } catch (e: Exception) {}
        msm = null
        ctl?.unregisterCallback(cb); ctl = null
        main.removeCallbacks(tick)
    }

    private fun refresh() {
        try { pick(msm?.getActiveSessions(ComponentName(context, NotificationService::class.java))) } catch (e: Exception) {}
    }

    private fun pick(list: List<MediaController>?) {
        val l = list ?: emptyList()
        val best = l.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: l.firstOrNull { it.packageName == ctl?.packageName } ?: l.firstOrNull()
        if (best?.sessionToken != ctl?.sessionToken) {
            ctl?.unregisterCallback(cb)
            ctl = best
            best?.registerCallback(cb, main)
        }
        read()
    }

    private fun read() {
        val c = ctl
        val st = c?.playbackState
        val state = st?.state ?: PlaybackState.STATE_NONE
        playing = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
        val md = c?.metadata
        val t = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
        // 再生中か一時停止中で、曲名があるときだけ出す（止めた・終わったときは消す）
        val show = c != null && t.isNotEmpty() && (playing || state == PlaybackState.STATE_PAUSED)
        visibility = if (show) VISIBLE else GONE
        if (!show) return
        title.text = t
        artist.text = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: appLabel(c!!.packageName)
        val b: Bitmap? = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (b != null) art.setImageBitmap(b) else try { art.setImageDrawable(context.packageManager.getApplicationIcon(c!!.packageName)) } catch (e: Exception) { art.setImageDrawable(null) }
        dur = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        pos = st?.position ?: 0L; posAt = st?.lastPositionUpdateTime ?: SystemClock.elapsedRealtime(); speed = st?.playbackSpeed ?: 1f
        bar.invalidate(); btns.invalidate()
    }

    private fun appLabel(pkg: String) = try { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { "" }

    private fun position(): Long {
        if (!playing) return pos
        val p = (pos + (SystemClock.elapsedRealtime() - posAt) * speed).toLong()
        return if (dur > 0) p.coerceIn(0, dur) else p
    }

    private val tick = object : Runnable {
        override fun run() { if (visibility == VISIBLE && playing) bar.invalidate(); main.postDelayed(this, 500) }
    }

    private fun fmt(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "${s / 60}:${"%02d".format(s % 60)}" }

    // 進み具合（なぞると位置が変わる）
    private inner class Progress : View(context) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        var dragFrac = -1f
        override fun onDraw(c: Canvas) {
            val y = 7 * d; val hh = if (dragFrac >= 0f) 7 * d else 4.5f * d
            val frac = if (dragFrac >= 0f) dragFrac else if (dur > 0) position().toFloat() / dur else 0f
            p.color = Color.argb(70, 255, 255, 255)
            c.drawRoundRect(0f, y - hh / 2, width.toFloat(), y + hh / 2, hh / 2, hh / 2, p)
            p.color = Color.argb(230, 255, 255, 255)
            c.drawRoundRect(0f, y - hh / 2, width * frac.coerceIn(0f, 1f), y + hh / 2, hh / 2, hh / 2, p)
            p.textSize = 11 * d; p.typeface = font; p.color = Color.argb(160, 255, 255, 255)
            val now = if (dragFrac >= 0f) (dur * dragFrac).toLong() else position()
            p.textAlign = Paint.Align.LEFT; c.drawText(fmt(now), 0f, height - 3 * d, p)
            if (dur > 0) { p.textAlign = Paint.Align.RIGHT; c.drawText("-" + fmt(dur - now), width.toFloat(), height - 3 * d, p) }
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (dur <= 0 || ctl == null) return false
            parent?.requestDisallowInterceptTouchEvent(true)
            dragFrac = (e.x / width).coerceIn(0f, 1f)
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                ctl?.transportControls?.seekTo((dur * dragFrac).toLong())
                pos = (dur * dragFrac).toLong(); posAt = SystemClock.elapsedRealtime()
                dragFrac = -1f
            } else if (e.actionMasked == MotionEvent.ACTION_CANCEL) dragFrac = -1f
            invalidate(); return true
        }
    }

    // 戻る／再生・一時停止／次へ
    private inner class Buttons : View(context) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val path = Path()
        private fun zone(x: Float) = when { x < width * 0.36f -> 0; x < width * 0.64f -> 1; else -> 2 }
        override fun onDraw(c: Canvas) {
            val cy = height / 2f; val s = height * 0.36f
            fun tri(x: Float, w: Float, left: Boolean) {
                path.reset()
                if (left) { path.moveTo(x + w, cy - s / 2); path.lineTo(x, cy); path.lineTo(x + w, cy + s / 2) }
                else { path.moveTo(x, cy - s / 2); path.lineTo(x + w, cy); path.lineTo(x, cy + s / 2) }
                path.close(); c.drawPath(path, p)
            }
            val lx = width * 0.22f; val rx = width * 0.78f; val w = s * 0.62f
            tri(lx - w, w, true); tri(lx, w, true)
            tri(rx - w, w, false); tri(rx, w, false)
            val mx = width / 2f
            if (playing) {
                val bw = s * 0.26f; val gap = s * 0.22f
                c.drawRoundRect(RectF(mx - gap / 2 - bw, cy - s * 0.6f, mx - gap / 2, cy + s * 0.6f), bw * 0.25f, bw * 0.25f, p)
                c.drawRoundRect(RectF(mx + gap / 2, cy - s * 0.6f, mx + gap / 2 + bw, cy + s * 0.6f), bw * 0.25f, bw * 0.25f, p)
            } else {
                path.reset(); path.moveTo(mx - s * 0.45f, cy - s * 0.65f); path.lineTo(mx + s * 0.65f, cy); path.lineTo(mx - s * 0.45f, cy + s * 0.65f); path.close()
                c.drawPath(path, p)
            }
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { parent?.requestDisallowInterceptTouchEvent(true); return true }
            if (e.actionMasked != MotionEvent.ACTION_UP) return true
            val t = ctl?.transportControls ?: return true
            when (zone(e.x)) {
                0 -> t.skipToPrevious()
                1 -> { if (playing) t.pause() else t.play(); playing = !playing; invalidate() }
                2 -> t.skipToNext()
            }
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            return true
        }
    }
}
