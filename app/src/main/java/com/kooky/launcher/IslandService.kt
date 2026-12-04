package com.kooky.launcher

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.app.Notification
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.sin

// ===== ダイナミックアイランド風 =====
// インカメラ（パンチホール）のまわりに黒い丸い板を出し、音楽・タイマーや通話・充電・サイレント・通知を見せる
// ほかのアプリの上にも出すため、ユーザー補助（AccessibilityService）の重ね表示を使う
class IslandService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {

    companion object { @Volatile var running = false }

    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("hut", MODE_PRIVATE) }
    private lateinit var wm: WindowManager
    private var view: IslandView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var font: Typeface = Typeface.DEFAULT
    private fun d(v: Float) = v * resources.displayMetrics.density

    // ---------- 表示の種類 ----------
    private enum class Mode { HIDDEN, IDLE, COMPACT, BANNER, MEDIA }
    private class Temp(val kind: String, val until: Long)           // しばらくだけ出すもの（充電・サイレント）
    private class Banner(val pkg: String, val title: String, val text: String, val icon: Bitmap?, val intent: PendingIntent?, val until: Long)

    private var mode = Mode.IDLE
    private var compactKind = ""
    private var temp: Temp? = null
    private var banner: Banner? = null
    private var mediaOpen = false
    private var landscape = false
    private var fgPkg = ""

    // 音楽
    private var msm: MediaSessionManager? = null
    private var controller: MediaController? = null
    private var playing = false
    private var mTitle = ""; private var mArtist = ""; private var mArt: Bitmap? = null; private var artColor = Color.WHITE
    private var mDuration = 0L; private var mPos = 0L; private var mPosAt = 0L; private var mSpeed = 1f

    // 充電・サイレント
    private var battery = 0; private var silent = false; private var ringerReady = false

    private val iconCache = HashMap<String, Bitmap?>()

    // ========================================================
    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        font = AppFonts.typeface(this, 0)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        prefs.registerOnSharedPreferenceChangeListener(this)
        addWindow()
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(rx, f, Context.RECEIVER_EXPORTED) else registerReceiver(rx, f)
        main.postDelayed({ ringerReady = true }, 1500)
        NotificationService.islandArrive = { sbn -> main.post { onNotif(sbn) } }
        NotificationService.islandChange = { main.post { attachMedia(); render() } }
        attachMedia()
        main.post(tick)
        render()
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) e.packageName?.toString()?.let { fgPkg = it }
    }
    override fun onInterrupt() {}

    override fun onDestroy() {
        running = false
        try { prefs.unregisterOnSharedPreferenceChangeListener(this) } catch (e: Exception) {}
        try { unregisterReceiver(rx) } catch (e: Exception) {}
        try { view?.let { wm.removeView(it) } } catch (e: Exception) {}
        try { msm?.removeOnActiveSessionsChangedListener(sessionsListener) } catch (e: Exception) {}
        controller?.unregisterCallback(mediaCb)
        NotificationService.islandArrive = null; NotificationService.islandChange = null
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        main.postDelayed({ hole = null; render(force = true) }, 300)
    }

    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        if (key?.startsWith("island") == true) main.post { hole = null; render(force = true) }
    }

    private fun on(k: String) = prefs.getBoolean(k, true)

    // ========================================================
    // 受け取るもの
    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0); val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    battery = lv * 100 / maxOf(1, sc)
                }
                Intent.ACTION_POWER_CONNECTED -> if (on("island_charge")) showTemp("charge", 3200)
                AudioManager.RINGER_MODE_CHANGED_ACTION -> {
                    val m = i.getIntExtra(AudioManager.EXTRA_RINGER_MODE, AudioManager.RINGER_MODE_NORMAL)
                    val s = m != AudioManager.RINGER_MODE_NORMAL
                    if (ringerReady && !isInitialStickyBroadcast && s != silent && on("island_ringer")) { silent = s; showTemp("ringer", 2200) }
                    silent = s
                }
            }
        }
    }

    private fun showTemp(kind: String, ms: Long) {
        temp = Temp(kind, SystemClock.uptimeMillis() + ms)
        render()
        main.postDelayed({ if (temp?.kind == kind && SystemClock.uptimeMillis() >= (temp?.until ?: 0)) { temp = null; render() } }, ms + 30)
    }

    private fun onNotif(sbn: StatusBarNotification) {
        if (!prefs.getBoolean("island_notif", false)) return
        if (sbn.packageName == fgPkg) return    // いま開いているアプリの通知は出さない
        val n = sbn.notification ?: return
        val ex = n.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val text = (ex.getCharSequence(Notification.EXTRA_TEXT) ?: ex.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString()?.replace("\n", " ")?.trim() ?: ""
        if (title.isEmpty() && text.isEmpty()) return
        val ms = 4200L
        banner = Banner(sbn.packageName, title.ifEmpty { appLabel(sbn.packageName) }, text, appIcon(sbn.packageName), n.contentIntent, SystemClock.uptimeMillis() + ms)
        render()
        view?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        main.postDelayed({ val b = banner; if (b != null && SystemClock.uptimeMillis() >= b.until) { banner = null; render() } }, ms + 30)
    }

    private fun appLabel(pkg: String) = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { pkg }
    private fun appIcon(pkg: String): Bitmap? = iconCache.getOrPut(pkg) {
        try { Ios.appIcon(packageManager.getApplicationIcon(pkg), d(48f).toInt()) } catch (e: Exception) { null }
    }

    // ---------- 音楽 ----------
    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list -> pickController(list) }

    private fun attachMedia() {
        if (msm != null) { refreshControllers(); return }
        try {
            val m = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
            val comp = ComponentName(this, NotificationService::class.java)
            m.addOnActiveSessionsChangedListener(sessionsListener, comp)
            msm = m
            pickController(m.getActiveSessions(comp))
        } catch (e: Exception) { msm = null }   // 通知へのアクセスがまだ
    }

    private fun refreshControllers() {
        try { pickController(msm?.getActiveSessions(ComponentName(this, NotificationService::class.java))) } catch (e: Exception) {}
    }

    private fun pickController(list: List<MediaController>?) {
        val l = list ?: emptyList()
        val best = l.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: l.firstOrNull { it.packageName == controller?.packageName } ?: l.firstOrNull()
        if (best?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(mediaCb)
            controller = best
            best?.registerCallback(mediaCb, main)
        }
        readMedia()
    }

    private val mediaCb = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) { readMedia() }
        override fun onMetadataChanged(metadata: MediaMetadata?) { readMedia() }
        override fun onSessionDestroyed() { controller = null; readMedia(); refreshControllers() }
    }

    private fun readMedia() {
        val c = controller
        val st = c?.playbackState
        playing = st?.state == PlaybackState.STATE_PLAYING || st?.state == PlaybackState.STATE_BUFFERING
        val md = c?.metadata
        mTitle = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
        mArtist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (art !== mArt) { mArt = art ?: c?.packageName?.let { appIcon(it) }; artColor = mArt?.let { brighten(avgColor(it)) } ?: Color.WHITE }
        mDuration = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        mPos = st?.position ?: 0L; mPosAt = st?.lastPositionUpdateTime ?: SystemClock.elapsedRealtime(); mSpeed = st?.playbackSpeed ?: 1f
        if (c == null || (mTitle.isEmpty() && !playing)) mediaOpen = false
        render()
    }

    private fun avgColor(b: Bitmap): Int {
        val s = Bitmap.createScaledBitmap(b, 8, 8, true)
        var r = 0; var g = 0; var bl = 0
        for (x in 0 until 8) for (y in 0 until 8) { val c = s.getPixel(x, y); r += Color.red(c); g += Color.green(c); bl += Color.blue(c) }
        return Color.rgb(r / 64, g / 64, bl / 64)
    }
    private fun brighten(c: Int): Int {
        val hsv = FloatArray(3); Color.colorToHSV(c, hsv)
        hsv[1] = maxOf(hsv[1], 0.35f); hsv[2] = maxOf(hsv[2], 0.85f)
        return Color.HSVToColor(hsv)
    }
    private fun position(): Long {
        if (!playing) return mPos
        return (mPos + (SystemClock.elapsedRealtime() - mPosAt) * mSpeed).toLong().coerceAtMost(if (mDuration > 0) mDuration else Long.MAX_VALUE)
    }

    private fun liveNow(): NotificationService.Live? = if (on("island_live")) NotificationService.live.firstOrNull() else null

    // ========================================================
    // 形と場所（画面の座標）
    private var hole: RectF? = null
    private fun screenW(): Int = if (Build.VERSION.SDK_INT >= 30) try { wm.currentWindowMetrics.bounds.width() } catch (e: Exception) { resources.displayMetrics.widthPixels } else resources.displayMetrics.widthPixels

    // インカメラの穴の場所（分からなければ画面の上の真ん中）
    private fun holeRect(): RectF {
        hole?.let { return it }
        val w = screenW()
        var r: android.graphics.Rect? = null
        try {
            if (Build.VERSION.SDK_INT >= 30) r = wm.currentWindowMetrics.windowInsets.displayCutout?.boundingRects?.filter { it.top < d(90f) }?.minByOrNull { abs(it.centerX() - w / 2) }
            else if (Build.VERSION.SDK_INT >= 29) {
                @Suppress("DEPRECATION") val disp = wm.defaultDisplay
                r = disp.cutout?.boundingRects?.filter { it.top < d(90f) }?.minByOrNull { abs(it.centerX() - w / 2) }
            }
        } catch (e: Exception) {}
        val sh = resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else d(28f).toInt() }
        // Galaxy は穴より大きな四角を返すので、真ん中だけ使い、大きさは実際の穴くらいにする
        val cx = if (r != null && r.width() < w / 2) r.exactCenterX() else w / 2f
        val cy = if (r != null && r.width() < w / 2) r.exactCenterY().coerceAtMost(sh.toFloat()) else sh / 2f
        val hr = d(6f)
        val h = RectF(cx - hr, cy - hr, cx + hr, cy + hr)
        hole = h
        return h
    }

    private fun idleRect(): RectF {
        val h = holeRect()
        val sc = prefs.getInt("island_scale", 100) / 100f
        val cx = h.centerX() + d(prefs.getInt("island_dx", 0).toFloat()); val cy = h.centerY() + d(prefs.getInt("island_dy", 0).toFloat())
        // iPhone と同じ比率（高さ:幅 = 1:3.4）。高さはカメラの穴より少し大きいくらい
        val hh = d(34f) * sc
        val ww = hh * 3.4f
        val top = maxOf(cy - hh / 2, d(4f))
        return RectF(cx - ww / 2, top, cx + ww / 2, top + hh)
    }
    private fun compactRect(side: Float): RectF { val r = idleRect(); val e = r.height() * side; return RectF(r.left - e, r.top, r.right + e, r.bottom) }
    private fun bannerRect(): RectF { val r = idleRect(); return RectF(d(10f), r.top, screenW() - d(10f), r.top + d(80f)) }
    private fun mediaRect(): RectF { val r = idleRect(); return RectF(d(10f), r.top, screenW() - d(10f), r.top + d(200f)) }

    // ========================================================
    // 窓（重ね表示）
    private var bigWindow = false

    private fun addWindow() {
        val v = IslandView(this)
        view = v
        val p = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            if (Build.VERSION.SDK_INT >= 30) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            title = "HutIsland"
        }
        lp = p
        setWindow(false, touchable = false, around = idleRect())
        try { wm.addView(v, p) } catch (e: Exception) { view = null }
        cur.set(idleRect())
    }

    // 小さい窓（島のまわりだけ）／大きい窓（広げたとき）
    private fun setWindow(big: Boolean, touchable: Boolean, around: RectF? = null) {
        val p = lp ?: return
        bigWindow = big
        val r = if (big) RectF(0f, 0f, screenW().toFloat(), mediaRect().bottom + d(16f))
            else RectF(around ?: idleRect()).apply { inset(-d(6f), 0f); top = 0f; bottom += d(6f) }
        p.x = r.left.toInt(); p.y = 0; p.width = r.width().toInt().coerceAtLeast(1); p.height = r.height().toInt().coerceAtLeast(1)
        p.flags = if (touchable) p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv() else p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { view?.let { if (it.isAttachedToWindow) wm.updateViewLayout(it, p) } } catch (e: Exception) {}
        view?.invalidate()
    }

    // ========================================================
    // いま何を出すかを決めて、形を動かす
    private val cur = RectF()
    private var anim: ValueAnimator? = null
    private var contentMode = Mode.IDLE
    private var contentKind = ""
    private var contentAlpha = 1f

    private fun render(force: Boolean = false) {
        val v = view ?: return
        val now = SystemClock.uptimeMillis()
        if (temp != null && now >= temp!!.until) temp = null
        if (banner != null && now >= banner!!.until) banner = null
        val musicOn = on("island_music") && controller != null && (playing || mediaOpen) && mTitle.isNotEmpty()
        val live = liveNow()
        var kind = ""
        val m = when {
            !on("island_on") || landscape -> Mode.HIDDEN
            mediaOpen && musicOn -> Mode.MEDIA
            banner != null -> Mode.BANNER
            temp != null -> { kind = temp!!.kind; Mode.COMPACT }
            musicOn -> { kind = "music"; Mode.COMPACT }
            live != null -> { kind = "live"; Mode.COMPACT }
            on("island_idle") -> Mode.IDLE
            else -> Mode.HIDDEN
        }
        if (!force && m == mode && kind == compactKind) { v.invalidate(); return }
        val prev = mode
        mode = m; compactKind = kind
        val target = when (m) {
            Mode.MEDIA -> mediaRect(); Mode.BANNER -> bannerRect()
            Mode.COMPACT -> compactRect(when (kind) { "charge" -> 1.9f; "ringer" -> 1.7f; "live" -> 1.3f; else -> 0.85f })
            else -> idleRect()
        }
        val big = m == Mode.MEDIA || m == Mode.BANNER
        val touch = m == Mode.MEDIA || m == Mode.BANNER || m == Mode.COMPACT
        // 窓は島のまわりだけ（ほかのボタンを邪魔しない）。動いている間は、動く範囲を包む大きさ
        if (big) setWindow(true, touch)
        else if (!bigWindow) setWindow(false, touch, RectF(cur).apply { union(target) })
        if (prev == Mode.HIDDEN && m != Mode.HIDDEN) cur.set(idleRect())
        val from = RectF(cur)
        val oldMode = contentMode
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (big || prev == Mode.MEDIA || prev == Mode.BANNER) 520 else 420
            interpolator = PathInterpolator(0.3f, 1.28f, 0.4f, 1f)
            addUpdateListener {
                val t = it.animatedValue as Float
                cur.set(from.left + (target.left - from.left) * t, from.top + (target.top - from.top) * t,
                    from.right + (target.right - from.right) * t, from.bottom + (target.bottom - from.bottom) * t)
                val f = it.animatedFraction
                if (f < 0.3f) { contentMode = oldMode; contentAlpha = 1f - f / 0.3f }
                else { contentMode = m; contentKind = kind; contentAlpha = ((f - 0.3f) / 0.5f).coerceIn(0f, 1f) }
                v.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    contentMode = m; contentKind = kind; contentAlpha = 1f
                    if (!big) setWindow(false, touch, target)
                    v.invalidate()
                }
            })
            start()
        }
    }

    // 音楽の波・時計の数字を動かす
    private val tick = object : Runnable {
        override fun run() {
            val moving = (contentMode == Mode.COMPACT && (contentKind == "music" || contentKind == "live")) || contentMode == Mode.MEDIA
            if (moving) view?.invalidate()
            // 再生中のものが変わっていないか、ときどき見直す
            if (SystemClock.uptimeMillis() % 4000 < 70) refreshControllers()
            main.postDelayed(this, if (moving) 60L else 500L)
        }
    }

    private fun sendPI(pi: PendingIntent?) {
        pi ?: return
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val o = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(this, 0, null, null, null, null, o.toBundle())
            } else pi.send()
        } catch (e: Exception) {}
    }

    private fun collapse() { mediaOpen = false; banner = null; render() }

    // ========================================================
    // 描く・さわる
    private inner class IslandView(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private var btnPrev = RectF(); private var btnPlay = RectF(); private var btnNext = RectF(); private var artArea = RectF()
        private var downX = 0f; private var downY = 0f; private var longDone = false
        private val longR = Runnable {
            longDone = true
            if (mode == Mode.COMPACT && compactKind == "music") { sendPI(controller?.sessionActivity); performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
        }

        private fun local(r: RectF): RectF { val q = lp; return RectF(r).apply { offset(-(q?.x ?: 0).toFloat(), -(q?.y ?: 0).toFloat()) } }

        override fun onDraw(c: Canvas) {
            if (mode == Mode.HIDDEN && anim?.isRunning != true) return
            val r = local(cur)
            if (r.width() < 2) return
            val rad = minOf(r.height() / 2, d(44f))
            p.color = Color.BLACK; p.shader = null; p.alpha = 255
            c.drawRoundRect(r, rad, rad, p)
            if (contentAlpha <= 0.01f) return
            c.save()
            path.reset(); path.addRoundRect(r, rad, rad, Path.Direction.CW); c.clipPath(path)
            val a = (contentAlpha * 255).toInt()
            when (contentMode) {
                Mode.COMPACT -> drawCompact(c, r, a)
                Mode.BANNER -> drawBanner(c, r, a)
                Mode.MEDIA -> drawMedia(c, r, a)
                else -> {}
            }
            c.restore()
        }

        private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, a: Int, bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT, maxW: Float = 0f) {
            tp.textSize = size; tp.color = color; tp.alpha = (Color.alpha(color) * a / 255); tp.textAlign = align
            tp.typeface = Typeface.create(font, if (bold) Typeface.BOLD else Typeface.NORMAL)
            var t = s
            if (maxW > 0 && tp.measureText(t) > maxW) { while (t.isNotEmpty() && tp.measureText("$t…") > maxW) t = t.dropLast(1); t = "$t…" }
            c.drawText(t, x, y, tp)
        }

        private fun roundBitmap(c: Canvas, b: Bitmap?, rect: RectF, rad: Float, a: Int) {
            if (b == null) { p.color = Color.DKGRAY; p.alpha = a; c.drawRoundRect(rect, rad, rad, p); return }
            c.save(); val pp = Path(); pp.addRoundRect(rect, rad, rad, Path.Direction.CW); c.clipPath(pp)
            p.alpha = a; c.drawBitmap(b, null, rect, p); c.restore(); p.alpha = 255
        }

        // 音の波（4本）
        private fun bars(c: Canvas, cx: Float, cy: Float, h: Float, color: Int, a: Int) {
            val w = h * 0.12f; val gap = h * 0.1f
            val t = SystemClock.uptimeMillis() / 1000.0
            p.color = color; p.alpha = a
            for (i in 0 until 4) {
                val k = if (playing) (0.35 + 0.65 * abs(sin(t * (5.0 + i * 1.7) + i * 1.3))).toFloat() else 0.25f
                val bh = h * k
                val x = cx - (w * 4 + gap * 3) / 2 + i * (w + gap)
                c.drawRoundRect(x, cy - bh / 2, x + w, cy + bh / 2, w / 2, w / 2, p)
            }
        }

        private fun fmt(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0); val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
        }

        private fun drawCompact(c: Canvas, r: RectF, a: Int) {
            val h = r.height(); val s = h * 0.66f
            val lx = r.left + (h - s) / 2 + h * 0.12f; val cy = r.centerY()
            when (contentKind) {
                "music" -> {
                    roundBitmap(c, mArt, RectF(lx, cy - s / 2, lx + s, cy + s / 2), s * 0.26f, a)
                    bars(c, r.right - h * 0.62f, cy, h * 0.46f, artColor, a)
                }
                "live" -> {
                    val lv = liveNow() ?: return
                    roundBitmap(c, appIcon(lv.pkg), RectF(lx, cy - s / 2, lx + s, cy + s / 2), s / 2, a)
                    val ms = if (lv.countDown) lv.base - System.currentTimeMillis() else System.currentTimeMillis() - lv.base
                    val col = if (lv.call) Color.parseColor("#30D158") else Color.parseColor("#FF9F0A")
                    text(c, fmt(ms), r.right - h * 0.45f, cy + h * 0.15f, h * 0.42f, col, a, bold = true, align = Paint.Align.RIGHT)
                }
                "charge" -> {
                    val g = Color.parseColor("#30D158")
                    text(c, "充電中", r.left + h * 0.55f, cy + h * 0.13f, h * 0.38f, g, a, bold = true)
                    // 電池の絵と％
                    val bw = h * 0.78f; val bh = h * 0.38f; val bx = r.right - h * 0.5f - bw
                    p.style = Paint.Style.STROKE; p.strokeWidth = d(1.2f); p.color = g; p.alpha = a
                    c.drawRoundRect(bx, cy - bh / 2, bx + bw, cy + bh / 2, bh * 0.3f, bh * 0.3f, p)
                    p.style = Paint.Style.FILL
                    c.drawRoundRect(bx + bw + d(1.5f), cy - bh * 0.2f, bx + bw + d(3.5f), cy + bh * 0.2f, d(1f), d(1f), p)
                    val ins = d(2.2f)
                    c.drawRoundRect(bx + ins, cy - bh / 2 + ins, bx + ins + (bw - ins * 2) * battery / 100f, cy + bh / 2 - ins, bh * 0.2f, bh * 0.2f, p)
                    text(c, "$battery%", bx - h * 0.15f, cy + h * 0.13f, h * 0.36f, g, a, bold = true, align = Paint.Align.RIGHT)
                }
                "ringer" -> {
                    val col = if (silent) Color.parseColor("#FF453A") else Color.WHITE
                    val gs = h * 0.5f
                    if (silent) { p.color = col; p.alpha = (a * 0.25f).toInt(); c.drawCircle(lx + s / 2, cy, s / 2, p) }
                    Ios.glyph(c, "bell", lx + s / 2 - gs / 2, cy - gs / 2, gs, col)
                    if (silent) { p.color = col; p.alpha = a; p.strokeWidth = d(1.8f); p.strokeCap = Paint.Cap.ROUND; c.drawLine(lx + s * 0.2f, cy - s * 0.3f, lx + s * 0.8f, cy + s * 0.3f, p) }
                    text(c, if (silent) "サイレント" else "着信", r.right - h * 0.5f, cy + h * 0.13f, h * 0.36f, if (silent) Color.parseColor("#FF9F0A") else Color.WHITE, a, bold = true, align = Paint.Align.RIGHT)
                }
            }
        }

        private fun drawBanner(c: Canvas, r: RectF, a: Int) {
            val b = banner ?: return
            val pad = d(16f); val ic = d(46f)
            val top = r.top + (r.height() - ic) / 2
            roundBitmap(c, b.icon, RectF(r.left + pad, top, r.left + pad + ic, top + ic), ic * 0.225f, a)
            val x = r.left + pad + ic + d(12f)
            val maxW = r.right - x - pad - d(30f)
            text(c, b.title, x, r.top + r.height() / 2 - d(3f), d(15.5f), Color.WHITE, a, bold = true, maxW = maxW)
            text(c, b.text, x, r.top + r.height() / 2 + d(17f), d(13.5f), Color.argb(170, 235, 235, 245), a, maxW = maxW + d(26f))
            text(c, "今", r.right - pad, r.top + r.height() / 2 - d(3f), d(12f), Color.argb(150, 235, 235, 245), a, align = Paint.Align.RIGHT)
        }

        private fun drawMedia(c: Canvas, r: RectF, a: Int) {
            val pad = d(20f); val art = d(58f)
            val ax = r.left + pad; val ay = r.top + pad
            artArea = RectF(ax, ay, r.right - pad - d(40f), ay + art)
            roundBitmap(c, mArt, RectF(ax, ay, ax + art, ay + art), d(12f), a)
            val x = ax + art + d(14f); val maxW = r.right - pad - d(44f) - x
            text(c, mTitle, x, ay + d(24f), d(16f), Color.WHITE, a, bold = true, maxW = maxW)
            text(c, mArtist, x, ay + d(46f), d(14f), Color.argb(160, 235, 235, 245), a, maxW = maxW)
            bars(c, r.right - pad - d(14f), ay + d(18f), d(18f), artColor, a)
            // 再生位置
            val py = ay + art + d(26f)
            val pos = position()
            text(c, fmt(pos), ax, py + d(4f), d(11.5f), Color.argb(150, 235, 235, 245), a)
            text(c, if (mDuration > 0) "-" + fmt(mDuration - pos) else "", r.right - pad, py + d(4f), d(11.5f), Color.argb(150, 235, 235, 245), a, align = Paint.Align.RIGHT)
            val bx1 = ax + d(44f); val bx2 = r.right - pad - d(48f)
            p.color = Color.argb(80, 255, 255, 255); p.alpha = (80 * a / 255)
            c.drawRoundRect(bx1, py - d(2.5f), bx2, py + d(2.5f), d(2.5f), d(2.5f), p)
            if (mDuration > 0) { p.color = Color.WHITE; p.alpha = a; c.drawRoundRect(bx1, py - d(2.5f), bx1 + (bx2 - bx1) * (pos.toFloat() / mDuration).coerceIn(0f, 1f), py + d(2.5f), d(2.5f), d(2.5f), p) }
            // ボタン
            val cy = r.bottom - d(40f); val cx = r.centerX(); val bs = d(44f)
            btnPrev = RectF(cx - d(96f) - bs / 2, cy - bs / 2, cx - d(96f) + bs / 2, cy + bs / 2)
            btnPlay = RectF(cx - bs / 2, cy - bs / 2, cx + bs / 2, cy + bs / 2)
            btnNext = RectF(cx + d(96f) - bs / 2, cy - bs / 2, cx + d(96f) + bs / 2, cy + bs / 2)
            p.color = Color.WHITE; p.alpha = a; p.style = Paint.Style.FILL
            fun tri(x: Float, y: Float, s: Float, dir: Int) { val q = Path(); q.moveTo(x - s / 2 * dir, y - s / 2); q.lineTo(x + s / 2 * dir, y); q.lineTo(x - s / 2 * dir, y + s / 2); q.close(); c.drawPath(q, p) }
            val ts = d(16f)
            tri(btnPrev.centerX() + ts * 0.4f, cy, ts, -1); tri(btnPrev.centerX() - ts * 0.5f, cy, ts, -1)
            tri(btnNext.centerX() - ts * 0.4f, cy, ts, 1); tri(btnNext.centerX() + ts * 0.5f, cy, ts, 1)
            if (playing) { val w = d(6f); val h = d(22f); c.drawRoundRect(cx - w * 1.6f, cy - h / 2, cx - w * 0.6f, cy + h / 2, d(2f), d(2f), p); c.drawRoundRect(cx + w * 0.6f, cy - h / 2, cx + w * 1.6f, cy + h / 2, d(2f), d(2f), p) }
            else tri(cx + d(2f), cy, d(24f), 1)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val pill = local(cur)
            when (e.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> { if (mode == Mode.MEDIA || mode == Mode.BANNER) collapse(); return true }
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; longDone = false
                    if (!pill.contains(e.x, e.y)) { if (mode == Mode.MEDIA || mode == Mode.BANNER) collapse(); return false }
                    postDelayed(longR, 500)
                    return true
                }
                MotionEvent.ACTION_MOVE -> if (abs(e.x - downX) > d(10f) || abs(e.y - downY) > d(10f)) removeCallbacks(longR)
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longR)
                    if (longDone) return true
                    if (downY - e.y > d(28f)) { collapse(); return true }        // 上にはらって閉じる
                    if (abs(e.x - downX) < d(12f) && abs(e.y - downY) < d(12f)) tap(e.x, e.y)
                }
                MotionEvent.ACTION_CANCEL -> removeCallbacks(longR)
            }
            return true
        }

        private fun tap(x: Float, y: Float) {
            val ctl = controller
            when (mode) {
                Mode.MEDIA -> when {
                    btnPrev.contains(x, y) -> { ctl?.transportControls?.skipToPrevious(); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    btnPlay.contains(x, y) -> { if (playing) ctl?.transportControls?.pause() else ctl?.transportControls?.play(); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    btnNext.contains(x, y) -> { ctl?.transportControls?.skipToNext(); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    artArea.contains(x, y) -> { sendPI(ctl?.sessionActivity); collapse() }
                }
                Mode.BANNER -> { sendPI(banner?.intent); banner = null; render() }
                Mode.COMPACT -> when (compactKind) {
                    "music" -> { mediaOpen = true; performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); render() }
                    "live" -> sendPI(liveNow()?.intent)
                    else -> { temp = null; render() }
                }
                else -> {}
            }
        }
    }
}
