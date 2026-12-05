package com.kooky.launcher

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.provider.AlarmClock
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import java.io.File
import java.util.concurrent.TimeUnit
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions

// ===== iPhone 風のロック画面 =====
// Android 本来のロック画面（PIN・指紋）の上に重ねて出す。上にはらうと、本来のロック解除へ進む
// 長押しで「カスタマイズ」：時計の文字と色、日付の行、時計の下のウィジェット、壁紙
class LockActivity : Activity() {

    companion object { const val EXTRA_EDIT = "edit" }

    private val prefs by lazy { getSharedPreferences("hut", MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private lateinit var font: Typeface
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float) = v * resources.displayMetrics.density
    private val statusH by lazy { resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(28) } }
    private val navH by lazy { resources.getIdentifier("navigation_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(16) } }
    private val ease = PathInterpolator(0.25f, 1f, 0.35f, 1f)

    private lateinit var root: FrameLayout
    private lateinit var stage: FrameLayout       // 壁紙と中身（編集のときに小さくする）
    private lateinit var wall: ImageView
    private lateinit var dim: View
    private lateinit var content: FrameLayout
    private lateinit var statusBar: StatusBarView
    private lateinit var dateLine: TextView
    private lateinit var clock: LockClock
    private lateinit var widgetRow: LinearLayout
    private lateinit var notifCol: LinearLayout
    private var media: LockMedia? = null
    private var flashBtn: View? = null
    private lateinit var ctlL: FrameLayout
    private lateinit var ctlR: FrameLayout
    private lateinit var bottomWidgets: FrameLayout
    private var filterName: TextView? = null
    private var filterDots: View? = null
    private var editBar: View? = null
    private var sheet: View? = null
    private var editing = false
    private var battery = 0; private var charging = false
    private var torchOn = false
    private var torchId: String? = null
    private var snapshot: Map<String, Any?> = emptyMap()

    // 選べるもの
    private val FONT_NAMES = listOf("標準", "細め", "ふつう", "明朝")
    private val TALL = listOf(1f, 1.3f, 1.6f, 2f)
    private val COLORS = listOf(Color.WHITE, Color.parseColor("#FFE58A"), Color.parseColor("#FFB0B8"), Color.parseColor("#A8D8FF"),
        Color.parseColor("#B5F2C8"), Color.parseColor("#D8BCFF"), Color.parseColor("#FFC285"), Color.parseColor("#1C1C1E"))
    private val INLINE = listOf("date" to "日付のみ", "weather" to "天気", "battery" to "バッテリー", "alarm" to "次のアラーム", "event" to "次の予定")
    private val WIDGETS = listOf("battery" to "バッテリー", "weather" to "天気", "date" to "日付", "alarm" to "アラーム", "event" to "次の予定（横長）", "weatherw" to "天気（横長）")
    private fun slots(k: String) = if (k == "event" || k == "weatherw") 2 else 1
    // 写真の色味（iOS の「写真スタイル」のかわり。編集中に左右にはらって切り替え）
    private val FILTERS = listOf("ナチュラル", "鮮やか", "暖かい", "涼しい", "白黒", "セピア", "デュオトーン", "カラーウォッシュ")
    // 左下・右下のボタン
    private val CONTROLS = listOf("flash" to "ライト", "camera" to "カメラ", "timer" to "タイマー", "calc" to "計算機", "recorder" to "ボイスメモ", "none" to "なし")

    // ========================================================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        font = AppFonts.typeface(this, 0)
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        else {
            @Suppress("DEPRECATION") val f = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
            window.addFlags(f)
        }
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN
        }
        // 何かあっても閉じ込めない：作るのに失敗したら記録して閉じる
        try { build() } catch (e: Throwable) { fail(e); return }
        // Android のステータスバーを隠すのは、画面ができてから（先にやると落ちる）
        if (Build.VERSION.SDK_INT >= 30) try { window.insetsController?.hide(WindowInsets.Type.statusBars()) } catch (e: Throwable) {}
        if (intent?.getBooleanExtra(EXTRA_EDIT, false) == true) main.post { try { enterEdit() } catch (e: Throwable) { fail(e) } }
        findTorch()
    }

