package com.kooky.launcher

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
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
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.sin

// ===== ダイナミックアイランド風 =====
// インカメラ（パンチホール）のまわりの黒い丸い板。iPhone と同じく「いま続いていること」を出す
//  ・音楽／通話／タイマー・ストップウォッチ／ナビ／進み具合のあるもの（Quick Share・ダウンロード等）
//  ・充電の開始／サイレントの切り替え／おやすみモードの切り替え（少しの間だけ）
// さわり方（iPhone と同じ）：タップ＝そのアプリを開く／長押し＝広げて操作／左右にはらう＝切り替え／上にはらう＝隠す
// 2つ以上あるときは、もう1つを右側の小さな丸で出す
class IslandService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {

    companion object { @Volatile var running = false }

    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("hut", MODE_PRIVATE) }
    private lateinit var wm: WindowManager
    private var view: IslandView? = null
    private var lp: WindowManager.LayoutParams? = null
    // さわる専用の透明な窓（島の形ぴったり）。描く窓とは別にして、形が変わっても絵がずれないようにする
    private var touchView: View? = null
    private var tlp: WindowManager.LayoutParams? = null
    private var font: Typeface = Typeface.DEFAULT
    private fun d(v: Float) = v * resources.displayMetrics.density

    // ---------- 表示の種類 ----------
    private enum class Mode { HIDDEN, IDLE, COMPACT, BANNER, MEDIA, LIVEX }
    private class Temp(val kind: String, val until: Long)
    private class Banner(val pkg: String, val title: String, val text: String, val icon: Bitmap?, val intent: PendingIntent?, val until: Long)
    // 続いていること1つ分（音楽 or 通知から）
    private class Act(val id: String, val kind: String, val live: NotificationService.Live?)

    private var mode = Mode.IDLE
    private var shownId = ""          // 島に出ているもの（Act の id か temp の種類）
    private var selId: String? = null // 左右にはらって選んだもの
    private var openId: String? = null // 長押しで広げているもの
    private var temp: Temp? = null
    private var banner: Banner? = null
    private val hiddenIds = mutableSetOf<String>()
    private var landscape = false
    private var fgPkg = ""

    // 音楽
    private var msm: MediaSessionManager? = null
    private var controller: MediaController? = null
    private var playing = false
    // 一時停止した時刻（一時停止のあいだもアイランドに残して、長押しで再生し直せるようにする。15分たったら消す）
    private var pausedAt = 0L
    private var pausedState = false
    private var mTitle = ""; private var mArtist = ""; private var mArt: Bitmap? = null; private var artColor = Color.WHITE
    private var mDuration = 0L; private var mPos = 0L; private var mPosAt = 0L; private var mSpeed = 1f

    // 充電・サイレント・おやすみモード
    private var battery = 0; private var silent = false; private var dnd = false; private var ready = false

    private val iconCache = HashMap<String, Bitmap?>()

    // ========================================================
    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        font = AppFonts.typeface(this, 0)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        prefs.registerOnSharedPreferenceChangeListener(this)
        dnd = isDnd()
        addWindow()
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(rx, f, Context.RECEIVER_EXPORTED) else registerReceiver(rx, f)
        main.postDelayed({ ready = true }, 1500)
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
        try { touchView?.let { wm.removeView(it) } } catch (e: Exception) {}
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
    private fun isDnd() = try { (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL } catch (e: Exception) { false }

    // ========================================================
    // 受け取るもの
    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                // 画面が消えたら、次に点いたときのために iPhone 風のロック画面を用意しておく
                Intent.ACTION_SCREEN_OFF -> if (prefs.getBoolean("lk_on", false)) {
                    val am = getSystemService(AUDIO_SERVICE) as AudioManager
                    if (am.mode != AudioManager.MODE_IN_CALL && am.mode != AudioManager.MODE_IN_COMMUNICATION) {
                        try { startActivity(Intent(this@IslandService, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)) } catch (e: Exception) {}
                    }
                }
                Intent.ACTION_BATTERY_CHANGED -> {
                    val lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0); val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    battery = lv * 100 / maxOf(1, sc)
                }
                Intent.ACTION_POWER_CONNECTED -> if (on("island_charge")) showTemp("charge", 3200)
                AudioManager.RINGER_MODE_CHANGED_ACTION -> {
                    val m = i.getIntExtra(AudioManager.EXTRA_RINGER_MODE, AudioManager.RINGER_MODE_NORMAL)
                    val s = m != AudioManager.RINGER_MODE_NORMAL
                    if (ready && !isInitialStickyBroadcast && s != silent && on("island_ringer")) { silent = s; showTemp("ringer", 2200) }
                    silent = s
                }
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    val n = isDnd()
                    if (ready && n != dnd && on("island_focus")) { dnd = n; showTemp("focus", 2400) }
                    dnd = n
                }
            }
        }
    }

    private fun showTemp(kind: String, ms: Long) {
        temp = Temp(kind, SystemClock.uptimeMillis() + ms)
        render()
        main.postDelayed({ if (temp?.kind == kind && SystemClock.uptimeMillis() >= (temp?.until ?: 0)) { temp = null; render() } }, ms + 30)
    }

    // 通知を島に出すのは、設定でオンにしたときだけ（iPhone では通知は通知として別に出る）
    private fun onNotif(sbn: StatusBarNotification) {
        if (!prefs.getBoolean("island_notif", false)) return
        if (sbn.packageName == fgPkg) return
        val n = sbn.notification ?: return
        val ex = n.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val text = (ex.getCharSequence(Notification.EXTRA_TEXT) ?: ex.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString()?.replace("\n", " ")?.trim() ?: ""
        if (title.isEmpty() && text.isEmpty()) return
        val ms = 4200L
        banner = Banner(sbn.packageName, title.ifEmpty { appLabel(sbn.packageName) }, text, appIcon(sbn.packageName), n.contentIntent, SystemClock.uptimeMillis() + ms)
        render()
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
        } catch (e: Exception) { msm = null }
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
        val wasPaused = pausedState
        pausedState = !playing && st?.state == PlaybackState.STATE_PAUSED
        if (pausedState && !wasPaused) { pausedAt = SystemClock.elapsedRealtime(); main.postDelayed({ render() }, PAUSE_KEEP + 500) }
        val md = c?.metadata
        mTitle = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
        mArtist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val newArt = art ?: c?.packageName?.let { appIcon(it) }
        if (newArt !== mArt) { mArt = newArt; artColor = mArt?.let { brighten(avgColor(it)) } ?: Color.WHITE }
        mDuration = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        mPos = st?.position ?: 0L; mPosAt = st?.lastPositionUpdateTime ?: SystemClock.elapsedRealtime(); mSpeed = st?.playbackSpeed ?: 1f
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

    // ---------- いま続いていることの一覧 ----------
    private val PAUSE_KEEP = 15 * 60 * 1000L
    private fun musicId() = "music:${controller?.packageName}:$mTitle"

    private fun activities(): List<Act> {
        val out = mutableListOf<Act>()
        val lives = if (on("island_live")) NotificationService.live else emptyList()
        // 通話がいちばん先、次に音楽、そのあとナビ・タイマー・進み具合
        for (l in lives) if (l.call) out.add(Act("live:${l.key}", "call", l))
        val keepPaused = pausedState && SystemClock.elapsedRealtime() - pausedAt < PAUSE_KEEP
        if (on("island_music") && controller != null && (playing || keepPaused) && mTitle.isNotEmpty()) out.add(Act(musicId(), "music", null))
        for (l in lives) if (!l.call) out.add(Act("live:${l.key}", when { l.nav -> "nav"; l.chrono -> "chrono"; l.max > 0 -> "progress"; else -> "other" }, l))
        val ids = out.map { it.id }.toSet()
        hiddenIds.retainAll(ids)
        return out.filter { it.id !in hiddenIds }
    }

    private fun current(): Pair<Act?, Act?> {
        val acts = activities()
        val p = acts.firstOrNull { it.id == selId } ?: acts.firstOrNull()
        selId = p?.id
        return p to acts.firstOrNull { it !== p }
    }

    // ========================================================
    // 形と場所
    private var hole: RectF? = null
    private fun screenW(): Int = if (Build.VERSION.SDK_INT >= 30) try { wm.currentWindowMetrics.bounds.width() } catch (e: Exception) { resources.displayMetrics.widthPixels } else resources.displayMetrics.widthPixels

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
        val hh = d(34f) * sc
        val ww = hh * 3.4f
        val top = maxOf(cy - hh / 2, d(4f))
        return RectF(cx - ww / 2, top, cx + ww / 2, top + hh)
    }
    // 充電をつないだときは、iPhone と同じく画面の端近くまで横に伸ばす（端から 12dp）
    private fun chargeRect(): RectF { val r = idleRect(); return RectF(d(12f), r.top, screenW() - d(12f), r.bottom) }
    // 横に広がるのは、画面幅の 6 割まで（iPhone の充電表示なども、画面の端までは伸びない）
    private fun compactRect(side: Float): RectF {
        val r = idleRect()
        val maxE = ((screenW() * 0.62f - r.width()) / 2f).coerceAtLeast(0f)
        val e = minOf(r.height() * side, maxE)
        return RectF(r.left - e, r.top, r.right + e, r.bottom)
    }
    private fun bannerRect(): RectF { val r = idleRect(); return RectF(d(10f), r.top, screenW() - d(10f), r.top + d(80f)) }
    private fun mediaRect(): RectF { val r = idleRect(); return RectF(d(10f), r.top, screenW() - d(10f), r.top + d(200f)) }
    private fun liveRect(l: NotificationService.Live?): RectF {
        val r = idleRect()
        var h = d(84f)
        if (l != null && l.max > 0) h += d(18f)
        if (l != null && l.actions.isNotEmpty()) h += d(50f)
        return RectF(d(10f), r.top, screenW() - d(10f), r.top + h)
    }
    private fun sideFor(kind: String) = when (kind) { "charge" -> 1.15f; "ringer" -> 1.3f; "focus" -> 1.4f; "music" -> 0.85f; "nav" -> 1.5f; "progress" -> 0.85f; "other" -> 1.3f; else -> 1.3f }
    // 2つ目を出す右側の小さな丸
    private fun bubbleRect(pill: RectF): RectF { val s = pill.height(); return RectF(pill.right + d(6f), pill.top, pill.right + d(6f) + s, pill.bottom) }

    // ========================================================
    // 窓（重ね表示）：島のまわりだけ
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
        setWindow(false, touchable = false)
        try { wm.addView(v, p) } catch (e: Exception) { view = null }
        cur.set(idleRect())
        // さわる窓
        val tv = object : View(this) {
            override fun onTouchEvent(e: MotionEvent): Boolean {
                val iv = view ?: return false
                val dx = ((tlp?.x ?: 0) - (lp?.x ?: 0)).toFloat(); val dy = ((tlp?.y ?: 0) - (lp?.y ?: 0)).toFloat()
                e.offsetLocation(dx, dy)
                val r = iv.handle(e)
                e.offsetLocation(-dx, -dy)
                return r
            }
        }
        val t = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            if (Build.VERSION.SDK_INT >= 30) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            title = "HutIslandTouch"
        }
        tlp = t; touchView = tv
        try { wm.addView(tv, t) } catch (e: Exception) { touchView = null }
    }

    // さわれる範囲（null＝さわれない）
    private var touchRect: RectF? = null
    private fun setTouch(r0: RectF?) {
        val t = tlp ?: return
        if (r0 == touchRect || (r0 != null && touchRect != null && r0 == touchRect)) return
        touchRect = r0?.let { RectF(it) }
        if (r0 == null) { t.flags = t.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; t.width = 1; t.height = 1 }
        else {
            val r = RectF(r0).apply { inset(-d(4f), -d(4f)) }
            t.flags = t.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            t.x = r.left.toInt(); t.y = maxOf(0, r.top.toInt()); t.width = r.width().toInt().coerceAtLeast(1); t.height = (r.bottom - t.y).toInt().coerceAtLeast(1)
        }
        try { touchView?.let { if (it.isAttachedToWindow) wm.updateViewLayout(it, t) } } catch (e: Exception) {}
    }

    private fun setWindow(big: Boolean, touchable: Boolean, around: RectF? = null) {
        val p = lp ?: return
        bigWindow = big
        val r = if (big) RectF(0f, 0f, screenW().toFloat(), mediaRect().bottom + d(16f))
            else RectF(0f, 0f, screenW().toFloat(), idleRect().bottom + d(10f))
        if (!big && p.height == r.height().toInt() && p.width == r.width().toInt() && (p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)) return
        p.x = r.left.toInt(); p.y = 0; p.width = r.width().toInt().coerceAtLeast(1); p.height = r.height().toInt().coerceAtLeast(1)
        p.flags = if (big && touchable) p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv() else p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { view?.let { if (it.isAttachedToWindow) wm.updateViewLayout(it, p) } } catch (e: Exception) {}
        view?.invalidate()
    }

    // ========================================================
    // いま何を出すかを決めて、形を動かす
    private val cur = RectF()
    private var anim: ValueAnimator? = null
    private var drawMode = Mode.IDLE
    private var drawId = ""
    private var contentAlpha = 1f
    private var primary: Act? = null
    private var secondary: Act? = null

    private fun render(force: Boolean = false) {
        val v = view ?: return
        val now = SystemClock.uptimeMillis()
        if (temp != null && now >= temp!!.until) temp = null
        if (banner != null && now >= banner!!.until) banner = null
        val (p, s) = current()
        primary = p; secondary = s
        val openAct = (listOfNotNull(p, s) + activities()).firstOrNull { it.id == openId }
        if (openAct == null) openId = null
        var id = ""
        val m = when {
            !on("island_on") || landscape -> Mode.HIDDEN
            openAct != null -> { id = openAct.id; if (openAct.kind == "music") Mode.MEDIA else Mode.LIVEX }
            banner != null -> Mode.BANNER
            temp != null -> { id = "temp:" + temp!!.kind; Mode.COMPACT }
            p != null -> { id = p.id; Mode.COMPACT }
            on("island_idle") -> Mode.IDLE
            else -> Mode.HIDDEN
        }
        val sizeKey = if (m == Mode.LIVEX) "${openAct?.live?.max}:${openAct?.live?.actions?.size}" else ""
        if (!force && m == mode && id == shownId && sizeKey == lastSizeKey) { v.invalidate(); return }
        lastSizeKey = sizeKey
        val prev = mode
        mode = m; shownId = id
        val target = when (m) {
            Mode.MEDIA -> mediaRect(); Mode.BANNER -> bannerRect(); Mode.LIVEX -> liveRect(openAct?.live)
            Mode.COMPACT -> if (temp?.kind == "charge") chargeRect() else compactRect(sideFor(if (temp != null) temp!!.kind else p?.kind ?: ""))
            else -> idleRect()
        }
        val big = m == Mode.MEDIA || m == Mode.BANNER || m == Mode.LIVEX
        val touch = big || m == Mode.COMPACT
        val withBubble = { r: RectF -> if (m == Mode.COMPACT && temp == null && secondary != null) RectF(r).apply { union(bubbleRect(r)) } else r }
        if (big) { setWindow(true, touch); setTouch(null) }
        else if (m == Mode.COMPACT) setTouch(withBubble(RectF(target))) else setTouch(null)
        if (prev == Mode.HIDDEN && m != Mode.HIDDEN) cur.set(idleRect())
        val from = RectF(cur)
        val oldMode = drawMode; val oldId = drawId
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (big || prev == Mode.MEDIA || prev == Mode.BANNER || prev == Mode.LIVEX) 520 else 420
            interpolator = PathInterpolator(0.3f, 1.22f, 0.4f, 1f)
            addUpdateListener {
                val t = it.animatedValue as Float
                cur.set(from.left + (target.left - from.left) * t, from.top + (target.top - from.top) * t,
                    from.right + (target.right - from.right) * t, from.bottom + (target.bottom - from.bottom) * t)
                val f = it.animatedFraction
                if (f < 0.3f) { drawMode = oldMode; drawId = oldId; contentAlpha = 1f - f / 0.3f }
                else { drawMode = m; drawId = id; contentAlpha = ((f - 0.3f) / 0.5f).coerceIn(0f, 1f) }
                v.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    drawMode = m; drawId = id; contentAlpha = 1f
                    if (!big) setWindow(false, false)
                    v.invalidate()
                }
            })
            start()
        }
    }
    private var lastSizeKey = ""

    private val tick = object : Runnable {
        override fun run() {
            val moving = drawMode == Mode.COMPACT || drawMode == Mode.MEDIA || drawMode == Mode.LIVEX
            if (moving) view?.invalidate()
            if (SystemClock.uptimeMillis() % 4000 < 70) refreshControllers()
            main.postDelayed(this, if (moving) 250L else 500L)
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

    private fun openApp(a: Act?) {
        a ?: return
        if (a.kind == "music") sendPI(controller?.sessionActivity) else sendPI(a.live?.intent)
    }

    private fun collapse() { openId = null; banner = null; render() }

    // ========================================================
    // 描く・さわる
    private inner class IslandView(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private var btnPrev = RectF(); private var btnPlay = RectF(); private var btnNext = RectF(); private var openArea = RectF()
        private val actionBtns = mutableListOf<Pair<RectF, PendingIntent?>>()
        private var downX = 0f; private var downY = 0f; private var longDone = false
        private val longR = Runnable {
            longDone = true
            // 長押し：広げる（音楽なら再生の操作、ほかはボタン付きの詳細）
            if (mode == Mode.COMPACT && primary != null && temp == null) {
                openId = primary!!.id
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                render()
            }
        }

        private fun local(r: RectF): RectF { val q = lp; return RectF(r).apply { offset(-(q?.x ?: 0).toFloat(), -(q?.y ?: 0).toFloat()) } }

        override fun onDraw(c: Canvas) {
            if (mode == Mode.HIDDEN && anim?.isRunning != true) return
            val r = local(cur)
            if (r.width() < 2) return
            val rad = minOf(r.height() / 2, d(44f))
            p.color = Color.BLACK; p.alpha = 255; p.style = Paint.Style.FILL
            c.drawRoundRect(r, rad, rad, p)
            // 2つ目は右の小さな丸に
            val sec = secondary
            if (drawMode == Mode.COMPACT && temp == null && sec != null) {
                val b = bubbleRect(r)
                p.color = Color.BLACK; p.alpha = (255 * contentAlpha).toInt()
                c.drawOval(b, p)
                val s = b.height() * 0.62f
                val ic = if (sec.kind == "music") mArt else sec.live?.let { appIcon(it.pkg) }
                roundBitmap(c, ic, RectF(b.centerX() - s / 2, b.centerY() - s / 2, b.centerX() + s / 2, b.centerY() + s / 2), s / 2, (255 * contentAlpha).toInt())
            }
            if (contentAlpha <= 0.01f) return
            c.save()
            path.reset(); path.addRoundRect(r, rad, rad, Path.Direction.CW); c.clipPath(path)
            val a = (contentAlpha * 255).toInt()
            when (drawMode) {
                Mode.COMPACT -> drawCompact(c, r, a)
                Mode.BANNER -> drawBanner(c, r, a)
                Mode.MEDIA -> drawMedia(c, r, a)
                Mode.LIVEX -> drawLive(c, r, a)
                else -> {}
            }
            c.restore()
            if (playing && (drawMode == Mode.MEDIA || (drawMode == Mode.COMPACT && primary?.kind == "music" && !drawId.startsWith("temp:")) || secondary?.kind == "music")) postInvalidateOnAnimation()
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

        private fun bars(c: Canvas, cx: Float, cy: Float, h: Float, color: Int, a: Int) {
            val w = h * 0.12f; val gap = h * 0.1f
            val t = SystemClock.uptimeMillis() / 1000.0
            p.color = color; p.alpha = a; p.style = Paint.Style.FILL
            for (i in 0 until 4) {
                val k = if (playing) (0.35 + 0.65 * abs(sin(t * (5.0 + i * 1.7) + i * 1.3))).toFloat() else 0.25f
                val bh = h * k
                val x = cx - (w * 4 + gap * 3) / 2 + i * (w + gap)
                c.drawRoundRect(x, cy - bh / 2, x + w, cy + bh / 2, w / 2, w / 2, p)
            }
        }

        // 進み具合の丸
        private fun ring(c: Canvas, cx: Float, cy: Float, r: Float, frac: Float, color: Int, a: Int) {
            p.style = Paint.Style.STROKE; p.strokeWidth = r * 0.28f; p.strokeCap = Paint.Cap.ROUND
            p.color = Color.argb(70, 255, 255, 255); p.alpha = 70 * a / 255
            c.drawCircle(cx, cy, r, p)
            p.color = color; p.alpha = a
            c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * frac.coerceIn(0f, 1f), false, p)
            p.style = Paint.Style.FILL
        }

        private fun fmt(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0); val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
        }
        private fun liveTime(l: NotificationService.Live) = fmt(if (l.countDown) l.base - System.currentTimeMillis() else System.currentTimeMillis() - l.base)
        private fun liveColor(l: NotificationService.Live) = when { l.call -> Color.parseColor("#30D158"); l.chrono -> Color.parseColor("#FF9F0A"); l.max > 0 -> Color.parseColor("#0A84FF"); else -> Color.WHITE }

        private fun drawCompact(c: Canvas, r: RectF, a: Int) {
            val h = r.height(); val s = h * 0.66f
            val lx = r.left + (h - s) / 2 + h * 0.12f; val cy = r.centerY()
            val left = RectF(lx, cy - s / 2, lx + s, cy + s / 2)
            if (drawId.startsWith("temp:")) { drawTemp(c, r, a, drawId.removePrefix("temp:"), left); return }
            val act = primary ?: return
            if (act.kind == "music") {
                roundBitmap(c, mArt, left, s * 0.26f, a)
                bars(c, r.right - h * 0.62f, cy, h * 0.46f, artColor, a)
                return
            }
            val l = act.live ?: return
            roundBitmap(c, appIcon(l.pkg), left, if (l.call) s / 2 else s * 0.26f, a)
            val rx = r.right - h * 0.45f
            when (act.kind) {
                "call", "chrono" -> text(c, liveTime(l), rx, cy + h * 0.15f, h * 0.42f, liveColor(l), a, bold = true, align = Paint.Align.RIGHT)
                "progress" -> ring(c, r.right - h * 0.62f, cy, h * 0.26f, l.progress.toFloat() / maxOf(1, l.max), liveColor(l), a)
                else -> text(c, l.title.ifEmpty { l.text }, rx, cy + h * 0.14f, h * 0.38f, Color.WHITE, a, bold = true, align = Paint.Align.RIGHT, maxW = r.width() - h * 1.6f)
            }
        }

        private fun drawTemp(c: Canvas, r: RectF, a: Int, kind: String, left: RectF) {
            val h = r.height(); val cy = r.centerY(); val s = left.width()
            when (kind) {
                "charge" -> {
                    val g = Color.parseColor("#30D158")
                    text(c, "充電中", r.left + h * 0.55f, cy + h * 0.13f, h * 0.38f, g, a, bold = true)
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
                    if (silent) { p.color = col; p.alpha = a / 4; c.drawCircle(left.centerX(), cy, s / 2, p) }
                    Ios.glyph(c, "bell", left.centerX() - gs / 2, cy - gs / 2, gs, col)
                    if (silent) { p.color = col; p.alpha = a; p.strokeWidth = d(1.8f); p.strokeCap = Paint.Cap.ROUND; c.drawLine(left.left + s * 0.2f, cy - s * 0.3f, left.left + s * 0.8f, cy + s * 0.3f, p) }
                    text(c, if (silent) "サイレント" else "着信", r.right - h * 0.5f, cy + h * 0.13f, h * 0.36f, if (silent) Color.parseColor("#FF9F0A") else Color.WHITE, a, bold = true, align = Paint.Align.RIGHT)
                }
                "focus" -> {
                    // 月（おやすみモード）
                    val purple = Color.parseColor("#5E5CE6")
                    val mr = s * 0.36f
                    val moon = Path(); moon.addCircle(left.centerX(), cy, mr, Path.Direction.CW)
                    val cut = Path(); cut.addCircle(left.centerX() + mr * 0.55f, cy - mr * 0.4f, mr * 0.85f, Path.Direction.CW)
                    moon.op(cut, Path.Op.DIFFERENCE)
                    p.color = purple; p.alpha = a; c.drawPath(moon, p)
                    text(c, "おやすみモード", left.right + h * 0.25f, cy + h * 0.13f, h * 0.34f, Color.WHITE, a, bold = true)
                    text(c, if (dnd) "オン" else "オフ", r.right - h * 0.5f, cy + h * 0.13f, h * 0.34f, if (dnd) purple else Color.argb(170, 235, 235, 245), a, bold = true, align = Paint.Align.RIGHT)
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

        // 長押しで広げた：通話・タイマー・ナビ・進み具合（ボタンは、その通知についているもの）
        private fun drawLive(c: Canvas, r: RectF, a: Int) {
            val act = (listOfNotNull(primary, secondary) + activities()).firstOrNull { it.id == openId } ?: return
            val l = act.live ?: return
            val pad = d(18f); val ic = d(46f)
            val top = r.top + pad
            openArea = RectF(r.left, r.top, r.right, top + ic + d(6f))
            roundBitmap(c, appIcon(l.pkg), RectF(r.left + pad, top, r.left + pad + ic, top + ic), if (l.call) ic / 2 else ic * 0.225f, a)
            val x = r.left + pad + ic + d(12f)
            val rightW = if (l.chrono || l.call) d(90f) else if (l.max > 0) d(52f) else 0f
            val maxW = r.right - pad - rightW - x
            text(c, l.title.ifEmpty { appLabel(l.pkg) }, x, top + d(19f), d(16f), Color.WHITE, a, bold = true, maxW = maxW)
            text(c, l.text.ifEmpty { appLabel(l.pkg) }, x, top + d(40f), d(13.5f), Color.argb(170, 235, 235, 245), a, maxW = maxW)
            if (l.chrono || l.call) text(c, liveTime(l), r.right - pad, top + d(32f), d(26f), liveColor(l), a, bold = true, align = Paint.Align.RIGHT)
            else if (l.max > 0) text(c, "${l.progress * 100 / maxOf(1, l.max)}%", r.right - pad, top + d(30f), d(18f), liveColor(l), a, bold = true, align = Paint.Align.RIGHT)
            var y = top + ic + d(12f)
            if (l.max > 0) {
                p.color = Color.argb(70, 255, 255, 255); p.alpha = 70 * a / 255
                c.drawRoundRect(r.left + pad, y, r.right - pad, y + d(5f), d(2.5f), d(2.5f), p)
                p.color = liveColor(l); p.alpha = a
                c.drawRoundRect(r.left + pad, y, r.left + pad + (r.width() - pad * 2) * l.progress / maxOf(1, l.max), y + d(5f), d(2.5f), d(2.5f), p)
                y += d(18f)
            }
            actionBtns.clear()
            val acts = l.actions.take(3)
            if (acts.isNotEmpty()) {
                val gap = d(8f)
                val bw = (r.width() - pad * 2 - gap * (acts.size - 1)) / acts.size
                acts.forEachIndexed { i, ac ->
                    val br = RectF(r.left + pad + i * (bw + gap), y + d(2f), r.left + pad + i * (bw + gap) + bw, y + d(40f))
                    val t = ac.title?.toString() ?: ""
                    val danger = l.call && i == acts.size - 1 || t.contains("切") || t.contains("終了") || t.contains("キャンセル")
                    p.color = if (danger) Color.parseColor("#FF3B30") else Color.parseColor("#2C2C2E"); p.alpha = a
                    c.drawRoundRect(br, br.height() / 2, br.height() / 2, p)
                    text(c, t, br.centerX(), br.centerY() + d(5f), d(14f), Color.WHITE, a, bold = true, align = Paint.Align.CENTER, maxW = bw - d(12f))
                    actionBtns.add(br to ac.actionIntent)
                }
            }
        }

        private fun drawMedia(c: Canvas, r: RectF, a: Int) {
            val pad = d(20f); val art = d(58f)
            val ax = r.left + pad; val ay = r.top + pad
            openArea = RectF(ax, ay, r.right - pad - d(40f), ay + art)
            roundBitmap(c, mArt, RectF(ax, ay, ax + art, ay + art), d(12f), a)
            val x = ax + art + d(14f); val maxW = r.right - pad - d(44f) - x
            text(c, mTitle, x, ay + d(24f), d(16f), Color.WHITE, a, bold = true, maxW = maxW)
            text(c, mArtist, x, ay + d(46f), d(14f), Color.argb(160, 235, 235, 245), a, maxW = maxW)
            bars(c, r.right - pad - d(14f), ay + d(18f), d(18f), artColor, a)
            val py = ay + art + d(26f)
            val pos = position()
            text(c, fmt(pos), ax, py + d(4f), d(11.5f), Color.argb(150, 235, 235, 245), a)
            text(c, if (mDuration > 0) "-" + fmt(mDuration - pos) else "", r.right - pad, py + d(4f), d(11.5f), Color.argb(150, 235, 235, 245), a, align = Paint.Align.RIGHT)
            val bx1 = ax + d(44f); val bx2 = r.right - pad - d(48f)
            p.color = Color.argb(80, 255, 255, 255); p.alpha = (80 * a / 255)
            c.drawRoundRect(bx1, py - d(2.5f), bx2, py + d(2.5f), d(2.5f), d(2.5f), p)
            if (mDuration > 0) { p.color = Color.WHITE; p.alpha = a; c.drawRoundRect(bx1, py - d(2.5f), bx1 + (bx2 - bx1) * (pos.toFloat() / mDuration).coerceIn(0f, 1f), py + d(2.5f), d(2.5f), d(2.5f), p) }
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

        override fun onTouchEvent(e: MotionEvent): Boolean = handle(e)

        fun handle(e: MotionEvent): Boolean {
            val pill = local(cur)
            val bubble = if (mode == Mode.COMPACT && temp == null && secondary != null) bubbleRect(pill) else null
            val expanded = mode == Mode.MEDIA || mode == Mode.BANNER || mode == Mode.LIVEX
            when (e.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> { if (expanded) collapse(); return true }
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; longDone = false
                    val inside = pill.contains(e.x, e.y) || bubble?.contains(e.x, e.y) == true
                    if (!inside) { if (expanded) collapse(); return false }
                    if (pill.contains(e.x, e.y)) postDelayed(longR, 450)
                    return true
                }
                MotionEvent.ACTION_MOVE -> if (abs(e.x - downX) > d(10f) || abs(e.y - downY) > d(10f)) removeCallbacks(longR)
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longR)
                    if (longDone) return true
                    val dx = e.x - downX; val dy = e.y - downY
                    when {
                        // 上にはらう：広げていれば閉じる。小さいときは、そのアクティビティを隠す
                        -dy > d(24f) && abs(dy) > abs(dx) -> {
                            if (expanded) collapse()
                            else if (mode == Mode.COMPACT) { if (temp != null) temp = null else primary?.let { hiddenIds.add(it.id) }; selId = null; render() }
                        }
                        // 左右にはらう：2つ以上あるときに切り替え
                        abs(dx) > d(26f) && abs(dx) > abs(dy) && mode == Mode.COMPACT && secondary != null -> {
                            val acts = activities()
                            val i = acts.indexOfFirst { it.id == selId }
                            selId = acts[((if (i < 0) 0 else i) + (if (dx < 0) 1 else -1) + acts.size) % acts.size].id
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            render()
                        }
                        abs(dx) < d(12f) && abs(dy) < d(12f) -> tap(e.x, e.y, bubble)
                    }
                }
                MotionEvent.ACTION_CANCEL -> removeCallbacks(longR)
            }
            return true
        }

        private fun tap(x: Float, y: Float, bubble: RectF?) {
            val ctl = controller
            when (mode) {
                Mode.MEDIA -> when {
                    btnPrev.contains(x, y) -> { ctl?.transportControls?.skipToPrevious(); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    btnPlay.contains(x, y) -> { if (playing) ctl?.transportControls?.pause() else ctl?.transportControls?.play(); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    btnNext.contains(x, y) -> { ctl?.transportControls?.skipToNext(); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    openArea.contains(x, y) -> { sendPI(ctl?.sessionActivity); collapse() }
                }
                Mode.LIVEX -> {
                    val btn = actionBtns.firstOrNull { it.first.contains(x, y) }
                    if (btn != null) { sendPI(btn.second); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    else if (openArea.contains(x, y)) { openApp((listOfNotNull(primary, secondary) + activities()).firstOrNull { it.id == openId }); collapse() }
                }
                Mode.BANNER -> { sendPI(banner?.intent); banner = null; render() }
                Mode.COMPACT -> {
                    // タップ：そのアプリを開く（iPhone と同じ）
                    if (bubble != null && bubble.contains(x, y)) openApp(secondary)
                    else if (temp != null) { temp = null; render() }
                    else openApp(primary)
                }
                else -> {}
            }
        }
    }
}