    private fun fail(e: Throwable) {
        HutApp.record(this, e)
        prefs.edit().putBoolean("lk_on", false).apply()
        finish()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_EDIT, false) == true) { if (!editing) enterEdit() }
        else { if (editing) exitEdit(save = true); content.translationY = 0f; content.alpha = 1f }
    }

    override fun onResume() {
        super.onResume()
        val f = IntentFilter().apply { addAction(Intent.ACTION_TIME_TICK); addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_BATTERY_CHANGED); addAction(Intent.ACTION_USER_PRESENT) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(rx, f, Context.RECEIVER_EXPORTED) else registerReceiver(rx, f)
        NotificationService.lockChange = { runOnUiThread { refreshNotifs() } }
        if (!::content.isInitialized) return
        try {
            Weather.load(this) { try { refreshAll() } catch (e: Throwable) { fail(e) } }
            content.translationY = 0f; content.alpha = 1f
            refreshAll()
            media?.start()
        } catch (e: Throwable) { fail(e) }
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(rx) } catch (e: Exception) {}
        NotificationService.lockChange = null
        media?.stop()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (sheet != null) closeSheet() else if (editing) exitEdit(save = false) }

    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0); val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    battery = lv * 100 / maxOf(1, sc)
                    val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
                    charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
                    statusBar.battery = battery; statusBar.charging = charging
                    refreshWidgets(); refreshDate()
                }
                // 指紋などで本来のロックが外れたら、こちらも閉じる
                Intent.ACTION_USER_PRESENT -> if (!editing) finishQuiet()
                else -> { refreshClock(); refreshDate(); refreshWidgets() }
            }
        }
    }

    // ========================================================
    // 画面づくり
    private fun build() {
        val longR = Runnable { if (!editing) { root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); requestEdit() } }
        root = object : FrameLayout(this) {
            var sy = 0f; var sx = 0f; var fromBottom = false
            override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
                if (editing) return false
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { sy = e.y; sx = e.x; fromBottom = e.y > height * 0.82f }
                    MotionEvent.ACTION_MOVE -> if (fromBottom && sy - e.y > dp(24)) return true
                }
                return false
            }
            override fun onTouchEvent(e: MotionEvent): Boolean {
                if (editing) {
                    // 編集中：写真のところを左右にはらうと色味が変わる
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { sx = e.x; sy = e.y }
                        MotionEvent.ACTION_UP -> {
                            val dx = e.x - sx
                            if (sheet == null && abs(dx) > dp(60) && abs(dx) > abs(e.y - sy) * 1.5f) shiftFilter(if (dx < 0) 1 else -1)
                        }
                    }
                    return true
                }
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { sy = e.y; sx = e.x; removeCallbacks(longR); postDelayed(longR, 550); return true }
                    MotionEvent.ACTION_MOVE -> {
                        if (abs(e.y - sy) > dp(10) || abs(e.x - sx) > dp(10)) removeCallbacks(longR)
                        val dy = (e.y - sy).coerceAtMost(0f); content.translationY = dy * 0.6f; content.alpha = 1f + dy / height * 1.5f
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        removeCallbacks(longR)
                        if (sy - e.y > dp(90)) unlockThen(null)
                        else { content.animate().translationY(0f).alpha(1f).setDuration(220).start() }
                    }
                }
                return true
            }
        }
        stage = FrameLayout(this)
        root.addView(stage, FrameLayout.LayoutParams(-1, -1))
        wall = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        stage.addView(wall, FrameLayout.LayoutParams(-1, -1))
        dim = View(this).apply { setBackgroundColor(Color.BLACK) }
        stage.addView(dim, FrameLayout.LayoutParams(-1, -1))
        content = FrameLayout(this)
        stage.addView(content, FrameLayout.LayoutParams(-1, -1))

        statusBar = StatusBarView(this).apply { font = this@LockActivity.font; showPct = prefs.getBoolean("bar_pct", false) }
        content.addView(statusBar, FrameLayout.LayoutParams(-1, statusH, Gravity.TOP))

        val top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        dateLine = TextView(this).apply { textSize = 19f; setTypeface(font, Typeface.BOLD); gravity = Gravity.CENTER; setPadding(dp(12), dp(2), dp(12), dp(2)); setShadowLayer(dpf(6f), 0f, 0f, Color.argb(50, 0, 0, 0)) }
        top.addView(dateLine, LinearLayout.LayoutParams(-2, -2))
        clock = LockClock(this).apply { fgMatrix = { depthMatrix() } }
        top.addView(clock, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
        widgetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dp(8), dp(6), dp(8), dp(6)); minimumHeight = dp(74); minimumWidth = dp(300) }
        top.addView(widgetRow, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        content.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = statusH + dp(26) })

        bottomWidgets = FrameLayout(this)
        content.addView(bottomWidgets, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = navH + dp(112) })
        notifCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // 再生中の音楽・動画（ロックを外さずに操作できる）
        media = LockMedia(this, font) { pi -> unlockThen { sendPI(pi) } }
        content.addView(notifCol, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), navH + dp(118)) })

        ctlL = FrameLayout(this).apply { clipChildren = false }
        ctlR = FrameLayout(this).apply { clipChildren = false }
        content.addView(ctlL, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(38), 0, 0, navH + dp(34)) })
        content.addView(ctlR, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(38), navH + dp(34)) })
        buildControls()
        placeWidgetRow()
        setContentView(root)
        applyWallpaper()
        applyClockStyle()
    }

    // 懐中電灯・カメラ（iPhone と同じく、少し長押しで動く）
    private fun roundButton(kind: String, act: () -> Unit): View = object : View(this) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val r = width / 2f
            p.style = Paint.Style.FILL
            p.color = if (kind == "flash" && torchOn) Color.WHITE else Color.argb(80, 0, 0, 0)
            c.drawCircle(r, r, r, p)
            val ink = if (kind == "flash" && torchOn) Color.BLACK else Color.WHITE
            p.color = ink; p.style = Paint.Style.STROKE; p.strokeWidth = dpf(1.8f); p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
            if (kind == "flash") {
                val path = Path()
                path.moveTo(r - r * 0.28f, r * 0.55f); path.lineTo(r + r * 0.28f, r * 0.55f); path.lineTo(r + r * 0.28f, r * 0.8f)
                path.lineTo(r + r * 0.14f, r * 1.05f); path.lineTo(r + r * 0.14f, r * 1.5f); path.lineTo(r - r * 0.14f, r * 1.5f)
                path.lineTo(r - r * 0.14f, r * 1.05f); path.lineTo(r - r * 0.28f, r * 0.8f); path.close()
                c.drawPath(path, p)
                c.drawLine(r - r * 0.28f, r * 0.8f, r + r * 0.28f, r * 0.8f, p)
            } else if (kind == "timer") {
                c.drawCircle(r, r * 1.06f, r * 0.42f, p)
                c.drawLine(r, r * 1.06f, r, r * 0.8f, p); c.drawLine(r, r * 1.06f, r * 1.2f, r * 1.18f, p)
                c.drawLine(r * 0.86f, r * 0.5f, r * 1.14f, r * 0.5f, p)
            } else if (kind == "calc") {
                c.drawRoundRect(r * 0.62f, r * 0.5f, r * 1.38f, r * 1.5f, r * 0.12f, r * 0.12f, p)
                c.drawLine(r * 0.78f, r * 0.74f, r * 1.22f, r * 0.74f, p)
                p.style = Paint.Style.FILL
                for (yy in 0..1) for (xx in 0..1) c.drawCircle(r * (0.84f + xx * 0.32f), r * (1.04f + yy * 0.26f), r * 0.06f, p)
            } else if (kind == "recorder") {
                Ios.glyph(c, "mic", r * 0.55f, r * 0.55f, r * 0.9f, ink)
            } else {
                c.drawRoundRect(r * 0.5f, r * 0.72f, r * 1.5f, r * 1.42f, r * 0.12f, r * 0.12f, p)
                c.drawCircle(r, r * 1.07f, r * 0.2f, p)
                c.drawLine(r * 0.78f, r * 0.72f, r * 0.86f, r * 0.58f, p); c.drawLine(r * 0.86f, r * 0.58f, r * 1.14f, r * 0.58f, p); c.drawLine(r * 1.14f, r * 0.58f, r * 1.22f, r * 0.72f, p)
            }
        }
    }.apply {
        val hold = Runnable { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); act(); invalidate() }
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.animate().scaleX(1.15f).scaleY(1.15f).setDuration(150).start(); v.postDelayed(hold, 380) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.removeCallbacks(hold); v.animate().scaleX(1f).scaleY(1f).setDuration(150).start() }
            }
            true
        }
    }

    private fun findTorch() {
        try {
            val cm = getSystemService(CAMERA_SERVICE) as CameraManager
            torchId = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            cm.registerTorchCallback(object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(id: String, enabled: Boolean) { if (id == torchId) { torchOn = enabled; flashBtn?.invalidate() } }
            }, main)
        } catch (e: Exception) {}
    }

    private fun toggleTorch() {
        val id = torchId ?: return
        try { (getSystemService(CAMERA_SERVICE) as CameraManager).setTorchMode(id, !torchOn) } catch (e: Exception) {}
    }

    private fun openCamera() {
        try { startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: Exception) { unlockThen { try { startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (x: Exception) {} } }
    }

    private fun startAny(vararg list: Intent): Boolean {
        for (i in list) try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (e: Exception) {}
        return false
    }

    private fun pkgIntent(pkg: String): Intent = packageManager.getLaunchIntentForPackage(pkg) ?: Intent("none.$pkg")

    private fun runControl(k: String) {
        when (k) {
            "flash" -> toggleTorch()
            "camera" -> openCamera()
            "timer" -> unlockThen { startAny(Intent(AlarmClock.ACTION_SHOW_TIMERS), Intent(AlarmClock.ACTION_SHOW_ALARMS), pkgIntent("com.sec.android.app.clockpackage")) }
            "calc" -> unlockThen { startAny(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR), pkgIntent("com.sec.android.app.popupcalculator"), pkgIntent("com.google.android.calculator")) }
            "recorder" -> unlockThen { startAny(pkgIntent("com.sec.android.app.voicenote"), Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION)) }
        }
    }

    private fun ctlKind(side: String) = prefs.getString("lk_ctl_$side", if (side == "l") "flash" else "camera")!!

    // 左下・右下のボタンを作る（編集中は − で外せて、空いたところは ＋ で選べる）
    private fun buildControls() {
        flashBtn = null
        for ((side, box) in listOf("l" to ctlL, "r" to ctlR)) {
            box.removeAllViews()
            val k = ctlKind(side)
            if (k == "none") {
                if (editing) box.addView(object : View(this) {
                    val pp = Paint(Paint.ANTI_ALIAS_FLAG)
                    override fun onDraw(c: Canvas) {
                        val r = width / 2f
                        pp.style = Paint.Style.FILL; pp.color = Color.argb(70, 255, 255, 255); c.drawCircle(r, r, r, pp)
                        Ios.glyph(c, "plus", r * 0.5f, r * 0.5f, r, Color.WHITE)
                    }
                }.apply { setOnClickListener { openControlSheet(side) } }, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER))
                continue
            }
            val b = roundButton(k) { runControl(k) }
            if (k == "flash") flashBtn = b
            box.addView(b, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER))
            if (editing) {
                b.setOnTouchListener(null); b.setOnClickListener { openControlSheet(side) }
                box.addView(object : View(this) {
                    val pp = Paint(Paint.ANTI_ALIAS_FLAG)
                    override fun onDraw(c: Canvas) {
                        val r = width / 2f
                        pp.style = Paint.Style.FILL; pp.color = Color.argb(235, 90, 90, 96); c.drawCircle(r, r, r, pp)
                        pp.color = Color.WHITE; pp.strokeWidth = dpf(2.2f); pp.strokeCap = Paint.Cap.ROUND
                        c.drawLine(r * 0.55f, r, r * 1.45f, r, pp)
                    }
                }.apply { setOnClickListener { prefs.edit().putString("lk_ctl_$side", "none").apply(); buildControls() } },
                    FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.START))
            }
        }
    }

    private fun openControlSheet(side: String) {
        openSheet(if (side == "l") "左下のボタン" else "右下のボタン") { box ->
            val cur = ctlKind(side)
            box.addView(chipRow(CONTROLS.map { (k, n) -> chip(n, k == cur) { prefs.edit().putString("lk_ctl_$side", k).apply(); buildControls(); closeSheet() } }))
        }
    }

    // ========================================================
    // 写真の色味
    private fun filterMatrix(i: Int): ColorMatrix? {
        val m = ColorMatrix()
        fun lumRow(a: Int, b: Int): FloatArray { val k = (b - a) / 255f; return floatArrayOf(k * 0.299f, k * 0.587f, k * 0.114f, 0f, a.toFloat()) }
        when (i) {
            1 -> m.setSaturation(1.45f)
            2 -> m.set(floatArrayOf(1.08f, 0f, 0f, 0f, 14f, 0f, 1.0f, 0f, 0f, 5f, 0f, 0f, 0.86f, 0f, -8f, 0f, 0f, 0f, 1f, 0f))
            3 -> m.set(floatArrayOf(0.9f, 0f, 0f, 0f, -6f, 0f, 1.0f, 0f, 0f, 2f, 0f, 0f, 1.1f, 0f, 14f, 0f, 0f, 0f, 1f, 0f))
            4 -> { m.setSaturation(0f); m.postConcat(ColorMatrix(floatArrayOf(1.2f, 0f, 0f, 0f, -22f, 0f, 1.2f, 0f, 0f, -22f, 0f, 0f, 1.2f, 0f, -22f, 0f, 0f, 0f, 1f, 0f))) }
            5 -> m.set(lumRow(40, 255) + lumRow(30, 225) + lumRow(18, 180) + floatArrayOf(0f, 0f, 0f, 1f, 0f))
            6 -> m.set(lumRow(10, 150) + lumRow(25, 205) + lumRow(70, 255) + floatArrayOf(0f, 0f, 0f, 1f, 0f))
            7 -> { m.setSaturation(0.25f); m.postConcat(ColorMatrix(floatArrayOf(0.92f, 0f, 0f, 0f, 22f, 0f, 0.92f, 0f, 0f, 10f, 0f, 0f, 0.92f, 0f, 28f, 0f, 0f, 0f, 1f, 0f))) }
            else -> return null
        }
        return m
    }

    private fun dimAmount() = if (prefs.getBoolean("lk_dim", true)) 0.18f else 0f

    private fun applyFilter() {
        val m = filterMatrix(prefs.getInt("lk_filter", 0))
        wall.colorFilter = m?.let { ColorMatrixColorFilter(it) }
        // 人物の切り抜きにも同じ色味と暗さをかける（時計のところだけ明るく見えないように）
        val fm = ColorMatrix(m ?: ColorMatrix())
        val k = 1f - dimAmount()
        fm.postConcat(ColorMatrix().apply { setScale(k, k, k, 1f) })
        clock.fgFilter = ColorMatrixColorFilter(fm)
        clock.invalidate()
    }

    private fun shiftFilter(dir: Int) {
        val i = (prefs.getInt("lk_filter", 0) + dir).coerceIn(0, FILTERS.size - 1)
        if (i == prefs.getInt("lk_filter", 0)) return
        prefs.edit().putInt("lk_filter", i).apply()
        root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        wall.alpha = 0.55f; wall.animate().alpha(1f).setDuration(260).start()
        applyFilter(); updateFilterLabel()
    }

    private fun updateFilterLabel() {
        filterName?.text = FILTERS[prefs.getInt("lk_filter", 0).coerceIn(0, FILTERS.size - 1)]
        filterDots?.invalidate()
    }

    // 奥行き：切り抜いた人物を、時計の位置に合わせる行列
    private fun offsetIn(v: View, anc: View): FloatArray {
        var x = 0f; var y = 0f; var cur: View? = v
        while (cur != null && cur !== anc) { x += cur.left + cur.translationX; y += cur.top + cur.translationY; cur = cur.parent as? View }
        return floatArrayOf(x, y)
    }

    private fun depthMatrix(): Matrix? {
        val b = clock.fg ?: return null
        val vw = wall.width.toFloat(); val vh = wall.height.toFloat()
        if (vw <= 0f || vh <= 0f) return null
        val s = maxOf(vw / b.width, vh / b.height)
        val dx = (vw - b.width * s) / 2f; val dy = (vh - b.height * s) / 2f
        val o = offsetIn(clock, stage); val w = offsetIn(wall, stage)
        return Matrix().apply { setScale(s, s); postTranslate(dx + w[0] - o[0], dy + w[1] - o[1]) }
    }

    // ========================================================
    // ロックを開ける：中身が上へ消えていき、本来のロック解除（指紋・PIN）へ
    private fun unlockThen(after: (() -> Unit)?) {
        if (editing) return
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        content.animate().translationY(-content.height * 0.25f).alpha(0f).setDuration(240).setInterpolator(ease).start()
        if (km.isKeyguardLocked && Build.VERSION.SDK_INT >= 26) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { after?.invoke(); finishQuiet() }
                override fun onDismissCancelled() { content.animate().translationY(0f).alpha(1f).setDuration(220).start() }
                override fun onDismissError() { content.animate().translationY(0f).alpha(1f).setDuration(220).start() }
            })
        } else { main.postDelayed({ after?.invoke(); finishQuiet() }, 200) }
    }

    private fun finishQuiet() {
        if (isFinishing) return
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, android.R.anim.fade_out)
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

    // ========================================================
    // 中身の更新
    private fun refreshAll() { refreshClock(); refreshDate(); refreshWidgets(); refreshNotifs() }

    private fun refreshClock() {
        val now = Calendar.getInstance()
        clock.text = "${now.get(Calendar.HOUR_OF_DAY)}:${"%02d".format(now.get(Calendar.MINUTE))}"
        statusBar.invalidate()
    }

    private fun fontFor(i: Int): Typeface = when (i) {
        1 -> Typeface.create("sans-serif-thin", Typeface.NORMAL)
        2 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
        3 -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
        else -> Typeface.create(font, Typeface.BOLD)
    }

    private fun applyClockStyle() {
        val col = COLORS[prefs.getInt("lk_color", 0).coerceIn(0, COLORS.size - 1)]
        clock.face = fontFor(prefs.getInt("lk_font", 0))
        val base = if (prefs.getBoolean("lk_big", false) && widgetList().isEmpty()) 120f else 96f
        clock.sizePx = dpf(base)
        // 縦に伸ばす（iOS 26 の背の高い時計）
        clock.stretch = tallNow()
        clock.color = col
        clock.glass = prefs.getInt("lk_cstyle", 0) == 1
        dateLine.setTextColor(if (col == COLORS.last()) col else Color.argb(235, Color.red(col), Color.green(col), Color.blue(col)))
    }

    private fun tallNow(): Float = if (prefs.contains("lk_tallf")) prefs.getFloat("lk_tallf", 1f) else TALL[prefs.getInt("lk_tall", 0).coerceIn(0, TALL.size - 1)]

    // ウィジェットを時計の下に置くか、下のほうに置くか
    private fun placeWidgetRow() {
        (widgetRow.parent as? ViewGroup)?.removeView(widgetRow)
        val bottom = prefs.getString("lk_wpos", "top") == "bottom"
        if (bottom) bottomWidgets.addView(widgetRow, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL))
        else (clock.parent as LinearLayout).addView(widgetRow, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        val extra = if (bottom && widgetList().isNotEmpty()) dp(86) else 0
        (notifCol.layoutParams as? FrameLayout.LayoutParams)?.let { it.bottomMargin = navH + dp(118) + extra; notifCol.layoutParams = it }
    }

    private fun nextAlarm(): String? = try {
        val t = (getSystemService(ALARM_SERVICE) as AlarmManager).nextAlarmClock?.triggerTime
        if (t == null) null else Calendar.getInstance().apply { timeInMillis = t }.let { c -> "${c.get(Calendar.HOUR_OF_DAY)}:${"%02d".format(c.get(Calendar.MINUTE))}" }
    } catch (e: Exception) { null }

    private var nextEvent: Pair<String, String>? = null   // （タイトル, 時刻）
    private var eventLoadedAt = 0L
    private fun loadEvent() {
        eventLoadedAt = System.currentTimeMillis()
        if (!prefs.getBoolean("cal_events", false) || checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) { nextEvent = null; return }
        thread {
            var ev: Pair<String, String>? = null
            try {
                val now = System.currentTimeMillis()
                val b = CalendarContract.Instances.CONTENT_URI.buildUpon()
                ContentUris.appendId(b, now); ContentUris.appendId(b, now + 24 * 3600_000L)
                contentResolver.query(b.build(), arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY),
                    null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
                    if (c.moveToFirst()) {
                        val bg = Calendar.getInstance().apply { timeInMillis = c.getLong(1) }
                        ev = (c.getString(0) ?: "予定") to (if (c.getInt(2) == 1) "終日" else "${bg.get(Calendar.HOUR_OF_DAY)}:${"%02d".format(bg.get(Calendar.MINUTE))}")
                    }
                }
            } catch (e: Exception) {}
            runOnUiThread { nextEvent = ev; refreshDate(); refreshWidgets() }
        }
    }

    private fun refreshDate() {
        val now = Calendar.getInstance()
        val date = SimpleDateFormat("M月d日 EEEE", Locale.JAPANESE).format(now.time)
        val w = Weather.cur
        dateLine.text = when (prefs.getString("lk_inline", "date")) {
            "weather" -> if (w != null) "${SimpleDateFormat("d日(E)", Locale.JAPANESE).format(now.time)}  ${Weather.name(w.code)} ${w.temp}°" else date
            "battery" -> "${SimpleDateFormat("d日(E)", Locale.JAPANESE).format(now.time)}  🔋 $battery%"
            "alarm" -> "${SimpleDateFormat("d日(E)", Locale.JAPANESE).format(now.time)}  ⏰ ${nextAlarm() ?: "なし"}"
            "event" -> "${SimpleDateFormat("d日(E)", Locale.JAPANESE).format(now.time)}  ${nextEvent?.let { "${it.second} ${it.first}" } ?: "予定なし"}"
            else -> date
        }
    }

    private fun widgetList() = prefs.getString("lk_widgets", "battery,weather,date")!!.split(",").filter { it.isNotEmpty() }

    private fun refreshWidgets() {
        if ((widgetList().contains("event") || prefs.getString("lk_inline", "") == "event") && System.currentTimeMillis() - eventLoadedAt > 5 * 60_000L) loadEvent()
        widgetRow.removeAllViews()
        if (editing && widgetList().isEmpty()) widgetRow.addView(TextView(this).apply {
            text = "＋ ウィジェットを追加"; textSize = 14f; setTypeface(font, Typeface.BOLD); setTextColor(Color.argb(220, 255, 255, 255)); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(260), dp(56)))
        for (k in widgetList()) {
            val v = LockWidget(this, k)
            widgetRow.addView(v, LinearLayout.LayoutParams(if (slots(k) == 2) dp(136) else dp(62), dp(62)).apply { setMargins(dp(5), 0, dp(5), 0) })
        }
        applyClockStyle()
    }

    // 時計の下の小さなウィジェット（iPhone のロック画面と同じ、白い線と半透明の丸）
    private inner class LockWidget(ctx: Context, private val kind: String) : View(ctx) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val col = COLORS[prefs.getInt("lk_color", 0).coerceIn(0, COLORS.size - 1)]
            p.style = Paint.Style.FILL; p.color = Color.argb(60, 255, 255, 255)
            if (slots(kind) == 1) c.drawCircle(w / 2, h / 2, h / 2, p) else c.drawRoundRect(0f, 0f, w, h, dpf(16f), dpf(16f), p)
            fun t(s: String, x: Float, y: Float, size: Float, bold: Boolean = true, align: Paint.Align = Paint.Align.CENTER, maxW: Float = 0f) {
                p.style = Paint.Style.FILL; p.color = col; p.textSize = dpf(size); p.textAlign = align
                p.typeface = Typeface.create(font, if (bold) Typeface.BOLD else Typeface.NORMAL)
                var str = s
                if (maxW > 0 && p.measureText(str) > maxW) { while (str.isNotEmpty() && p.measureText("$str…") > maxW) str = str.dropLast(1); str = "$str…" }
                c.drawText(str, x, y, p)
            }
            val cx = w / 2; val cy = h / 2
            when (kind) {
                "battery" -> {
                    p.style = Paint.Style.STROKE; p.strokeWidth = dpf(4f); p.strokeCap = Paint.Cap.ROUND
                    p.color = Color.argb(70, 255, 255, 255); c.drawCircle(cx, cy, h * 0.36f, p)
                    p.color = col; c.drawArc(RectF(cx - h * 0.36f, cy - h * 0.36f, cx + h * 0.36f, cy + h * 0.36f), -90f, 3.6f * battery, false, p)
                    t("$battery", cx, cy + dpf(6f), 16f)
                }
                "weather" -> { val d = Weather.cur; t(if (d != null) "${d.temp}°" else "--", cx, cy + dpf(2f), 18f); t(if (d != null) Weather.name(d.code).take(3) else "", cx, cy + dpf(18f), 9.5f, false) }
                "date" -> { val n = Calendar.getInstance(); t(SimpleDateFormat("E", Locale.JAPANESE).format(n.time), cx, cy - dpf(6f), 11f, false); t("${n.get(Calendar.DAY_OF_MONTH)}", cx, cy + dpf(15f), 20f) }
                "alarm" -> { Ios.glyph(c, "bell", cx - dpf(9f), cy - dpf(22f), dpf(18f), col); t(nextAlarm() ?: "なし", cx, cy + dpf(16f), 13f) }
                "event" -> {
                    val e = nextEvent
                    t(e?.second ?: "今日", dpf(14f), dpf(22f), 12f, false, Paint.Align.LEFT)
                    t(e?.first ?: "予定はありません", dpf(14f), dpf(44f), 15f, true, Paint.Align.LEFT, w - dpf(24f))
                }
                "weatherw" -> {
                    val d = Weather.cur
                    t(d?.city ?: "前橋市", dpf(14f), dpf(22f), 12f, false, Paint.Align.LEFT)
                    t(if (d != null) "${d.temp}° ${Weather.name(d.code)}" else "--", dpf(14f), dpf(44f), 15f, true, Paint.Align.LEFT, w - dpf(24f))
                }
            }
        }
    }

    // 通知（新しい順に3つまで。タップでロックを開けてから、その通知を開く）
    private fun refreshNotifs() {
        notifCol.removeAllViews()
        if (editing) return
        media?.let { m -> (m.parent as? ViewGroup)?.removeView(m); notifCol.addView(m, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }) }
        val items = NotificationService.items.take(if (media?.visibility == View.VISIBLE) 2 else 3)
        for (it in items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply { cornerRadius = dpf(22f); setColor(Color.argb(95, 30, 30, 32)) }
                setOnClickListener { _ -> unlockThen { sendPI(it.intent) } }
            }
            val icon = try { Ios.appIcon(packageManager.getApplicationIcon(it.pkg), dp(38)) } catch (e: Exception) { null }
            card.addView(ImageView(this).apply { setImageBitmap(icon) }, LinearLayout.LayoutParams(dp(38), dp(38)).apply { rightMargin = dp(12) })
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            head.addView(TextView(this).apply { text = it.title.ifEmpty { it.app }; textSize = 15f; setTypeface(font, Typeface.BOLD); setTextColor(Color.WHITE); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
            val mins = ((System.currentTimeMillis() - it.time) / 60000).toInt()
            head.addView(TextView(this).apply { text = if (mins < 1) "今" else if (mins < 60) "${mins}分前" else "${mins / 60}時間前"; textSize = 12f; typeface = font; setTextColor(Color.argb(170, 255, 255, 255)) })
            col.addView(head)
            col.addView(TextView(this).apply { text = it.text; textSize = 14f; typeface = font; setTextColor(Color.argb(225, 255, 255, 255)); maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            card.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            notifCol.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    // ========================================================
    // 壁紙（ホームと同じ／ロック画面だけの写真）
    private fun applyWallpaper() {
        // 画面の本当の大きさ（ナビバー・ステータスバー込み）
        val bounds = if (Build.VERSION.SDK_INT >= 30) windowManager.maximumWindowMetrics.bounds else null
        val w = bounds?.width() ?: resources.displayMetrics.widthPixels
        val h = bounds?.height() ?: (resources.displayMetrics.heightPixels + navH + statusH)
        val depthOn = prefs.getBoolean("lk_depth", true)
        thread {
            var bmp: Bitmap? = null
            val uri = if (prefs.getString("lk_wall", "home") == "photo") prefs.getString("lk_wall_uri", null) else prefs.getString("wall_uri", null)
            if (uri != null) try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(Uri.parse(uri))?.use { s -> BitmapFactory.decodeStream(s, null, o) }
                // 画面いっぱいに敷いても粗くならない大きさまでしか縮めない
                val sw = maxOf(w, 1); val sh = maxOf(h, 1)
                var smp = 1
                while (o.outWidth / (smp * 2) >= sw && o.outHeight / (smp * 2) >= sh) smp *= 2
                contentResolver.openInputStream(Uri.parse(uri))?.use { s -> bmp = BitmapFactory.decodeStream(s, null, BitmapFactory.Options().apply { inSampleSize = smp }) }
            } catch (e: Exception) {}
            val b = bmp ?: Glass.renderPreset(w, h, ThemeClock.isLight(this, prefs.getInt("theme", 2)), prefs.getInt("wall_preset", 0))
            val fg = if (uri != null && bmp != null && depthOn) try { foreground(uri, b) } catch (e: Throwable) { null } else null
            runOnUiThread { wall.setImageBitmap(b); clock.fg = fg; applyFilter() }
        }
        dim.alpha = dimAmount()
    }

    // 写真から人物を切り抜く（端末の中だけで処理。一度作ったら保存して使い回す）
    private fun foreground(uri: String, b: Bitmap): Bitmap? {
        val key = "lk_fg_${uri.hashCode().toUInt()}_${b.width}x${b.height}"
        val f = File(filesDir, "$key.png")
        if (f.exists()) return BitmapFactory.decodeFile(f.path)
        if (prefs.getBoolean("${key}_none", false)) return null
        filesDir.listFiles()?.filter { it.name.startsWith("lk_fg_") }?.forEach { it.delete() }
        val seg = Segmentation.getClient(SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build())
        try {
            val mask = Tasks.await(seg.process(InputImage.fromBitmap(b, 0)), 40, TimeUnit.SECONDS)
            val mw = mask.width; val mh = mask.height
            val fb = mask.buffer.also { it.rewind() }.asFloatBuffer()
            val w = b.width; val h = b.height
            val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
            var cnt = 0
            for (y in 0 until h) {
                val my = (y.toLong() * mh / h).toInt()
                for (x in 0 until w) {
                    val mx = (x.toLong() * mw / w).toInt()
                    val a = ((fb.get(my * mw + mx) - 0.45f) / 0.3f).coerceIn(0f, 1f)
                    val i = y * w + x
                    if (a <= 0f) px[i] = 0 else { cnt++; px[i] = (px[i] and 0x00FFFFFF) or ((a * 255).toInt() shl 24) }
                }
            }
            if (cnt < w * h / 100) { prefs.edit().putBoolean("${key}_none", true).apply(); return null }
            val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            try { f.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (e: Exception) {}
            return out
        } finally { try { seg.close() } catch (e: Exception) {} }
    }

    // ========================================================
    // カスタマイズ
    private val keys = listOf("lk_font", "lk_color", "lk_big", "lk_tall", "lk_tallf", "lk_cstyle", "lk_filter", "lk_ctl_l", "lk_ctl_r", "lk_wpos", "lk_depth",
        "lk_inline", "lk_widgets", "lk_wall", "lk_wall_uri", "lk_dim")

    // 鍵がかかっているときは、先にロック解除してから（iPhone も顔認証のあとで編集）
    private fun requestEdit() {
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        if (km.isKeyguardLocked && km.isKeyguardSecure && Build.VERSION.SDK_INT >= 26) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { enterEdit() }
            })
        } else enterEdit()
    }

    private fun enterEdit() {
        if (editing) return
        editing = true
        snapshot = keys.associateWith { prefs.all[it] }
        notifCol.removeAllViews()
        buildControls(); refreshWidgets()
        clock.editMode = true
        clock.onTap = { openClockSheet() }
        clock.onStretch = { v -> prefs.edit().putFloat("lk_tallf", v).apply() }
        stage.outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dpf(44f)) } }
        stage.clipToOutline = true
        stage.animate().scaleX(0.86f).scaleY(0.86f).translationY(dpf(10f)).setDuration(380).setInterpolator(ease).start()
        root.setBackgroundColor(Color.BLACK)
        for (v in listOf<View>(dateLine, clock, widgetRow)) {
            v.background = GradientDrawable().apply { cornerRadius = dpf(16f); setColor(Color.argb(30, 255, 255, 255)); setStroke(dp(1), Color.argb(170, 255, 255, 255)) }
        }
        dateLine.setOnClickListener { openInlineSheet() }
        widgetRow.setOnClickListener { openWidgetSheet() }
        // 上：キャンセル・壁紙・完了 ／ 下：色味の名前と点（左右にはらって切り替え）
        val bar = FrameLayout(this)
        fun pill(t: String, kind: Int, act: () -> Unit) = TextView(this).apply {
            text = t; textSize = 15f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setPadding(dp(16), dp(7), dp(16), dp(7))
            typeface = Typeface.create(font, if (kind == 1) Typeface.BOLD else Typeface.NORMAL)
            background = GradientDrawable().apply {
                cornerRadius = dpf(20f)
                setColor(if (kind == 1) Color.argb(200, 60, 140, 255) else Color.argb(120, 110, 110, 118))
                setStroke(dp(1), Color.argb(90, 255, 255, 255))
            }
            setOnClickListener { act() }
        }
        bar.addView(pill("キャンセル", 0) { exitEdit(save = false) }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(16), statusH + dp(4), 0, 0) })
        bar.addView(pill("完了", 1) { exitEdit(save = true) }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, statusH + dp(4), dp(16), 0) })
        bar.addView(pill("壁紙", 0) { openWallSheet() }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = statusH + dp(4) })
        val nameV = TextView(this).apply { textSize = 15f; setTypeface(font, Typeface.BOLD); setTextColor(Color.WHITE); gravity = Gravity.CENTER; setShadowLayer(dpf(4f), 0f, 0f, Color.argb(90, 0, 0, 0)) }
        val dots = object : View(this) {
            val pp = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(c: Canvas) {
                val n = FILTERS.size; val cur = prefs.getInt("lk_filter", 0); val gap = dpf(11f)
                val x0 = width / 2f - gap * (n - 1) / 2f
                for (i in 0 until n) { pp.color = if (i == cur) Color.WHITE else Color.argb(110, 255, 255, 255); c.drawCircle(x0 + gap * i, height / 2f, dpf(3.2f), pp) }
            }
        }
        bar.addView(nameV, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = navH + dp(40) })
        bar.addView(dots, FrameLayout.LayoutParams(dp(120), dp(12), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = navH + dp(22) })
        filterName = nameV; filterDots = dots
        updateFilterLabel()
        root.addView(bar, FrameLayout.LayoutParams(-1, -1))
        bar.alpha = 0f; bar.animate().alpha(1f).setDuration(250).start()
        editBar = bar
    }

    private fun exitEdit(save: Boolean) {
        if (!editing) return
        closeSheet()
        if (!save) {
            val e = prefs.edit()
            for ((k, v) in snapshot) when (v) { null -> e.remove(k); is Int -> e.putInt(k, v); is Boolean -> e.putBoolean(k, v); is String -> e.putString(k, v); is Float -> e.putFloat(k, v); else -> {} }
            e.apply()
        }
        editing = false
        editBar?.let { b -> b.animate().alpha(0f).setDuration(180).withEndAction { root.removeView(b) }.start() }; editBar = null
        stage.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(360).setInterpolator(ease).withEndAction { stage.clipToOutline = false }.start()
        for (v in listOf<View>(dateLine, widgetRow)) { v.background = null; v.setOnClickListener(null); v.isClickable = false }
        clock.background = null; clock.editMode = false; clock.onTap = null; clock.onStretch = null
        filterName = null; filterDots = null
        buildControls(); placeWidgetRow()
        applyWallpaper(); applyClockStyle(); refreshAll()
        // 設定から開いた編集なら、終わったら閉じる
        if (intent?.getBooleanExtra(EXTRA_EDIT, false) == true) main.postDelayed({ finishQuiet() }, 380)
    }

    // ---------- 下から出る板 ----------
    private fun openSheet(title: String, fill: (LinearLayout) -> Unit) {
        val reopen = sheet != null   // 選び直しで開き直すときは、下から出てくる動きをしない
        closeSheet()
        val fl = FrameLayout(this).apply { setOnClickListener { closeSheet() } }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true; setPadding(dp(18), dp(10), dp(18), navH + dp(22))
            background = GradientDrawable().apply { cornerRadii = floatArrayOf(dpf(30f), dpf(30f), dpf(30f), dpf(30f), 0f, 0f, 0f, 0f); setColor(Color.argb(240, 28, 28, 30)) }
        }
        box.addView(View(this).apply { background = GradientDrawable().apply { cornerRadius = dpf(3f); setColor(Color.argb(120, 255, 255, 255)) } },
            LinearLayout.LayoutParams(dp(36), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(10) })
        box.addView(TextView(this).apply { text = title; textSize = 17f; setTypeface(font, Typeface.BOLD); setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(12)) })
        fill(box)
        // 中身が多くても画面からはみ出さない（はみ出す分はスクロール）
        val sc = object : ScrollView(this) {
            override fun onMeasure(w: Int, h: Int) {
                val max = (resources.displayMetrics.heightPixels * 0.8f).toInt()
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(minOf(max, MeasureSpec.getSize(h)), MeasureSpec.AT_MOST))
            }
        }.apply { isVerticalScrollBarEnabled = false; isFillViewport = false; background = box.background; addView(box) }
        box.background = null
        fl.addView(sc, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(fl, FrameLayout.LayoutParams(-1, -1))
        if (!reopen) { sc.translationY = dpf(400f); sc.animate().translationY(0f).setDuration(320).setInterpolator(ease).start() }
        sheet = fl
    }

    private fun closeSheet() { sheet?.let { root.removeView(it) }; sheet = null }

    private fun label(t: String) = TextView(this).apply { text = t; textSize = 13f; setTypeface(font, Typeface.BOLD); setTextColor(Color.argb(160, 255, 255, 255)); setPadding(dp(2), dp(10), 0, dp(8)) }

    private fun chip(t: String, sel: Boolean, act: () -> Unit) = TextView(this).apply {
        text = t; textSize = 14f; gravity = Gravity.CENTER; setTextColor(if (sel) Color.BLACK else Color.WHITE); setPadding(dp(14), dp(9), dp(14), dp(9))
        typeface = Typeface.create(font, if (sel) Typeface.BOLD else Typeface.NORMAL)
        background = GradientDrawable().apply { cornerRadius = dpf(18f); setColor(if (sel) Color.WHITE else Color.argb(50, 255, 255, 255)) }
        setOnClickListener { act() }
    }

    private fun chipRow(views: List<View>): View {
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        // 色の丸のように大きさを決めてある部品は、その大きさのまま並べる（-2 にすると縦いっぱいに伸びて下が全部押し出される）
        views.forEach {
            val lp = (it.layoutParams as? LinearLayout.LayoutParams)?.let { o -> LinearLayout.LayoutParams(o.width, o.height) } ?: LinearLayout.LayoutParams(-2, -2)
            lp.rightMargin = dp(8); lp.gravity = Gravity.CENTER_VERTICAL
            row.addView(it, lp)
        }
        hs.addView(row)
        return hs
    }

    private fun openClockSheet() {
        openSheet("時計") { box ->
            box.addView(label("文字"))
            val fsel = prefs.getInt("lk_font", 0)
            box.addView(chipRow(FONT_NAMES.mapIndexed { i, n ->
                TextView(this).apply {
                    text = "12"; textSize = 30f; typeface = fontFor(i); gravity = Gravity.CENTER; setTextColor(if (i == fsel) Color.BLACK else Color.WHITE)
                    setPadding(dp(16), dp(4), dp(16), dp(4)); contentDescription = n
                    background = GradientDrawable().apply { cornerRadius = dpf(14f); setColor(if (i == fsel) Color.WHITE else Color.argb(50, 255, 255, 255)) }
                    setOnClickListener { prefs.edit().putInt("lk_font", i).apply(); applyClockStyle(); openClockSheet() }
                }
            }))
            box.addView(label("スタイル"))
            val st = prefs.getInt("lk_cstyle", 0)
            box.addView(chipRow(listOf(chip("ふつう", st == 0) { prefs.edit().putInt("lk_cstyle", 0).apply(); applyClockStyle(); openClockSheet() },
                chip("ガラス", st == 1) { prefs.edit().putInt("lk_cstyle", 1).apply(); applyClockStyle(); openClockSheet() })))
            box.addView(label("色"))
            val csel = prefs.getInt("lk_color", 0)
            box.addView(chipRow(COLORS.mapIndexed { i, c ->
                View(this).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); if (i == csel) setStroke(dp(3), Color.parseColor("#0A84FF")) else setStroke(dp(1), Color.argb(90, 255, 255, 255)) }
                    layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
                    setOnClickListener { prefs.edit().putInt("lk_color", i).apply(); applyClockStyle(); refreshWidgets(); openClockSheet() }
                }
            }))
            box.addView(label("大きさ（ウィジェットがないときだけ大きくできます）"))
            val big = prefs.getBoolean("lk_big", false)
            box.addView(chipRow(listOf(chip("標準", !big) { prefs.edit().putBoolean("lk_big", false).apply(); applyClockStyle(); openClockSheet() },
                chip("大きい", big) { prefs.edit().putBoolean("lk_big", true).apply(); applyClockStyle(); openClockSheet() })))
            box.addView(label("縦の長さ（時計の下のふちを引っぱっても変えられます）"))
            val now = tallNow()
            val tsel = TALL.indices.minByOrNull { abs(TALL[it] - now) } ?: 0
            box.addView(chipRow(listOf("標準", "少し", "長い", "最大").mapIndexed { i, n ->
                chip(n, i == tsel && abs(TALL[i] - now) < 0.08f) { prefs.edit().putFloat("lk_tallf", TALL[i]).apply(); applyClockStyle(); openClockSheet() }
            }))
        }
    }

    private fun openInlineSheet() {
        openSheet("日付の行") { box ->
            val cur = prefs.getString("lk_inline", "date")
            box.addView(chipRow(INLINE.map { (k, n) -> chip(n, k == cur) { prefs.edit().putString("lk_inline", k).apply(); if (k == "event") loadEvent(); refreshDate(); openInlineSheet() } }))
        }
    }

    private fun openWidgetSheet() {
        openSheet("ウィジェット") { box ->
            val list = widgetList().toMutableList()
            val used = list.sumOf { slots(it) }
            box.addView(label("表示中（タップで外す）・あと ${4 - used} 枠"))
            if (list.isEmpty()) box.addView(TextView(this).apply { text = "なし"; setTextColor(Color.argb(150, 255, 255, 255)); textSize = 14f })
            else box.addView(chipRow(list.mapIndexed { i, k -> chip("− " + (WIDGETS.firstOrNull { it.first == k }?.second ?: k), true) {
                list.removeAt(i); prefs.edit().putString("lk_widgets", list.joinToString(",")).apply(); refreshWidgets(); openWidgetSheet()
            } }))
            box.addView(label("置く場所"))
            val bottom = prefs.getString("lk_wpos", "top") == "bottom"
            box.addView(chipRow(listOf(chip("時計の下", !bottom) { prefs.edit().putString("lk_wpos", "top").apply(); placeWidgetRow(); openWidgetSheet() },
                chip("下のほう", bottom) { prefs.edit().putString("lk_wpos", "bottom").apply(); placeWidgetRow(); openWidgetSheet() })))
            box.addView(label("追加する（丸は1枠・横長は2枠、合わせて4枠まで）"))
            box.addView(chipRow(WIDGETS.filter { it.first !in list }.map { (k, n) ->
                chip("＋ $n", false) {
                    if (used + slots(k) > 4) return@chip
                    list.add(k); prefs.edit().putString("lk_widgets", list.joinToString(",")).apply(); refreshWidgets(); openWidgetSheet()
                }
            }))
        }
    }

    private fun openWallSheet() {
        openSheet("壁紙") { box ->
            val mode = prefs.getString("lk_wall", "home")
            box.addView(chipRow(listOf(
                chip("ホームと同じ", mode != "photo") { prefs.edit().putString("lk_wall", "home").apply(); applyWallpaper(); openWallSheet() },
                chip("写真を選ぶ…", mode == "photo") {
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 61)
                })))
            box.addView(label("時計を見やすく"))
            val dm = prefs.getBoolean("lk_dim", true)
            box.addView(chipRow(listOf(chip("少し暗くする", dm) { prefs.edit().putBoolean("lk_dim", true).apply(); applyWallpaper(); openWallSheet() },
                chip("そのまま", !dm) { prefs.edit().putBoolean("lk_dim", false).apply(); applyWallpaper(); openWallSheet() })))
            box.addView(label("奥行き（写真の人物を時計の前に出す）"))
            val dp0 = prefs.getBoolean("lk_depth", true)
            box.addView(chipRow(listOf(chip("オン", dp0) { prefs.edit().putBoolean("lk_depth", true).apply(); applyWallpaper(); openWallSheet() },
                chip("オフ", !dp0) { prefs.edit().putBoolean("lk_depth", false).apply(); applyWallpaper(); openWallSheet() })))
            box.addView(TextView(this).apply {
                text = "人が写っている写真のときに効きます。写真の色味は、編集中に左右にはらって変えられます。"
                textSize = 12f; typeface = font; setTextColor(Color.argb(150, 255, 255, 255)); setPadding(dp(2), dp(8), 0, 0)
            })
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 61 && resultCode == RESULT_OK) {
            val u = data?.data ?: return
            try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) {}
            prefs.edit().putString("lk_wall", "photo").putString("lk_wall_uri", u.toString()).apply()
            applyWallpaper(); closeSheet()
        }
    }
}
