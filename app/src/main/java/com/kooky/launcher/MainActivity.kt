package com.kooky.launcher

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.CalendarContract
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.Collator
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot

// ===== Hut：iPhone のホーム画面のようなランチャー =====
// ホームの項目（アプリ・フォルダ f:・ショートカット s:・Hut のウィジェット w:・ほかのアプリのウィジェット a:）は
// それぞれ「何ページ目の何段・何列」を持つ（iOS 18 と同じく、すき間を空けて好きな場所に置ける）
class MainActivity : Activity() {

    // ---------- データ ----------
    data class App(val key: String, val label: String, val pkg: String, val comp: ComponentName?,
                   val icon: Bitmap, val category: Int, val installed: Long, val shortcutId: String? = null)
    class Folder(var name: String, val items: MutableList<String>)
    data class Pos(val p: Int, val r: Int, val c: Int)
    data class Place(val key: String, val row: Int, val col: Int, val w: Int, val h: Int)
    private class MItem(val label: String, val glyph: String? = null, val red: Boolean = false,
                        val bmp: Bitmap? = null, val act: () -> Unit)

    private val SETTINGS_KEY = "hut:settings"
    private val prefs by lazy { getSharedPreferences("hut", MODE_PRIVATE) }
    private val la by lazy { getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps }
    private val me: UserHandle by lazy { Process.myUserHandle() }
    private val main = Handler(Looper.getMainLooper())
    private val awm by lazy { AppWidgetManager.getInstance(this) }
    private val awHost by lazy { AppWidgetHost(applicationContext, 0x4855) }
    private val hostViews = HashMap<Int, AppWidgetHostView>()

    private val apps = LinkedHashMap<String, App>()
    private val pos = LinkedHashMap<String, Pos>()
    private val dock = mutableListOf<String>()
    private val hidden = mutableSetOf<String>()
    private val folders = LinkedHashMap<String, Folder>()
    private var pages: List<List<Place>> = listOf(emptyList())

    // ---------- 設定 ----------
    private var isLight = true
    private var showLabels = true
    private var showBadges = true
    private var iosBar = true
    private var widgetGlass = false
    private var calEvents = false
    private var seenRev = -1
    private lateinit var font: Typeface

    // ---------- 寸法 ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float) = v * resources.displayMetrics.density
    private val screenW by lazy { resources.displayMetrics.widthPixels }
    private val iconPx by lazy { (screenW * 0.16f).toInt() }   // iPhone の実機写真：アイコンは画面幅の約16%
    private val cw by lazy { (screenW + iconPx) / 5f }
    private val side by lazy { (screenW - cw * 4) / 2f }
    private val iconPad by lazy { (iconPx * 0.15f).toInt() }
    private val statusH by lazy { resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(28) } }
    private var navInset = 0
    private var imeH = 0
    private val dockH by lazy { (iconPx * 1.45f).toInt() }   // iOS 26：ドックの高さはアイコンの約1.45倍
    private val pillH by lazy { (iconPx * 0.44f).toInt() }   // iOS 26：検索の丸はアイコンの約0.44倍の高さ
    private val smallW by lazy { (cw + iconPx).toInt() }
    private val mediumW by lazy { (cw * 3 + iconPx).toInt() }
    private val widgetGap by lazy { (cw - iconPx).toInt() }

    // ---------- 画面の部品 ----------
    private lateinit var root: RootLayout
    private lateinit var home: FrameLayout
    private lateinit var wallView: ImageView
    private lateinit var blurLayer: FrameLayout
    private lateinit var blurImage: ImageView
    private lateinit var blurTint: View
    private lateinit var pager: Pager
    private lateinit var dockView: LinearLayout
    private lateinit var pill: PillView
    private lateinit var editBtn: IconPill
    private lateinit var doneBtn: IconPill
    private lateinit var statusBar: StatusBarView
    private var overlay: View? = null
    private var onOverlayClosed: (() -> Unit)? = null
    private var imeTarget: View? = null
    private var editMode = false
    private val widgets = mutableListOf<WidgetView>()
    private val jiggles = mutableListOf<ObjectAnimator>()
    private var batteryLevel = 100; private var charging = false
    private var cachedEvents: List<CalendarWidget.Ev>? = null
    private var homePages = 1
    private val firstHome = 1
    private var resumed = false
    private var firstBuildDone = false
    private var lastW = 0; private var lastH = 0

    // ========================================================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        font = AppFonts.typeface(this, 0)
        Wa.loadAccent(this)
        loadSettings()
        seenRev = prefs.getInt("rev", 0)
        navInset = resources.getIdentifier("navigation_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(16) }

        root = RootLayout(this)
        home = FrameLayout(this)
        root.addView(home, FrameLayout.LayoutParams(-1, -1))
        wallView = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        home.addView(wallView, FrameLayout.LayoutParams(-1, -1))
        blurLayer = FrameLayout(this).apply { alpha = 0f }
        blurImage = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_XY }
        blurTint = View(this)
        blurLayer.addView(blurImage, FrameLayout.LayoutParams(-1, -1))
        blurLayer.addView(blurTint, FrameLayout.LayoutParams(-1, -1))
        home.addView(blurLayer, FrameLayout.LayoutParams(-1, -1))
        pager = Pager(this)
        home.addView(pager, FrameLayout.LayoutParams(-1, -1))
        // ホーム画面では、画面の左右の端からはらっても「戻る」が出ないようにする（ページ送りを優先）
        // ホームアプリは高さの制限（200dp）を受けないので、上から下まで全部に効く
        if (Build.VERSION.SDK_INT >= 29) home.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
            val w = r - l; val h = b - t; val e = dp(48)
            v.systemGestureExclusionRects = listOf(android.graphics.Rect(0, 0, e, h), android.graphics.Rect(w - e, 0, w, h))
        }
        dockView = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        home.addView(dockView)
        pill = PillView(this).apply { font = this@MainActivity.font; setOnClickListener { if (!editMode) openSpotlight() } }
        home.addView(pill)
        editBtn = iconPill("brush") { showEditMenu() }
        doneBtn = iconPill("check") { setEdit(false) }
        home.addView(editBtn); home.addView(doneBtn)
        statusBar = StatusBarView(this).apply { font = this@MainActivity.font; showPct = prefs.getBoolean("bar_pct", false) }
        root.addView(statusBar)
        setContentView(root)
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateEdgeGestures() }
        setupWindow()
        layoutChrome()

        pager.onPageChanged = { pill.showDots(it - firstHome, homePages) }
        pager.onScrollFraction = { updateChrome(it) }
        pager.onPullDown = {
            if (!editMode && overlay == null) {
                if (pager.current in firstHome..homePages) openSpotlight()
                // App ライブラリで下にはらうと、アプリの一覧（iPhone と同じ）。一番上まで戻っているときだけ
                else if (pager.current == homePages + 1 && ((pager.getChildAt(pager.current) as? ScrollView)?.scrollY ?: 0) == 0) openLibrarySearch()
            }
        }
        root.topZone = statusH + dp(10)
        root.onTopSwipe = { fx -> if (iosBar && overlay == null && !editMode) { expandShade(fx > 0.6f); true } else false }
        root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.width > 0 && (v.width != lastW || v.height != lastH)) { lastW = v.width; lastH = v.height; applyWallpaper(); buildAll() }
        }
        root.setOnApplyWindowInsetsListener { _, ins ->
            val nav: Int; val ime: Int
            if (Build.VERSION.SDK_INT >= 30) {
                nav = ins.getInsets(WindowInsets.Type.navigationBars()).bottom
                ime = ins.getInsets(WindowInsets.Type.ime()).bottom
            } else {
                @Suppress("DEPRECATION") val b = ins.systemWindowInsetBottom
                nav = minOf(b, dp(56)); ime = if (b > dp(100)) b else 0
            }
            if (nav != navInset) { navInset = nav; layoutChrome(); if (firstBuildDone && !root.dragging) buildAll() }
            if (ime != imeH) { imeH = ime; updateIme() }
            ins
        }
        if (Build.VERSION.SDK_INT >= 30) {
            root.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                override fun onProgress(insets: WindowInsets, list: MutableList<WindowInsetsAnimation>): WindowInsets {
                    imeH = insets.getInsets(WindowInsets.Type.ime()).bottom; updateIme(); return insets
                }
            })
        }
        NotificationService.onChange = { runOnUiThread { if (showBadges) updateBadges() } }
        la.registerCallback(appsCallback, main)
        loadApps()
        Weather.load(this) { updateWeather() }
        loadEvents()
    }

    override fun onStart() { super.onStart(); try { awHost.startListening() } catch (e: Exception) {} }
    override fun onStop() { super.onStop(); try { awHost.stopListening() } catch (e: Exception) {} }

    private fun loadSettings() {
        showLabels = prefs.getBoolean("labels", true)
        showBadges = prefs.getBoolean("badges", true)
        iosBar = prefs.getBoolean("ios_bar", true)
        widgetGlass = prefs.getBoolean("widget_glass", false)
        calEvents = prefs.getBoolean("cal_events", false)
        iconShine = prefs.getBoolean("icon_shine", true)
        if (::statusBar.isInitialized) statusBar.showPct = prefs.getBoolean("bar_pct", false)
        isLight = ThemeClock.isLight(this, prefs.getInt("theme", 2))
    }

    private fun bump() { prefs.edit().putInt("rev", prefs.getInt("rev", 0) + 1).apply(); seenRev = prefs.getInt("rev", 0) }

    private fun setupWindow() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { c ->
                if (iosBar) c.hide(WindowInsets.Type.statusBars()) else c.show(WindowInsets.Type.statusBars())
                c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                c.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or (if (iosBar) View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else 0)
        }
        statusBar.visibility = if (iosBar && !editMode) View.VISIBLE else View.GONE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) setupWindow()
    }

    private var dockCellW = 0f
    private fun btnH() = (screenW * 0.08f).toInt()   // iOS 26：編集中の上のボタンは画面幅の約8%の高さ

    private fun layoutChrome() {
        // iOS 26 のドック：画面の端までは広げず、アイコンの並びの幅に収める。中のアイコンは少し詰めて並ぶ
        val iconLeft = side + (cw - iconPx) / 2
        val m = (iconLeft - iconPx * 0.06f).toInt().coerceAtLeast(dp(6))
        val dockW = screenW - m * 2
        val padX = ((0.78f * iconPx - dockW / 8f) / 0.75f).toInt().coerceAtLeast(0)
        dockView.layoutParams = FrameLayout.LayoutParams(-1, dockH, Gravity.BOTTOM).apply {
            leftMargin = m; rightMargin = m; bottomMargin = navInset + dp(6)
        }
        dockView.setPadding(padX, 0, padX, 0)
        dockCellW = (dockW - padX * 2) / 4f
        pill.layoutParams = FrameLayout.LayoutParams((iconPx * 1.08f).toInt(), pillH, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = navInset + dp(6) + dockH + pillGap()
        }
        val bm = (screenW * 0.085f).toInt()
        val bt = ((statusH - btnH()) / 2).coerceAtLeast(dp(4)) + dp(2)
        editBtn.layoutParams = FrameLayout.LayoutParams((screenW * 0.16f).toInt(), btnH(), Gravity.TOP or Gravity.START).apply { topMargin = bt; leftMargin = bm }
        doneBtn.layoutParams = FrameLayout.LayoutParams((screenW * 0.16f).toInt(), btnH(), Gravity.TOP or Gravity.END).apply { topMargin = bt; rightMargin = bm }
        statusBar.layoutParams = FrameLayout.LayoutParams(-1, statusH, Gravity.TOP)
        dockView.post { dockView.background = Glass.Panel(dockView, root, dockH * 0.4f) }
        pill.post { pill.background = Glass.Panel(pill, root, pillH / 2f) }
    }

    private fun iconPill(type: String, act: () -> Unit) = IconPill(this, type).apply {
        visibility = View.GONE; isClickable = true
        setOnClickListener { act() }
        contentDescription = if (type == "check") "完了" else "編集"
    }

    override fun onDestroy() {
        super.onDestroy()
        try { la.unregisterCallback(appsCallback) } catch (e: Exception) {}
        NotificationService.onChange = null
    }

    private val appsCallback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(p: String?, u: UserHandle?) = loadApps()
        override fun onPackageAdded(p: String?, u: UserHandle?) = loadApps()
        override fun onPackageChanged(p: String?, u: UserHandle?) = loadApps()
        override fun onPackagesAvailable(p: Array<out String>?, u: UserHandle?, r: Boolean) = loadApps()
        override fun onPackagesUnavailable(p: Array<out String>?, u: UserHandle?, r: Boolean) = loadApps()
        override fun onShortcutsChanged(p: String, s: MutableList<ShortcutInfo>, u: UserHandle) = loadApps()
    }

    private var tickCount = 0
    private val tick = object : Runnable {
        override fun run() {
            tickCount++
            widgets.filter { it !is ClockWidget }.forEach { it.invalidate() }
            if (prefs.getInt("theme", 2) == 2 && ThemeClock.isLight(this@MainActivity, 2) != isLight) applyTheme()
            Weather.load(this@MainActivity) { updateWeather() }
            if (tickCount % 10 == 0) loadEvents()
            main.postDelayed(this, 30_000)
        }
    }

    private val batteryRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            i ?: return
            val lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100); val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            batteryLevel = lv * 100 / maxOf(1, sc)
            val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
            charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
            widgets.filterIsInstance<BatteryWidget>().forEach { it.level = batteryLevel; it.charging = charging }
            statusBar.battery = batteryLevel; statusBar.charging = charging
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        registerReceiver(batteryRx, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        main.removeCallbacks(tick); main.post(tick)
        statusBar.refresh()
        val rev = prefs.getInt("rev", 0)
        if (rev != seenRev) {
            seenRev = rev
            val oldShine = iconShine
            loadSettings(); setupWindow()
            if (oldShine != iconShine) loadApps()
            if (prefs.getBoolean("relayout", false)) { prefs.edit().remove("relayout").apply(); if (apps.isNotEmpty()) { restoreLayout(); buildAll() } }
            loadEvents()
            applyTheme()
        }
        playReturn()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        try { unregisterReceiver(batteryRx) } catch (e: Exception) {}
        main.removeCallbacks(tick)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (!resumed) return
        when {
            overlay != null -> closeOverlay()
            editMode -> setEdit(false)
            else -> pager.snapTo(firstHome)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            overlay != null -> closeOverlay()
            editMode -> setEdit(false)
            pager.current != firstHome -> pager.snapTo(firstHome)
        }
    }

    private fun expandShade(settings: Boolean) {
        try {
            @Suppress("WrongConstant") val sb = getSystemService("statusbar")
            sb.javaClass.getMethod(if (settings) "expandSettingsPanel" else "expandNotificationsPanel").invoke(sb)
        } catch (e: Exception) {}
    }

    // ========================================================
    // アプリ・ショートカットの読み込み
    private var iconShine = true
    private var appRetry = 0

    private fun loadApps() {
        val shine = iconShine
        thread {
            val list = try { la.getActivityList(null, me) } catch (e: Exception) { emptyList<LauncherActivityInfo>() }
            // アプリ一覧がうまく取れなかったとき（起動直後などで空・極端に少ない）は、配置をさわらずに少し待ってやり直す。
            // ここで進めると「無いアプリ」として配置から外して保存してしまい、並びがリセットされる
            val known = prefs.getInt("app_count", 0)
            if ((list.isEmpty() || (known > 8 && list.size < known * 0.6f)) && appRetry < 8) {
                appRetry++
                main.postDelayed({ loadApps() }, 2500L)
                return@thread
            }
            appRetry = 0
            prefs.edit().putInt("app_count", list.size).apply()
            val map = LinkedHashMap<String, App>()
            for (info in list) {
                if (info.componentName.packageName == packageName) continue
                val key = info.componentName.flattenToShortString()
                val bmp = try { Ios.appIcon(info.getIcon(0), iconPx, shine) } catch (e: Exception) { Ios.appIcon(null, iconPx, shine) }
                val ai: ApplicationInfo = info.applicationInfo
                val inst = try { packageManager.getPackageInfo(info.componentName.packageName, 0).firstInstallTime } catch (e: Exception) { 0L }
                map[key] = App(key, info.label.toString(), info.componentName.packageName, info.componentName, bmp, ai.category, inst)
            }
            try {
                if (la.hasShortcutHostPermission()) {
                    val q = LauncherApps.ShortcutQuery().setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
                    la.getShortcuts(q, me)?.forEach { si ->
                        val key = "s:${si.`package`}/${si.id}"
                        val dr = try { la.getShortcutIconDrawable(si, resources.displayMetrics.densityDpi) } catch (e: Exception) { null }
                        map[key] = App(key, si.shortLabel?.toString() ?: "", si.`package`, si.activity, Ios.appIcon(dr, iconPx, shine), -1, 0L, si.id)
                    }
                }
            } catch (e: Exception) {}
            map[SETTINGS_KEY] = App(SETTINGS_KEY, "ホーム設定", packageName, null,
                Ios.glyphIcon(iconPx, Color.parseColor("#A2A2A8"), Color.parseColor("#6E6E73")) { c, s -> Ios.gear(c, s) }, -1, 0L)
            main.post {
                if (root.dragging) return@post
                apps.clear(); apps.putAll(map)
                restoreLayout()
                buildAll()
            }
        }
    }

    private fun isFolder(k: String) = k.startsWith("f:")
    private fun isWidget(k: String) = k.startsWith("w:") || k.startsWith("a:") || k.startsWith("k:")
    private fun isAppWidget(k: String) = k.startsWith("a:")
    private fun wType(k: String) = if (isAppWidget(k)) "app" else k.split(":").getOrElse(1) { "" }
    private fun wSize(k: String) = k.split(":").getOrElse(2) { "s" }
    private fun awId(k: String) = k.split(":").getOrElse(1) { "0" }.toIntOrNull() ?: 0
    private val WIDGET_TYPES = listOf("weather", "calendar", "clock", "battery", "siri")
    private val liveAppWidgets = mutableSetOf<Int>()
    // スタック（"k:番号:大きさ"）→ 重ねているウィジェット
    private val stacks = LinkedHashMap<String, MutableList<String>>()
    private val stackSel = HashMap<String, Int>()
    private fun isStack(k: String) = k.startsWith("k:")
    private fun valid(k: String): Boolean = when {
        isFolder(k) -> folders[k]?.items?.isNotEmpty() == true
        isStack(k) -> stacks[k]?.any { !isStack(it) && valid(it) } == true
        isAppWidget(k) -> awId(k) in liveAppWidgets
        isWidget(k) -> wType(k) in WIDGET_TYPES
        else -> k in apps
    }

    // ---------- 置き場所の計算 ----------
    private fun sizeOf(k: String): Pair<Int, Int> = if (!isWidget(k)) 1 to 1 else when (wSize(k)) { "m" -> 4 to 2; "l" -> 4 to 4; else -> 2 to 2 }

    private fun overlaps(a: Pos, aw: Int, ah: Int, b: Pos, bw: Int, bh: Int) =
        a.p == b.p && a.r < b.r + bh && b.r < a.r + ah && a.c < b.c + bw && b.c < a.c + aw

    private fun fits(map: Map<String, Pos>, at: Pos, w: Int, h: Int, exclude: Collection<String> = emptyList()): Boolean {
        if (at.r < 0 || at.c < 0 || at.r + h > 6 || at.c + w > 4) return false
        for ((k, q) in map) {
            if (k in exclude || q.p != at.p) continue
            val (kw, kh) = sizeOf(k)
            if (overlaps(at, w, h, q, kw, kh)) return false
        }
        return true
    }

    private fun maxPage(map: Map<String, Pos>) = map.values.maxOfOrNull { it.p } ?: 0

    // 空いている最初の場所（start ページの from 番目から探し、なければ次のページ…）
    private fun firstFree(map: Map<String, Pos>, startPage: Int, size: Pair<Int, Int>, from: Int = 0): Pos {
        val (w, h) = size
        val last = maxOf(maxPage(map), startPage) + 1
        for (p in startPage..last) {
            val idx = if (p == startPage) (from.coerceIn(0, 24) until 24) + (0 until from.coerceIn(0, 24)) else (0 until 24)
            for (i in idx) { val at = Pos(p, i / 4, i % 4); if (fits(map, at, w, h)) return at }
        }
        return Pos(last + 1, 0, 0)
    }

    private fun occupantAt(map: Map<String, Pos>, page: Int, r: Int, c: Int, exclude: Collection<String> = emptyList()): String? {
        for ((k, q) in map) {
            if (k in exclude || q.p != page) continue
            val (w, h) = sizeOf(k)
            if (r in q.r until q.r + h && c in q.c until q.c + w) return k
        }
        return null
    }

    // その場所に置く。重なったものは近くの空いている場所へ
    private fun placeForce(map: MutableMap<String, Pos>, key: String, at0: Pos) {
        val (w, h) = sizeOf(key)
        val at = Pos(at0.p, at0.r.coerceIn(0, 6 - h), at0.c.coerceIn(0, 4 - w))
        map.remove(key)
        val displaced = map.keys.filter { val q = map[it]!!; val (kw, kh) = sizeOf(it); overlaps(at, w, h, q, kw, kh) }
        displaced.forEach { map.remove(it) }
        map[key] = at
        for (d in displaced) map[d] = firstFree(map, at.p, sizeOf(d), at.r * 4 + at.c)
    }

    // アイコンの上に置く：そこから後ろのアイコンを、すき間まで1つずつ押し出す（iOS と同じ）
    private fun pushInsert(map: MutableMap<String, Pos>, key: String, page: Int, idx: Int) {
        map.remove(key)
        var carry = key
        var i = idx
        while (i < 24) {
            val r = i / 4; val c = i % 4
            val occ = occupantAt(map, page, r, c, listOf(carry))
            if (occ != null && sizeOf(occ) != (1 to 1)) { i++; continue }   // ウィジェットの場所は飛ばす
            map[carry] = Pos(page, r, c)
            if (occ == null) return
            carry = occ
            i++
        }
        map.remove(carry)
        map[carry] = firstFree(map, page + 1, 1 to 1)
    }

    // ---------- 読み込み・保存 ----------
    // 配置の控え：1日1回、その日はじめて読み込んだときの配置をとっておく（今日と前回の2つ）
    // 何かの拍子に並びが崩れても、設定の「ホーム画面の配置を戻す」で戻せる
    private fun backupLayout() {
        if (!prefs.contains("pos")) return
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.JAPAN).format(java.util.Date())
        if (prefs.getString("bak1_day", "") == today) return
        val snap = org.json.JSONObject()
        for ((k, v) in prefs.all) {
            val keep = k in listOf("pos", "dock", "hidden", "folders", "stacks") || k.startsWith("fname_") || k.startsWith("fitems_") || k.startsWith("stk_") || k.startsWith("stksel_")
            if (keep && v != null) snap.put(k, v)
        }
        val e = prefs.edit()
        prefs.getString("bak1", null)?.let { e.putString("bak2", it).putString("bak2_day", prefs.getString("bak1_day", "")) }
        e.putString("bak1", snap.toString()).putString("bak1_day", today).apply()
    }

    private fun restoreLayout() {
        backupLayout()
        val first = !prefs.contains("pos") && !prefs.contains("order")
        pos.clear(); dock.clear(); hidden.clear(); folders.clear()
        prefs.getString("folders", "")!!.split("\n").filter { it.startsWith("f:") }.forEach { fk ->
            val items = prefs.getString("fitems_$fk", "")!!.split("\n").filter { it in apps }.toMutableList()
            folders[fk] = Folder(prefs.getString("fname_$fk", "フォルダ")!!, items)
        }
        prefs.getString("dock", "")!!.split("\n").filter { it in apps }.forEach { dock.add(it) }
        prefs.getString("hidden", "")!!.split("\n").filter { it in apps }.forEach { hidden.add(it) }
        liveAppWidgets.clear()
        val saved = prefs.getString("pos", null)
        if (saved != null) {
            for (line in saved.split("\n")) {
                val f = line.split("\t"); if (f.size < 4) continue
                val k = f[0]
                if (isAppWidget(k)) { val id = awId(k); if (try { awm.getAppWidgetInfo(id) != null } catch (e: Exception) { false }) liveAppWidgets.add(id) }
                pos[k] = Pos(f[1].toIntOrNull() ?: 0, f[2].toIntOrNull() ?: 0, f[3].toIntOrNull() ?: 0)
            }
        } else {
            // 前の版（詰めて並べる方式）から引き継ぐ
            val old = prefs.getString("order", "")!!.split("\n").filter { it.isNotEmpty() }.toMutableList()
            if ((first || !prefs.getBoolean("v3", false)) && prefs.getBoolean("home_widgets", true) && old.none { isWidget(it) }) {
                old.add(0, "w:calendar:s:2"); old.add(0, "w:weather:s:1")
            }
            prefs.edit().putBoolean("v3", true).apply()
            for (k in old) { if (!valid(k)) continue; pos[k] = firstFree(pos, maxPage(pos), sizeOf(k), lastIndex(maxPage(pos))) }
        }
        stacks.clear(); stackSel.clear()
        prefs.getString("stacks", "")!!.split("\n").filter { it.startsWith("k:") }.forEach { sk ->
            val items = prefs.getString("stk_$sk", "")!!.split("\n").filter { it.isNotEmpty() }.toMutableList()
            for (it in items) if (isAppWidget(it)) { val id = awId(it); if (try { awm.getAppWidgetInfo(id) != null } catch (e: Exception) { false }) liveAppWidgets.add(id) }
            items.retainAll { valid(it) }
            stacks[sk] = items; stackSel[sk] = prefs.getInt("stksel_$sk", 0)
        }
        for (sk in stacks.keys.toList()) dissolveStack(sk)
        for (fk in folders.keys.toList()) dissolveIfNeeded(fk)
        for (k in pos.keys.toList()) if (!valid(k) || k in hidden || k in dock) pos.remove(k)
        resolveConflicts()
        if (first) for (k in defaultDock()) if (k in apps && k !in dock && dock.size < 4) { dock.add(k); pos.remove(k) }
        // 新しく入ったアプリは、最後のページの空いている場所へ
        val inFolders = folders.values.flatMap { it.items }.toSet()
        val placed = pos.keys + dock + inFolders + hidden
        val rest = apps.keys.filter { it !in placed }.sortedBy { if (it == SETTINGS_KEY) "￿" else apps[it]!!.label.lowercase() }
        for (k in rest) { val lp = maxPage(pos); pos[k] = firstFree(pos, lp, 1 to 1, lastIndex(lp)) }
        saveLayout()
    }

    // そのページで、いちばん後ろにあるものの次の番号
    private fun lastIndex(page: Int): Int {
        var m = 0
        for ((k, q) in pos) if (q.p == page) { val (w, h) = sizeOf(k); m = maxOf(m, (q.r + h - 1) * 4 + q.c + w) }
        return m
    }

    private fun resolveConflicts() {
        val ok = LinkedHashMap<String, Pos>(); val bad = mutableListOf<String>()
        for ((k, q) in pos) { val (w, h) = sizeOf(k); if (q.p < 0 || !fits(ok, q, w, h)) bad.add(k) else ok[k] = q }
        pos.clear(); pos.putAll(ok)
        for (k in bad) pos[k] = firstFree(pos, 0, sizeOf(k))
    }

    private fun defaultDock(): List<String> {
        fun keyFor(i: Intent): String? {
            return try {
                val ri = packageManager.resolveActivity(i, 0) ?: return null
                val pkg = ri.activityInfo?.packageName ?: return null
                apps.keys.firstOrNull { apps[it]!!.pkg == pkg && apps[it]!!.shortcutId == null }
            } catch (e: Exception) { null }
        }
        return listOfNotNull(
            keyFor(Intent(Intent.ACTION_DIAL)),
            keyFor(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING)),
            keyFor(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))),
            keyFor(Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)))
    }

    private fun saveLayout() {
        val e = prefs.edit()
        e.putString("pos", pos.entries.joinToString("\n") { "${it.key}\t${it.value.p}\t${it.value.r}\t${it.value.c}" })
            .putString("dock", dock.joinToString("\n"))
            .putString("hidden", hidden.joinToString("\n")).putString("folders", folders.keys.joinToString("\n"))
            .remove("order")
        for ((k, f) in folders) e.putString("fname_$k", f.name).putString("fitems_$k", f.items.joinToString("\n"))
        e.putString("stacks", stacks.keys.joinToString("\n"))
        for ((k, items) in stacks) e.putString("stk_$k", items.joinToString("\n")).putInt("stksel_$k", stackSel[k] ?: 0)
        e.apply()
    }

    // 空のページをなくして詰める（編集を終えたとき）
    private fun compactPages() {
        val used = pos.values.map { it.p }.distinct().sorted()
        val remap = used.withIndex().associate { it.value to it.index }
        for (k in pos.keys.toList()) { val q = pos[k]!!; pos[k] = q.copy(p = remap[q.p] ?: 0) }
    }

    private fun onHome(k: String) = k in pos || k in dock || folders.values.any { k in it.items }

    // ========================================================
    // 壁紙とテーマ
    private fun applyWallpaper() {
        val w = root.width; val h = root.height
        if (w <= 0) return
        Glass.level = prefs.getInt("glass", 1)
        val uri = prefs.getString("wall_uri", null)
        var done = false
        if (uri != null) {
            try {
                contentResolver.openInputStream(Uri.parse(uri))?.use { s ->
                    val opt = BitmapFactory.Options().apply { inSampleSize = 2 }
                    BitmapFactory.decodeStream(s, null, opt)?.let { Glass.useBitmap(it, w, h, isLight); done = true }
                }
            } catch (e: Exception) {}
        }
        if (!done) Glass.makeWallpaper(w, h, isLight, prefs.getInt("wall_preset", 0))
        wallView.setImageBitmap(Glass.wall)
        blurImage.setImageBitmap(Glass.blur)
        blurTint.setBackgroundColor(if (isLight) Color.argb(90, 255, 255, 255) else Color.argb(110, 0, 0, 0))
        Glass.wall?.let { b ->
            var sum = 0f; var n = 0
            val y = (statusH * 0.6f).toInt().coerceIn(0, b.height - 1)
            var x = 0
            while (x < b.width) { val c = b.getPixel(x, y); sum += (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f; n++; x += maxOf(1, b.width / 24) }
            statusBar.dark = n > 0 && sum / n > 0.7f
        }
        for (b in listOf(editBtn, doneBtn)) {
            b.color = inkC
            b.background = Glass.Panel(b, root, btnH() / 2f, 1)
        }
        dockView.background?.invalidateSelf(); pill.background?.invalidateSelf()
    }

    private fun applyTheme() {
        isLight = ThemeClock.isLight(this, prefs.getInt("theme", 2))
        applyWallpaper()
        buildAll()
    }

    private fun updateChrome(f: Float) {
        val lib = (homePages + 1).toFloat()
        val a = when {
            f < firstHome -> (f - (firstHome - 1)).coerceIn(0f, 1f)
            f > homePages -> (lib - f).coerceIn(0f, 1f)
            else -> 1f
        }
        dockView.alpha = a; pill.alpha = a
        dockView.translationY = (1 - a) * dp(30)
        pill.translationY = (1 - a) * dp(30)
        val vis = if (a < 0.02f) View.INVISIBLE else View.VISIBLE
        dockView.visibility = vis; pill.visibility = vis
        blurLayer.alpha = 1 - a
    }

    private var blurSnap: ImageView? = null
    private var blurToken = 0
    private fun setBlur(on: Boolean) {
        val token = ++blurToken
        if (!on) {
            blurSnap?.let { v -> blurSnap = null; v.animate().alpha(0f).setDuration(180).withEndAction { root.removeView(v) }.start() }
            return
        }
        val w = root.width / 2; val h = root.height / 2
        if (w <= 0 || h <= 0) return
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            android.view.PixelCopy.request(window, bmp, { res ->
                if (res != android.view.PixelCopy.SUCCESS || token != blurToken) return@request
                val ov = overlay ?: return@request
                val b = Glass.blurSnapshot(bmp)
                blurSnap?.let { root.removeView(it) }
                val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_XY; setImageBitmap(b); alpha = 0f }
                val idx = root.indexOfChild(ov).coerceAtLeast(0)
                root.addView(iv, idx, FrameLayout.LayoutParams(-1, -1))
                blurSnap = iv
                iv.animate().alpha(1f).setDuration(200).start()
            }, main)
        } catch (e: Exception) {}
    }

    // 通知の数だけ書きかえる（ページは作り直さない）
    private fun updateBadges() {
        fun walk(v: View) {
            if (v.tag is String) { iconOf(v)?.let { val n = badgeFor(v.tag as String); if (it.badge != n) { it.badge = n; it.invalidate() } }; return }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        for (i in 0 until pager.childCount) walk(pager.getChildAt(i))
        walk(dockView)
    }

    // ========================================================
    // ページを作る
    private fun cancelJiggles() { jiggles.forEach { it.cancel() }; jiggles.clear() }

    private val todayWidgets = mutableListOf<WidgetView>()

    private fun buildAll(full: Boolean = true) {
        if (root.width == 0 || apps.isEmpty()) return
        val oldHome = homePages
        val keep = if (!firstBuildDone) firstHome else pager.current
        cancelJiggles()
        val partial = !full && firstBuildDone && pager.childCount >= 2
        if (partial) { pager.removeViews(1, pager.childCount - 2); widgets.clear(); widgets.addAll(todayWidgets) }
        else { pager.removeAllViews(); widgets.clear() }
        val n = maxPage(pos.filterKeys { valid(it) && it !in hidden }) + 1
        val list = MutableList(n) { mutableListOf<Place>() }
        for ((k, q) in pos) {
            if (!valid(k) || k in hidden || q.p >= n) continue
            val (w, h) = sizeOf(k); list[q.p].add(Place(k, q.r, q.c, w, h))
        }
        pages = list
        homePages = n + if (editMode) 1 else 0
        if (partial) {
            for (p in 0 until homePages) pager.addView(buildHomePage(pages.getOrElse(p) { emptyList() }), 1 + p)
        } else {
            pager.addView(buildToday())
            todayWidgets.clear(); todayWidgets.addAll(widgets)
            for (p in 0 until homePages) pager.addView(buildHomePage(pages.getOrElse(p) { emptyList() }))
            pager.addView(buildLibrary())
        }
        buildDock()
        // 検索の丸：ページの点が入りきる幅は確保する
        (pill.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val need = maxOf((iconPx * 1.08f).toInt(), dp(13) * homePages + dp(22))
            if (lp.width != need) { lp.width = need; pill.layoutParams = lp; pill.post { pill.background = Glass.Panel(pill, root, pillH / 2f) } }
        }
        val target = when {
            keep <= 0 -> 0
            keep > oldHome -> homePages + 1
            else -> keep.coerceIn(firstHome, homePages)
        }
        pager.snapTo(target, false)
        firstBuildDone = true
        updateChrome(pager.current.toFloat())
        pill.persistentDots = editMode
        pill.showDots(pager.current - firstHome, homePages, quiet = true)
        editBtn.visibility = if (editMode) View.VISIBLE else View.GONE
        doneBtn.visibility = editBtn.visibility
        statusBar.visibility = if (iosBar && !editMode) View.VISIBLE else View.GONE
    }

    // ホームのマス：上はステータスバーの下、下は検索ボタンの上。その間に6段。
    // 縦長の画面で段の間が開きすぎないよう、1段の高さは「横の1列」の1.08倍まで。余りは上下に半分ずつ
    private fun availTop() = statusH + dp(8)
    private fun availBottom() = pillTopY() - dp(8)
    private fun pillGap() = (iconPx * 0.3f).toInt()
    private fun pillTopY() = root.height - (navInset + dp(6) + dockH + pillGap() + pillH)
    private fun cellH() = minOf((availBottom() - availTop()) / 6f, cw * 1.08f)
    private fun gridTop() = availTop() + ((availBottom() - availTop()) - cellH() * 6) / 2
    private fun dockTopY() = root.height - (navInset + dp(6) + dockH)
    private fun widgetPx(k: String): Pair<Int, Int> = when (wSize(k)) {
        "m" -> mediumW to (cellH() + iconPx).toInt()
        "l" -> mediumW to (cellH() * 3 + iconPx).toInt()
        else -> smallW to (cellH() + iconPx).toInt()
    }

    private fun buildHomePage(places: List<Place>): View {
        val page = FrameLayout(this).apply { clipChildren = false }
        page.setOnLongClickListener { if (!editMode) { page.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); setEdit(true) }; true }
        page.setOnClickListener { if (editMode) setEdit(false) }
        val ch = cellH(); val top = gridTop()
        for (pl in places) {
            if (isWidget(pl.key)) {
                val (w, h) = widgetPx(pl.key)
                page.addView(widgetBox(pl.key), FrameLayout.LayoutParams(w, h).apply {
                    leftMargin = (side + pl.col * cw + (cw - iconPx) / 2).toInt(); topMargin = (top + pl.row * ch + iconPad).toInt()
                })
            } else {
                page.addView(itemCell(pl.key, inDock = false), FrameLayout.LayoutParams(cw.toInt(), ch.toInt()).apply {
                    leftMargin = (side + pl.col * cw).toInt(); topMargin = (top + pl.row * ch).toInt()
                })
            }
        }
        return page
    }

    // ========================================================
    // ウィジェット
    private fun widgetName(k: String): String {
        if (isStack(k)) return "スタック"
        if (isAppWidget(k)) return try { awm.getAppWidgetInfo(awId(k))?.loadLabel(packageManager) ?: "ウィジェット" } catch (e: Exception) { "ウィジェット" }
        return typeName(wType(k))
    }
    private fun typeName(type: String) = when (type) {
        "weather" -> "天気"; "calendar" -> "カレンダー"; "clock" -> "時計"; "battery" -> "バッテリー"; else -> "Siri からの提案"
    }
    private fun widgetDesc(type: String) = when (type) {
        "weather" -> "現在地の天気と、この先の予報を表示します。"
        "calendar" -> "日付と、今日これからの予定を表示します。"
        "clock" -> "時刻を表示します。中サイズは世界の4都市の時刻です。"
        "battery" -> "このスマホのバッテリー残量を表示します。"
        else -> "よく使うAppをすぐに開けます。"
    }
    private fun widgetSizes(k: String): List<String> = when {
        isStack(k) -> (stacks[k] ?: emptyList()).map { widgetSizes(it) }.reduceOrNull { a, b -> a.intersect(b.toSet()).toList() } ?: listOf("s")
        isAppWidget(k) -> listOf("s", "m", "l")
        wType(k) == "siri" -> listOf("m", "l")
        else -> listOf("s", "m")
    }

    private fun widgetContent(type: String, size: String): View = when (type) {
        "weather" -> WeatherWidget(this, size != "s").apply { data = Weather.cur }
        "calendar" -> CalendarWidget(this, size != "s").apply { events = cachedEvents }
        "clock" -> if (size == "s") ClockWidget(this) else WorldClockWidget(this)
        "battery" -> BatteryWidget(this, size != "s").apply { level = batteryLevel; charging = this@MainActivity.charging }
        else -> suggestionsView(if (size == "l") 8 else 4)
    }

    private fun widgetTap(type: String) {
        when (type) {
            "weather" -> openWeatherApp()
            "calendar" -> openAny(listOf(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)),
                listOf("com.samsung.android.calendar", "com.google.android.calendar", "com.android.calendar"), listOf("カレンダー", "Calendar"))
            "clock" -> openAny(listOf(Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)),
                listOf("com.sec.android.app.clockpackage", "com.google.android.deskclock", "com.android.deskclock"), listOf("時計", "Clock"))
            "battery" -> openAny(listOf(Intent(Intent.ACTION_POWER_USAGE_SUMMARY), Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)), emptyList(), emptyList())
        }
    }

    // 開けるものを順に試す：決まった呼び出し → 機種ごとのアプリ → 名前が合うアプリ
    private fun openAny(intents: List<Intent>, pkgs: List<String>, labels: List<String>) {
        // 1. ホームに出ているアプリから（いちばん確実）
        for (p in pkgs) apps.values.firstOrNull { it.pkg == p && it.shortcutId == null }?.let { launch(it.key, null); return }
        // 2. 決まった呼び出し（開ける相手がいるときだけ）
        for (i in intents) {
            try {
                if (i.resolveActivity(packageManager) != null) { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return }
            } catch (e: Exception) {}
        }
        // 3. 名前が合うアプリ
        for (l in labels) apps.values.firstOrNull { it.shortcutId == null && it.label.equals(l, true) }?.let { launch(it.key, null); return }
        for (l in labels) apps.values.firstOrNull { it.shortcutId == null && it.label.contains(l, true) }?.let { launch(it.key, null); return }
        // 4. それでもだめなら、とりあえず呼んでみる
        intents.firstOrNull()?.let { safeStart(it) }
    }

    private fun suggestionsView(n: Int): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(8), dp(6), dp(4)) }
        box.addView(appGrid(suggestions(n), closeFirst = false))
        return box
    }

    private fun roundClip(v: View, r: Float) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, o: Outline) { o.setRoundRect(0, 0, view.width, view.height, r) }
        }
        v.clipToOutline = true
    }

    private fun widgetBox(key: String): View {
        if (isStack(key)) return stackBox(key)
        if (isAppWidget(key)) return appWidgetBox(key)
        val type = wType(key); val size = wSize(key)
        val content = widgetContent(type, size)
        val glass = widgetGlass || type == "siri"
        if (content is WidgetView) { content.light = isLight; content.font = font; content.glass = glass; widgets.add(content) }
        val box = FrameLayout(this).apply { tag = key; clipChildren = false }
        val inner = FrameLayout(this)
        inner.addView(content, FrameLayout.LayoutParams(-1, -1))
        box.addView(inner, FrameLayout.LayoutParams(-1, -1))
        if (glass) inner.post { inner.background = Glass.Panel(inner, root, smallW * 0.155f) }
        if (editMode) {
            jiggle(inner)
            box.addView(minusBadge { askRemoveWidget(key) }, FrameLayout.LayoutParams(dp(24), dp(24)).apply { leftMargin = -dp(8); topMargin = -dp(8) })
            val t = editTouch(key, null)
            box.addView(resizeHandle(key), FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM or Gravity.END).apply { rightMargin = -dp(14); bottomMargin = -dp(14) })
            box.setOnTouchListener(t)
            if (content !is WidgetView) content.setOnTouchListener(t)
        } else {
            box.setOnClickListener { widgetTap(type) }
            box.setOnLongClickListener { box.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); showWidgetMenu(key, inner); true }
        }
        return box
    }

    // ほかのアプリのウィジェット
    private fun appWidgetBox(key: String): View {
        val id = awId(key)
        val (wpx, hpx) = widgetPx(key)
        val box = FrameLayout(this).apply { tag = key; clipChildren = false }
        val frame = WidgetFrame(this)
        roundClip(frame, smallW * 0.155f)
        val info = try { awm.getAppWidgetInfo(id) } catch (e: Exception) { null }
        if (info != null) {
            val hv = hostViews.getOrPut(id) { awHost.createView(applicationContext, id, info) }
            (hv.parent as? ViewGroup)?.removeView(hv)
            val d = resources.displayMetrics.density
            try {
                @Suppress("DEPRECATION")
                hv.updateAppWidgetSize(null, (wpx / d).toInt(), (hpx / d).toInt(), (wpx / d).toInt(), (hpx / d).toInt())
            } catch (e: Exception) {}
            frame.addView(hv, FrameLayout.LayoutParams(-1, -1))
        } else {
            frame.addView(TextView(this).apply { text = "ウィジェットを\n読み込めません"; gravity = Gravity.CENTER; setTextColor(Color.WHITE); typeface = font
                background = GradientDrawable().apply { setColor(Color.argb(120, 0, 0, 0)) } }, FrameLayout.LayoutParams(-1, -1))
        }
        box.addView(frame, FrameLayout.LayoutParams(-1, -1))
        frame.editMode = editMode
        if (editMode) {
            jiggle(frame)
            box.addView(minusBadge { askRemoveWidget(key) }, FrameLayout.LayoutParams(dp(24), dp(24)).apply { leftMargin = -dp(8); topMargin = -dp(8) })
            frame.setOnTouchListener(editTouch(key, null))
            box.addView(resizeHandle(key), FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM or Gravity.END).apply { rightMargin = -dp(14); bottomMargin = -dp(14) })
        } else {
            frame.onLong = { showWidgetMenu(key, frame) }
        }
        return box
    }

    // スタックの1枚分の中身（編集用の飾りなし）
    private fun stackChild(k: String): View {
        val (wpx, hpx) = widgetPx(k)
        if (isAppWidget(k)) {
            val id = awId(k)
            val info = try { awm.getAppWidgetInfo(id) } catch (e: Exception) { null } ?: return View(this)
            val hv = hostViews.getOrPut(id) { awHost.createView(applicationContext, id, info) }
            (hv.parent as? ViewGroup)?.removeView(hv)
            val d = resources.displayMetrics.density
            try { @Suppress("DEPRECATION") hv.updateAppWidgetSize(null, (wpx / d).toInt(), (hpx / d).toInt(), (wpx / d).toInt(), (hpx / d).toInt()) } catch (e: Exception) {}
            return hv
        }
        val type = wType(k)
        val content = widgetContent(type, wSize(k))
        val glass = widgetGlass || type == "siri"
        if (content is WidgetView) { content.light = isLight; content.font = font; content.glass = glass; widgets.add(content) }
        val inner = FrameLayout(this)
        inner.addView(content, FrameLayout.LayoutParams(-1, -1))
        if (glass) inner.post { inner.background = Glass.Panel(inner, root, smallW * 0.155f) }
        if (!editMode) inner.setOnClickListener { widgetTap(type) }
        return inner
    }

    private fun stackBox(key: String): View {
        val items = stacks[key]!!.filter { valid(it) }
        val box = FrameLayout(this).apply { tag = key; clipChildren = false }
        val sf = StackFrame(this)
        roundClip(sf, smallW * 0.155f)
        sf.count = items.size
        sf.index = (stackSel[key] ?: 0).coerceIn(0, maxOf(0, items.size - 1))
        sf.builder = { i -> stackChild(items[i]) }
        sf.onIndex = { i -> stackSel[key] = i; prefs.edit().putInt("stksel_$key", i).apply() }
        sf.editMode = editMode
        box.addView(sf, FrameLayout.LayoutParams(-1, -1))
        sf.start()
        if (editMode) {
            jiggle(sf)
            box.addView(minusBadge { askRemoveWidget(key) }, FrameLayout.LayoutParams(dp(24), dp(24)).apply { leftMargin = -dp(8); topMargin = -dp(8) })
            sf.setOnTouchListener(editTouch(key, null))
            box.addView(resizeHandle(key), FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM or Gravity.END).apply { rightMargin = -dp(14); bottomMargin = -dp(14) })
        } else {
            sf.onLong = { showWidgetMenu(key, sf) }
        }
        return box
    }

    // スタックに1枚しか残らなければ、ふつうのウィジェットに戻す
    private fun dissolveStack(sk: String) {
        val items = stacks[sk] ?: return
        if (items.size > 1) return
        val at = pos.remove(sk)
        items.firstOrNull()?.let { if (at != null) pos[it] = at }
        stacks.remove(sk); stackSel.remove(sk)
    }

    private fun deleteWidgetData(k: String) {
        if (isAppWidget(k)) { val id = awId(k); try { awHost.deleteAppWidgetId(id) } catch (e: Exception) {}; hostViews.remove(id); liveAppWidgets.remove(id) }
        if (isStack(k)) { stacks.remove(k)?.forEach { deleteWidgetData(it) }; stackSel.remove(k) }
    }

    private fun removeWidget(key: String) {
        deleteWidgetData(key)
        pos.remove(key)
        if (isAppWidget(key)) { val id = awId(key); try { awHost.deleteAppWidgetId(id) } catch (e: Exception) {}; hostViews.remove(id); liveAppWidgets.remove(id) }
        saveLayout(); buildAll()
    }

    private fun askRemoveWidget(key: String) {
        iosAlert("“${widgetName(key)}”ウィジェットを削除しますか？", "このウィジェットを削除しても、データは削除されません。",
            listOf(Triple("削除", 2) { removeWidget(key) }, Triple("キャンセル", 1) {}))
    }

    private fun resizedKey(k: String, s: String) = k.split(":").toMutableList().also { it[2] = s }.joinToString(":")

    private fun resizeWidget(key: String, s: String) {
        val nk = resizedKey(key, s)
        if (isStack(key)) {
            val list = stacks.remove(key)!!.map { resizedKey(it, s) }.toMutableList()
            stacks[nk] = list; stackSel[nk] = stackSel.remove(key) ?: 0
        }
        val at = pos.remove(key) ?: Pos(0, 0, 0)
        placeForce(pos, nk, at); saveLayout(); buildAll(full = false)
    }

    // 編集中の右下のつまみ（iOS のように引っぱって大きさを変える）
    private fun resizeHandle(key: String): View {
        val sizes = widgetSizes(key)
        val v = object : View(this) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
            override fun onDraw(c: Canvas) {
                val r = smallW * 0.155f
                val w = width.toFloat(); val h = height.toFloat(); val o = dpf(9f)
                val rect = RectF(w - o - r * 2, h - o - r * 2, w - o, h - o)
                p.strokeWidth = dpf(5.5f); p.color = Color.argb(60, 0, 0, 0)
                c.drawArc(rect.apply { offset(0f, dpf(0.8f)) }, 10f, 70f, false, p)
                rect.offset(0f, -dpf(0.8f))
                p.strokeWidth = dpf(4.5f); p.color = Color.argb(235, 255, 255, 255)
                c.drawArc(rect, 10f, 70f, false, p)
            }
        }
        if (sizes.size < 2) v.visibility = View.INVISIBLE
        var sx = 0f; var sy = 0f; var w0 = 0; var h0 = 0; var cur = wSize(key)
        var ghost: View? = null
        val gl = IntArray(2); val rl = IntArray(2)
        v.setOnTouchListener { _, e ->
            val box = v.parent as? View ?: return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    sx = e.rawX; sy = e.rawY; w0 = box.width; h0 = box.height; cur = wSize(key)
                    box.getLocationInWindow(gl); root.getLocationInWindow(rl)
                    val g = View(this).apply {
                        background = GradientDrawable().apply { cornerRadius = smallW * 0.155f; setColor(Color.argb(50, 255, 255, 255)); setStroke(dp(2), Color.argb(200, 255, 255, 255)) }
                    }
                    root.addView(g, FrameLayout.LayoutParams(w0, h0).apply { leftMargin = gl[0] - rl[0]; topMargin = gl[1] - rl[1] })
                    ghost = g
                }
                MotionEvent.ACTION_MOVE -> {
                    val tw = w0 + (e.rawX - sx); val th = h0 + (e.rawY - sy)
                    val best = sizes.minByOrNull { s -> val (pw, ph) = widgetPx(resizedKey(key, s)); abs(pw - tw) + abs(ph - th) } ?: cur
                    if (best != cur) { cur = best; v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    val (pw, ph) = widgetPx(resizedKey(key, cur))
                    ghost?.layoutParams = (ghost?.layoutParams as FrameLayout.LayoutParams).apply { width = pw; height = ph }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ghost?.let { root.removeView(it) }; ghost = null
                    if (e.actionMasked == MotionEvent.ACTION_UP && cur != wSize(key)) resizeWidget(key, cur)
                }
            }
            true
        }
        return v
    }

    private fun showWidgetMenu(key: String, anchor: View) {
        val size = wSize(key)
        val items = mutableListOf<MItem>()
        val names = mapOf("s" to "小サイズにする", "m" to "中サイズにする", "l" to "大サイズにする")
        for (s in widgetSizes(key)) if (s != size) items.add(MItem(names[s]!!, "grid") { resizeWidget(key, s) })
        if (isStack(key)) {
            items.add(MItem("表示中のウィジェットを外す", "minus") {
                val list = stacks[key]
                if (list != null && list.isNotEmpty()) {
                    val i = (stackSel[key] ?: 0).coerceIn(0, list.size - 1)
                    val out = list.removeAt(i)
                    stackSel[key] = 0
                    val at = pos[key] ?: Pos(0, 0, 0)
                    pos[out] = firstFree(pos, at.p, sizeOf(out), at.r * 4 + at.c)
                    dissolveStack(key); saveLayout(); buildAll()
                }
            })
        }
        items.add(MItem("ホーム画面を編集", "grid") { setEdit(true) })
        items.add(MItem(if (isStack(key)) "スタックを削除" else "ウィジェットを削除", "minus", red = true) { askRemoveWidget(key) })
        showMenu(anchor, null, listOf(items))
    }

    // 今いるページのいちばん上に置く（重なったものは空いている場所へ）
    private fun placeNewWidget(k: String) {
        val p = (pager.current - firstHome).coerceIn(0, maxOf(0, homePages - 1))
        placeForce(pos, k, Pos(p, 0, 0))
        saveLayout()
        if (!editMode) editMode = true
        buildAll()
        pager.snapTo(firstHome + p, false)
    }

    // ---------- ほかのアプリのウィジェットを追加 ----------
    private var pendingId = -1
    private var pendingSize = "s"
    private var pendingInfo: AppWidgetProviderInfo? = null

    private fun autoSize(info: AppWidgetProviderInfo): String {
        var cols: Int; var rows: Int
        if (Build.VERSION.SDK_INT >= 31 && info.targetCellWidth > 0) { cols = info.targetCellWidth; rows = info.targetCellHeight }
        else { cols = ceil(info.minWidth / cw).toInt(); rows = ceil(info.minHeight / cellH()).toInt() }
        return when { rows >= 3 -> "l"; cols >= 3 -> "m"; else -> "s" }
    }

    private fun requestAppWidget(info: AppWidgetProviderInfo) {
        val id = try { awHost.allocateAppWidgetId() } catch (e: Exception) { Toast.makeText(this, "追加できませんでした", Toast.LENGTH_SHORT).show(); return }
        pendingId = id; pendingSize = autoSize(info); pendingInfo = info
        val ok = try { awm.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null) } catch (e: Exception) { false }
        if (ok) configureOrAdd()
        else {
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile), 51)
            } catch (e: Exception) { awHost.deleteAppWidgetId(id); Toast.makeText(this, "追加できませんでした", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun configureOrAdd() {
        val info = pendingInfo ?: return
        if (info.configure != null) {
            try { awHost.startAppWidgetConfigureActivityForResult(this, pendingId, 0, 52, null); return } catch (e: Exception) {}
        }
        addAppWidget()
    }

    private fun addAppWidget() {
        liveAppWidgets.add(pendingId)
        placeNewWidget("a:$pendingId:$pendingSize")
        pendingInfo = null
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            51 -> if (resultCode == RESULT_OK) configureOrAdd() else { try { awHost.deleteAppWidgetId(pendingId) } catch (e: Exception) {} }
            52 -> if (resultCode == RESULT_OK) addAppWidget() else { try { awHost.deleteAppWidgetId(pendingId) } catch (e: Exception) {} }
        }
    }

    // ウィジェットを追加（下から出てくるシート）
    private fun openWidgetGallery() {
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.argb(60, 0, 0, 0)); setOnClickListener { closeOverlay() } }
        val sheetH = (root.height * 0.88f).toInt()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true; clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(dpf(34f), dpf(34f), dpf(34f), dpf(34f), 0f, 0f, 0f, 0f)
                setColor(if (isLight) Color.parseColor("#F2F2F7") else Color.parseColor("#1C1C1E"))
            }
        }
        sheet.addView(View(this).apply { background = GradientDrawable().apply { cornerRadius = dpf(3f); setColor(if (isLight) Color.parseColor("#C7C7CC") else Color.parseColor("#48484A")) } },
            LinearLayout.LayoutParams(dp(36), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8) })
        val head = FrameLayout(this)
        head.addView(TextView(this).apply { text = "ウィジェット"; textSize = 17f; setTypeface(font, Typeface.BOLD); setTextColor(inkC); gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        head.addView(object : View(this) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(c: Canvas) {
                val r = width / 2f
                p.style = Paint.Style.FILL; p.color = if (isLight) Color.parseColor("#E3E3E8") else Color.parseColor("#3A3A3C"); c.drawCircle(r, r, r, p)
                p.color = if (isLight) Color.parseColor("#6E6E73") else Color.parseColor("#AEAEB2"); p.strokeWidth = dpf(2f); p.strokeCap = Paint.Cap.ROUND
                c.drawLine(r * 0.65f, r * 0.65f, r * 1.35f, r * 1.35f, p); c.drawLine(r * 1.35f, r * 0.65f, r * 0.65f, r * 1.35f, p)
            }
        }.apply { setOnClickListener { closeOverlay() } }, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(16) })
        sheet.addView(head, LinearLayout.LayoutParams(-1, dp(44)))
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, navInset + dp(30)) }
        sc.addView(col)
        val sub = if (isLight) Color.parseColor("#6E6E73") else Color.parseColor("#AEAEB2")
        // Hut のウィジェット
        for (type in WIDGET_TYPES) {
            col.addView(TextView(this).apply { text = typeName(type); textSize = 22f; setTypeface(font, Typeface.BOLD); setTextColor(inkC); setPadding(dp(20), dp(18), dp(20), dp(2)) })
            col.addView(TextView(this).apply { text = widgetDesc(type); textSize = 14f; typeface = font; setTextColor(sub); setPadding(dp(20), 0, dp(20), dp(10)) })
            val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false; setPadding(dp(20), dp(4), dp(20), dp(8)) }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
            for (size in widgetSizes("w:$type")) {
                val w = if (size == "s") smallW else mediumW
                val h = if (size == "l") (smallW * 1.9f).toInt() else smallW
                val item = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                val prev = FrameLayout(this).apply { elevation = dpf(3f) }
                val content = widgetContent(type, size)
                if (content is WidgetView) { content.light = isLight; content.font = font; content.glass = false; widgets.add(content) }
                else { prev.background = GradientDrawable().apply { cornerRadius = smallW * 0.155f; setColor(if (isLight) Color.parseColor("#8E8E93") else Color.parseColor("#3A3A3C")) } }
                prev.addView(content, FrameLayout.LayoutParams(-1, -1))
                prev.addView(View(this).apply { setOnClickListener { closeOverlay(fast = true); placeNewWidget("w:$type:$size:${System.currentTimeMillis()}") } }, FrameLayout.LayoutParams(-1, -1))
                item.addView(prev, LinearLayout.LayoutParams(w, h))
                item.addView(TextView(this).apply { text = mapOf("s" to "小", "m" to "中", "l" to "大")[size]; textSize = 13f; typeface = font; setTextColor(sub); setPadding(0, dp(8), 0, 0) })
                row.addView(item, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(18) })
            }
            hs.addView(row)
            col.addView(hs)
        }
        // ほかのアプリのウィジェット
        val providers = try {
            (if (Build.VERSION.SDK_INT >= 26) awm.getInstalledProvidersForProfile(me) else awm.installedProviders) ?: emptyList()
        } catch (e: Exception) { emptyList<AppWidgetProviderInfo>() }
        if (providers.isNotEmpty()) {
            col.addView(TextView(this).apply { text = "App のウィジェット"; textSize = 13f; setTypeface(font, Typeface.BOLD); setTextColor(sub); setPadding(dp(20), dp(30), dp(20), 0) })
            val coll = Collator.getInstance(Locale.JAPANESE)
            fun appLabel(pkg: String) = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { pkg }
            val byApp = providers.groupBy { it.provider.packageName }.toList().sortedWith { a, b -> coll.compare(appLabel(a.first), appLabel(b.first)) }
            val dpi = resources.displayMetrics.densityDpi
            for ((pkg, list) in byApp) {
                val head2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(18), dp(20), dp(8)) }
                val appIcon = apps.values.firstOrNull { it.pkg == pkg && it.shortcutId == null }?.icon
                if (appIcon != null) head2.addView(ImageView(this).apply { setImageBitmap(appIcon) }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(10) })
                head2.addView(TextView(this).apply { text = appLabel(pkg); textSize = 18f; setTypeface(font, Typeface.BOLD); setTextColor(inkC) })
                col.addView(head2)
                val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false; setPadding(dp(20), 0, dp(20), dp(4)) }
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP }
                for (info in list) {
                    val item = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setOnClickListener { closeOverlay(fast = true); requestAppWidget(info) } }
                    val sz = autoSize(info)
                    val pw = if (sz == "s") dp(120) else dp(200)
                    val iv = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        background = GradientDrawable().apply { cornerRadius = dpf(18f); setColor(if (isLight) Color.WHITE else Color.parseColor("#2C2C2E")) }
                        setPadding(dp(8), dp(8), dp(8), dp(8))
                    }
                    item.addView(iv, LinearLayout.LayoutParams(pw, dp(120)))
                    item.addView(TextView(this).apply {
                        text = try { info.loadLabel(packageManager) } catch (e: Exception) { "" }; textSize = 12.5f; typeface = font; setTextColor(sub); gravity = Gravity.CENTER
                        maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(6), 0, 0)
                    }, LinearLayout.LayoutParams(pw, -2))
                    row.addView(item, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(14) })
                    thread {
                        val dr = try { info.loadPreviewImage(this, dpi) ?: info.loadIcon(this, dpi) } catch (e: Exception) { null }
                        if (dr != null) runOnUiThread { iv.setImageDrawable(dr) }
                    }
                }
                hs.addView(row)
                col.addView(hs)
            }
        }
        sheet.addView(sc, LinearLayout.LayoutParams(-1, 0, 1f))
        fl.addView(sheet, FrameLayout.LayoutParams(-1, sheetH, Gravity.BOTTOM))
        showOverlay(fl)
        sheet.translationY = sheetH.toFloat()
        sheet.animate().translationY(0f).setDuration(340).setInterpolator(ease).start()
    }

    private fun openWeatherApp() {
        val k = apps.values.firstOrNull { it.shortcutId == null && (it.label.contains("天気") || it.label.contains("Weather", true)) }
        if (k != null) launch(k.key, null) else { Weather.load(this) { updateWeather() }; safeStart(Intent(Intent.ACTION_VIEW, Uri.parse("https://tenki.jp/"))) }
    }

    private fun updateWeather() { widgets.filterIsInstance<WeatherWidget>().forEach { it.data = Weather.cur } }

    // ========================================================
    // ドックとアイコン
    private fun buildDock() {
        dockView.removeAllViews()
        for (k in dock) if (valid(k)) dockView.addView(itemCell(k, inDock = true), LinearLayout.LayoutParams(0, -1, 1f))
        repeat(4 - dockView.childCount) { dockView.addView(View(this), LinearLayout.LayoutParams(0, -1, 1f)) }
    }

    private fun badgeFor(k: String): Int {
        if (!showBadges) return 0
        if (isFolder(k)) return folders[k]?.items?.sumOf { badgeFor(it) } ?: 0
        val a = apps[k] ?: return 0
        if (k == SETTINGS_KEY || a.shortcutId != null) return 0
        return NotificationService.counts[a.pkg] ?: 0
    }

    private fun labelOf(k: String) = if (isFolder(k)) folders[k]?.name ?: "" else apps[k]?.label ?: ""

    private fun newIcon(k: String): IconView = IconView(this, iconPx).apply {
        if (isFolder(k)) { folder = folders[k]?.items?.mapNotNull { apps[it]?.icon } ?: emptyList(); glassRoot = root; lightGlass = isLight }
        else bitmap = apps[k]?.icon
        badge = badgeFor(k)
    }

    private fun itemCell(key: String, inDock: Boolean): View {
        val cell = FrameLayout(this).apply { tag = key; clipChildren = false }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false }
        val iv = newIcon(key)
        col.addView(iv, LinearLayout.LayoutParams(-2, -2))
        if (!inDock && showLabels) col.addView(TextView(this).apply {
            text = labelOf(key); textSize = 12f; setTextColor(Color.WHITE); maxLines = 1
            ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER; typeface = font
            setShadowLayer(dpf(4f), 0f, dpf(0.5f), Color.argb(70, 0, 0, 0))
            setPadding(dp(2), 0, dp(2), 0)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = -iconPad + dp(5) })
        val ivSize = iconPx + iconPad * 2
        cell.addView(col, FrameLayout.LayoutParams(-1, -2, (if (inDock) Gravity.CENTER_VERTICAL else Gravity.TOP) or Gravity.CENTER_HORIZONTAL))
        if (editMode) {
            jiggle(col)
            val topOff = if (inDock) (dockH - ivSize) / 2 else 0
            cell.addView(minusBadge { askRemove(key) }, FrameLayout.LayoutParams(dp(24), dp(24)).apply {
                leftMargin = (((if (inDock && dockCellW > 0f) dockCellW else cw) - ivSize) / 2 + iconPad - dp(9)).toInt(); topMargin = topOff + iconPad - dp(9)
            })
            val t = editTouch(key, iv)
            iv.setOnTouchListener(t); cell.setOnTouchListener(t)
        } else {
            iv.setOnTouchListener(iconTouch(key, iv, null))
        }
        return cell
    }

    private fun jiggle(v: View) {
        val dur = 118L + (Math.random() * 30).toLong()
        val a = ObjectAnimator.ofFloat(v, "rotation", -1.6f, 1.6f).apply {
            duration = dur; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
        }
        a.start(); a.currentPlayTime = (Math.random() * dur).toLong(); jiggles.add(a)
    }

    private fun minusBadge(act: () -> Unit): View = object : View(this) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val r = width / 2f
            p.style = Paint.Style.FILL; p.color = if (isLight) Color.argb(235, 235, 235, 240) else Color.argb(235, 90, 90, 96)
            c.drawCircle(r, r, r, p)
            p.color = if (isLight) Color.BLACK else Color.WHITE; p.strokeWidth = dpf(2.2f); p.strokeCap = Paint.Cap.ROUND
            c.drawLine(r * 0.55f, r, r * 1.45f, r, p)
        }
    }.apply { setOnClickListener { act() }; elevation = dpf(2f) }

    private fun askRemove(key: String) {
        when {
            isFolder(key) -> iosAlert("“${labelOf(key)}”を削除しますか？", "フォルダの中のAppは、App ライブラリに移動します。",
                listOf(Triple("フォルダを削除", 2) { val f = folders.remove(key); pos.remove(key); dock.remove(key); f?.items?.forEach { hidden.add(it) }; saveLayout(); buildAll() },
                    Triple("キャンセル", 1) {}))
            key == SETTINGS_KEY -> iosAlert("“ホーム設定”を取り除きますか？", "App ライブラリからいつでも開けます。",
                listOf(Triple("ホーム画面から取り除く", 0) { removeFromHome(key) }, Triple("キャンセル", 1) {}))
            apps[key]?.shortcutId != null -> iosAlert("“${labelOf(key)}”を削除しますか？", null,
                listOf(Triple("削除", 2) { unpin(key) }, Triple("キャンセル", 1) {}))
            else -> iosAlert("“${labelOf(key)}”を削除しますか？", "Appを削除すると、そのデータも削除されます。ホーム画面から取り除くと、AppはApp ライブラリに残ります。",
                listOf(Triple("Appを削除", 2) { apps[key]?.let { uninstall(it.pkg) } },
                    Triple("ホーム画面から取り除く", 0) { removeFromHome(key) },
                    Triple("キャンセル", 1) {}))
        }
    }

    private fun removeFromHome(key: String) {
        pos.remove(key); dock.remove(key)
        for ((fk, f) in folders.entries.toList()) if (f.items.remove(key)) dissolveIfNeeded(fk)
        hidden.add(key)
        saveLayout(); buildAll()
    }

    private fun unpin(key: String) {
        val a = apps[key] ?: return
        try {
            val q = LauncherApps.ShortcutQuery().setPackage(a.pkg).setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            val keepIds = la.getShortcuts(q, me)?.map { it.id }?.filter { it != a.shortcutId } ?: emptyList()
            la.pinShortcuts(a.pkg, keepIds, me)
        } catch (e: Exception) {}
        pos.remove(key); dock.remove(key); apps.remove(key); saveLayout(); buildAll()
    }

    // フォルダの中身が1つになったら、フォルダをなくしてその場所に残りを置く
    private fun dissolveIfNeeded(fk: String) {
        val f = folders[fk] ?: return
        if (f.items.size > 1) return
        val rest = f.items.firstOrNull()
        val at = pos.remove(fk)
        if (at != null) { if (rest != null) pos[rest] = at }
        else { val j = dock.indexOf(fk); if (j >= 0) { dock.removeAt(j); if (rest != null) dock.add(j, rest) } }
        folders.remove(fk)
    }

    // フォルダの近くの空いている場所
    private fun nearFolder(fk: String): Pos {
        val at = pos[fk] ?: return firstFree(pos, maxPage(pos), 1 to 1, lastIndex(maxPage(pos)))
        return firstFree(pos, at.p, 1 to 1, at.r * 4 + at.c + 1)
    }

    // ========================================================
    // ふつうのときのアイコン
    private fun iconTouch(key: String, iv: IconView, inFolder: String?): View.OnTouchListener {
        var dx = 0f; var dy = 0f
        var longFired = false; var moved = false
        val slop = dp(9)
        val lp = Runnable {
            longFired = true; iv.isPressed = false
            iv.parent?.requestDisallowInterceptTouchEvent(true)
            iv.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showItemMenu(key, iv, inFolder)
        }
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; longFired = false; moved = false; iv.isPressed = true; iv.postDelayed(lp, 420) }
                MotionEvent.ACTION_MOVE -> {
                    val dist = hypot(e.rawX - dx, e.rawY - dy)
                    if (!longFired && dist > slop) { iv.removeCallbacks(lp); moved = true; iv.isPressed = false }
                    if (longFired && dist > dp(14) && dragKeys.isEmpty()) dragFromMenu(key, inFolder, e)
                }
                MotionEvent.ACTION_UP -> { iv.removeCallbacks(lp); iv.isPressed = false; if (!moved && !longFired) launch(key, iv) }
                MotionEvent.ACTION_CANCEL -> { iv.removeCallbacks(lp); iv.isPressed = false }
            }
            true
        }
    }

    private fun dragFromMenu(key: String, inFolder: String?, e: MotionEvent) {
        startDrag(key, e)
        main.post {
            closeOverlay(fast = true)
            if (inFolder != null) {
                val f = folders[inFolder]
                if (f != null && f.items.remove(key)) {
                    pos[key] = nearFolder(inFolder)
                    dissolveIfNeeded(inFolder)
                }
            }
            editMode = true
            snapshotBase(recapture = true)
            rebuildKeepingDrag()
        }
    }

    private fun editTouch(key: String, iv: IconView?): View.OnTouchListener {
        var dx = 0f; var dy = 0f; var started = false
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; started = false; pager.locked = true }
                MotionEvent.ACTION_MOVE -> if (!started && hypot(e.rawX - dx, e.rawY - dy) > dp(6)) { started = true; startDrag(key, e) }
                MotionEvent.ACTION_UP -> { if (dragKeys.isEmpty()) pager.locked = false; if (!started && isFolder(key) && iv != null) openFolder(key, iv) }
                MotionEvent.ACTION_CANCEL -> if (dragKeys.isEmpty()) pager.locked = false
            }
            true
        }
    }

    // ========================================================
    // 編集モード
    private fun setEdit(on: Boolean) {
        if (editMode == on) return
        editMode = on
        if (!on) { compactPages(); saveLayout() }
        buildAll(full = false)
    }

    private fun showEditMenu() {
        showMenu(editBtn, null, listOf(listOf(
            MItem("ウィジェットを追加", "plus") { openWidgetGallery() },
            MItem("カスタマイズ", "sun") { openCustomize() }),
            listOf(MItem("ホーム設定", "gear") { launch(SETTINGS_KEY, null) })), liftAnchor = false)
    }

    private fun openCustomize() {
        val fl = FrameLayout(this).apply { setOnClickListener { closeOverlay() } }
        val sheet = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isClickable = true; clipToOutline = true; setPadding(dp(18), dp(14), dp(18), dp(18)) }
        fun title(t: String) = sheet.addView(TextView(this).apply { text = t; textSize = 13f; setTypeface(font, Typeface.BOLD); setTextColor(if (isLight) Color.argb(170, 0, 0, 0) else Color.argb(190, 255, 255, 255)); setPadding(dp(4), dp(10), 0, dp(6)) })
        fun seg(items: List<String>, sel: Int, act: (Int) -> Unit) = sheet.addView(segmentView(items, sel) { act(it); main.postDelayed({ if (overlay === fl) { closeOverlay(fast = true); openCustomize() } }, 60) })
        title("アイコン")
        seg(listOf("名前あり", "名前なし"), if (showLabels) 0 else 1) { showLabels = it == 0; prefs.edit().putBoolean("labels", showLabels).apply(); bump(); buildAll() }
        title("外観")
        seg(listOf("自動", "ダーク", "ライト"), when (prefs.getInt("theme", 2)) { 0 -> 1; 1 -> 2; else -> 0 }) {
            prefs.edit().putInt("theme", when (it) { 1 -> 0; 2 -> 1; else -> 2 }).apply(); bump(); applyTheme()
        }
        title("ガラス")
        seg(Glass.LEVEL_NAMES, prefs.getInt("glass", 1)) { prefs.edit().putInt("glass", it).apply(); bump(); applyTheme() }
        title("ウィジェット")
        seg(listOf("標準", "ガラス"), if (widgetGlass) 1 else 0) { widgetGlass = it == 1; prefs.edit().putBoolean("widget_glass", widgetGlass).apply(); bump(); buildAll() }
        fl.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(10), 0, dp(10), navInset + dp(10)) })
        showOverlay(fl, blur = false)
        sheet.post { sheet.background = Glass.Panel(sheet, root, dpf(34f), 3) }
        sheet.translationY = dpf(300f); sheet.animate().translationY(0f).setDuration(300).setInterpolator(ease).start()
    }

    private fun segmentView(items: List<String>, sel: Int, act: (Int) -> Unit): View {
        val t = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(2), dp(2), dp(2), dp(2))
            background = GradientDrawable().apply { cornerRadius = dpf(10f); setColor(if (isLight) Color.argb(30, 0, 0, 0) else Color.argb(40, 255, 255, 255)) }
        }
        items.forEachIndexed { i, s ->
            t.addView(TextView(this).apply {
                text = s; textSize = 14f; gravity = Gravity.CENTER; setTextColor(inkC); maxLines = 1
                typeface = Typeface.create(font, if (i == sel) Typeface.BOLD else Typeface.NORMAL)
                setPadding(dp(4), dp(8), dp(4), dp(8))
                background = if (i == sel) GradientDrawable().apply { cornerRadius = dpf(8f); setColor(if (isLight) Color.WHITE else Color.parseColor("#636366")) } else null
                setOnClickListener { if (i != sel) act(i) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        return t
    }

    // ========================================================
    // ドラッグ
    //  ・1本目の指で掴んで動かす
    //  ・掴んだまま、別の指でほかのアイコンをタップすると、まとめて持てる（iPhone と同じ）
    //  ・掴んだまま、別の指で左右にはらうと、ページをめくれる
    //  ・画面の端に少し置いても、ページをめくれる
    private val dragKeys = mutableListOf<String>()
    private var dragView: View? = null
    private var dragHalfW = 0f; private var dragHalfH = 0f
    private var primaryId = -1
    private var tapId = -1; private var tapX = 0f; private var tapY = 0f; private var tapT = 0L; private var tapFlipped = false
    private var edgeSince = 0L
    private var lastFlip = 0L
    private var mergeKey: String? = null
    private var mergeSince = 0L
    private var pendingSpot: String? = null
    private val applyPending = Runnable { pendingSpot?.let { applySpot(it) } }
    private var basePos: Map<String, Pos> = emptyMap()
    private var baseDock: List<String> = emptyList()
    private var origPos: Map<String, Pos> = emptyMap()     // 持ち上げる前の配置（まるごと）
    private var origDock: List<String> = emptyList()

    // recapture=true：今の配置を「持ち上げる前」として覚え直す
    private fun snapshotBase(recapture: Boolean = false) {
        if (recapture || origPos.isEmpty()) { origPos = LinkedHashMap(pos); origDock = dock.toList() }
        basePos = origPos.filterKeys { it !in dragKeys }
        baseDock = origDock.filter { it !in dragKeys }
    }

    // ずらしたアイコンを元の場所に戻す（フォルダにしようとしたとき、相手が逃げないように）
    private fun restoreOrig() {
        val np = LinkedHashMap(origPos)
        for (k in dragKeys) if (k !in np && k in pos) np[k] = pos[k]!!
        if (np == pos && origDock == dock) return
        pos.clear(); pos.putAll(np); dock.clear(); dock.addAll(origDock)
        rebuildKeepingDrag()
    }

    private fun rootXY(rx: Float, ry: Float): Pair<Float, Float> {
        val b = IntArray(2); root.getLocationOnScreen(b)
        return (rx - b[0]) to (ry - b[1])
    }

    private fun startDrag(key: String, e: MotionEvent) {
        if (dragKeys.isNotEmpty()) return
        dragKeys.add(key)
        primaryId = e.getPointerId(0); tapId = -1
        pager.locked = true
        root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val dv: View
        if (isWidget(key)) {
            val cell = visibleCells().firstOrNull { it.tag == key }
            val src = (cell as? ViewGroup)?.getChildAt(0) ?: cell
            val bw = maxOf(1, src?.width ?: smallW); val bh = maxOf(1, src?.height ?: smallW)
            val snap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            try { src?.draw(Canvas(snap)) } catch (ex: Exception) {}
            dv = ImageView(this).apply { setImageBitmap(snap); scaleX = 1.05f; scaleY = 1.05f; elevation = dpf(14f) }
            root.addView(dv, FrameLayout.LayoutParams(bw, bh))
            dragHalfW = bw / 2f; dragHalfH = bh / 2f
        } else {
            dv = newIcon(key).apply { badge = 0; scaleX = 1.12f; scaleY = 1.12f; elevation = dpf(14f); alpha = 0.96f }
            root.addView(dv, FrameLayout.LayoutParams(-2, -2))
            dragHalfW = (iconPx + iconPad * 2) / 2f; dragHalfH = dragHalfW
        }
        dragView = dv
        val (x, y) = rootXY(e.rawX, e.rawY)
        dv.x = x - dragHalfW; dv.y = y - dragHalfH
        snapshotBase(recapture = true)
        hideDragged()
        root.dragHandler = { ev -> onDragEvent(ev) }
    }

    private fun hideDragged() {
        for (c in visibleCells()) if (c.tag in dragKeys) c.visibility = View.INVISIBLE
    }

    private fun visibleCells(): List<View> {
        val out = mutableListOf<View>()
        fun walk(v: View) {
            if (v.tag is String) { out.add(v); return }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        pager.pageView(pager.current)?.let { walk(it) }
        walk(dockView)
        return out
    }

    private fun iconOf(cell: View): IconView? {
        if (cell is IconView) return cell
        if (cell is ViewGroup) for (i in 0 until cell.childCount) iconOf(cell.getChildAt(i))?.let { return it }
        return null
    }

    private fun findIcon(key: String) = visibleCells().firstOrNull { it.tag == key }?.let { iconOf(it) }

    private fun flip(dir: Int): Boolean {
        val np = pager.current + dir
        if (np !in firstHome..homePages) return false
        pager.snapTo(np); lastFlip = System.currentTimeMillis()
        root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        main.postDelayed({ hideDragged() }, 380)
        return true
    }

    private fun onDragEvent(e: MotionEvent): Boolean {
        val key = dragKeys.firstOrNull() ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val idx = e.findPointerIndex(primaryId)
                // 2本目の指：左右にはらったらページをめくる
                val ti = if (tapId >= 0) e.findPointerIndex(tapId) else -1
                if (ti >= 0 && !tapFlipped) {
                    val ddx = e.getX(ti) - tapX
                    if (abs(ddx) > dp(50) && abs(ddx) > abs(e.getY(ti) - tapY)) { tapFlipped = true; flip(if (ddx < 0) 1 else -1) }
                }
                if (idx < 0) return true
                val x = e.getX(idx); val y = e.getY(idx)
                dragView?.x = x - dragHalfW; dragView?.y = y - dragHalfH
                // 端に置いたら、すぐとなりのページへ（置いたままなら続けてめくる）
                val zone = dp(36)
                val edge = x < zone || x > root.width - zone
                val now = System.currentTimeMillis()
                if (edge) {
                    if (edgeSince == 0L) edgeSince = now
                    if (now - edgeSince > 260 && now - lastFlip > 650) flip(if (x < zone) -1 else 1)
                } else edgeSince = 0L
                if (isWidget(key)) track(key, x - dragHalfW + cw / 2, y - dragHalfH + cellH() / 2, x, y) else track(key, x, y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val ai = e.actionIndex
                if (e.getPointerId(ai) != primaryId) { tapId = e.getPointerId(ai); tapX = e.getX(ai); tapY = e.getY(ai); tapT = System.currentTimeMillis(); tapFlipped = false }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val ai = e.actionIndex; val id = e.getPointerId(ai)
                if (id == primaryId) { drop(); return true }
                if (id == tapId) {
                    if (!tapFlipped && hypot(e.getX(ai) - tapX, e.getY(ai) - tapY) < dp(16) && System.currentTimeMillis() - tapT < 500) addToGroup(e.getX(ai), e.getY(ai))
                    tapId = -1
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drop()
        }
        return true
    }

    // 2本目の指でタップしたアイコンを、持っている束に加える
    private fun addToGroup(x: Float, y: Float) {
        if (isWidget(dragKeys.first())) return
        val b = IntArray(2); root.getLocationInWindow(b)
        for (c in visibleCells()) {
            val k = c.tag as String
            if (k in dragKeys || isWidget(k) || c.visibility != View.VISIBLE) continue
            val a = IntArray(2); c.getLocationInWindow(a)
            val l = a[0] - b[0]; val t = a[1] - b[1]
            if (x >= l && x < l + c.width && y >= t && y < t + c.height) {
                dragKeys.add(k)
                // 束のほうへ吸い込まれるように
                val dv = dragView
                val ic = iconOf(c)
                if (dv != null && ic != null) {
                    c.animate().x(c.x + (dv.x - (l + ic.left)) * 0.6f).y(c.y + (dv.y - (t + ic.top)) * 0.6f).alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(200)
                        .withEndAction { c.visibility = View.INVISIBLE }.start()
                } else c.visibility = View.INVISIBLE
                (dv as? IconView)?.let { it.badge = dragKeys.size; it.invalidate() }
                root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                snapshotBase()
                pendingSpot?.let { applySpot(it, force = true) }
                return
            }
        }
    }

    // 指の下を調べる
    private fun track(key: String, x: Float, y: Float, fx: Float = x, fy: Float = y) {
        var spot: String? = null
        var merge: String? = null
        var occupied = false
        val canMerge = dragKeys.none { isWidget(it) || isFolder(it) }
        if (y > dockTopY() - dp(4) && !isWidget(key)) {
            if (dragKeys.none { isFolder(it) }) spot = "d:" + ((x - dockView.left - dockView.paddingLeft) / ((dockView.width - dockView.paddingLeft - dockView.paddingRight) / 4f).coerceAtLeast(1f)).toInt().coerceIn(0, 3)
        } else {
            val p = pager.current - firstHome
            if (p in 0 until homePages && y > gridTop() - dp(10)) {
                val ch = cellH()
                val col = ((x - side) / cw).toInt().coerceIn(0, 3)
                val row = ((y - gridTop()) / ch).toInt().coerceIn(0, 5)
                val cover = occupantAt(basePos, p, row, col)
                if (cover != null && canMerge && !isWidget(cover)) {
                    val q = basePos[cover]!!
                    val cx = side + q.c * cw + cw / 2
                    val cy = gridTop() + q.r * ch + iconPad + iconPx / 2f
                    // アイコンの上（ほぼ全体）に重ねたらフォルダ。ずらすのはふちのあたりだけ
                    if (abs(x - cx) < iconPx * 0.46f && abs(y - cy) < iconPx * 0.5f) merge = cover
                }
                // ウィジェットを、同じ大きさのウィジェット（スタック）の真ん中に重ねたらスタックにする
                val fcol = ((fx - side) / cw).toInt().coerceIn(0, 3)
                val frow = ((fy - gridTop()) / ch).toInt().coerceIn(0, 5)
                val under = occupantAt(basePos, p, frow, fcol)
                if (dragKeys.size == 1 && isWidget(key) && !isStack(key) && under != null && under != key && isWidget(under) && sizeOf(under) == sizeOf(key)) {
                    val q = basePos[under]!!
                    val (wpx, hpx) = widgetPx(under)
                    val cx = side + q.c * cw + (cw - iconPx) / 2 + wpx / 2f
                    val cy = gridTop() + q.r * ch + iconPad + hpx / 2f
                    if (abs(fx - cx) < wpx * 0.3f && abs(fy - cy) < hpx * 0.3f) merge = under
                }
                if (merge == null) { spot = "h:$p:$row:$col"; occupied = cover != null }
            }
        }
        if (merge != mergeKey) {
            mergeKey?.let { k -> popTarget(k, 1f) }
            mergeKey = merge; mergeSince = System.currentTimeMillis()
            if (merge != null) {
                // 相手がずれていたら元に戻してから、ふくらませる
                main.removeCallbacks(applyPending); pendingSpot = null
                restoreOrig()
                val k = merge
                root.post { popTarget(k, if (isWidget(k)) 1.05f else 1.18f) }
            }
        }
        if (merge != null) return
        if (spot != pendingSpot) {
            pendingSpot = spot
            main.removeCallbacks(applyPending)
            // 空いている場所はすぐ、アイコンのある場所は少し待ってからずらす
            if (spot != null) main.postDelayed(applyPending, if (occupied) 450L else 140L)
        }
    }

    // 置いてみる（つねに「持ち上げる前の配置」から計算するので、指をよそへ動かすと元に戻る）
    private fun applySpot(spot: String, force: Boolean = false) {
        if (dragKeys.isEmpty()) return
        val newPos = LinkedHashMap(basePos); val newDock = baseDock.toMutableList()
        val f = spot.split(":")
        if (f[0] == "d") {
            val slot = f[1].toInt()
            if (newDock.size + dragKeys.size > 4) return
            var at = slot.coerceAtMost(newDock.size)
            for (k in dragKeys) { newDock.add(at, k); at++ }
        } else {
            val p = f[1].toInt(); val r = f[2].toInt(); val c = f[3].toInt()
            val k0 = dragKeys.first()
            val occ = occupantAt(newPos, p, r, c)
            if (!isWidget(k0) && occ != null && !isWidget(occ)) pushInsert(newPos, k0, p, r * 4 + c)
            else placeForce(newPos, k0, Pos(p, r, c))
            var after = newPos[k0]!!.let { it.r * 4 + it.c + 1 }
            for (k in dragKeys.drop(1)) {
                val o2 = if (after < 24) occupantAt(newPos, p, after / 4, after % 4) else null
                if (after < 24 && o2 != null && !isWidget(o2)) pushInsert(newPos, k, p, after)
                else newPos[k] = firstFree(newPos, p, 1 to 1, after)
                after = newPos[k]!!.let { if (it.p == p) it.r * 4 + it.c + 1 else after }
            }
        }
        if (!force && newPos == pos && newDock == dock) return
        pos.clear(); pos.putAll(newPos); dock.clear(); dock.addAll(newDock)
        rebuildKeepingDrag()
    }

    private fun rebuildKeepingDrag() {
        val old = HashMap<String, Pair<Float, Float>>()
        for (c in visibleCells()) { val a = IntArray(2); c.getLocationInWindow(a); old[c.tag as String] = a[0].toFloat() to a[1].toFloat() }
        buildAll(full = false)
        hideDragged()
        root.post {
            for (c in visibleCells()) {
                val o = old[c.tag as String] ?: continue
                if (c.tag in dragKeys) continue
                val a = IntArray(2); c.getLocationInWindow(a)
                val tx = o.first - a[0]; val ty = o.second - a[1]
                if (abs(tx) < 1 && abs(ty) < 1) continue
                c.translationX = tx; c.translationY = ty
                c.animate().translationX(0f).translationY(0f).setDuration(230).setInterpolator(DecelerateInterpolator(1.6f)).start()
            }
        }
    }

    // 重ねる相手を、ふくらませて見せる
    private fun popTarget(k: String, s: Float) {
        val cell = visibleCells().firstOrNull { it.tag == k } ?: return
        val v: View? = if (isWidget(k)) (cell as? ViewGroup)?.getChildAt(0) else iconOf(cell)
        v?.animate()?.scaleX(s)?.scaleY(s)?.setDuration(170)?.start()
    }

    // ウィジェットをウィジェットに重ねた：スタックを作る（スタックなら、いちばん上に入れる）
    private fun mergeWidgets(k: String, target: String) {
        pos.remove(k)
        if (isStack(target)) { stacks[target]?.add(0, k); stackSel[target] = 0 }
        else {
            val sk = "k:${System.currentTimeMillis()}:${wSize(target)}"
            stacks[sk] = mutableListOf(k, target); stackSel[sk] = 0
            val at = pos.remove(target)
            if (at != null) pos[sk] = at
        }
        saveLayout(); buildAll(full = false)
    }

    private fun drop() {
        val keys = dragKeys.toList()
        if (keys.isEmpty()) return
        main.removeCallbacks(applyPending)
        val merge = mergeKey
        if (merge != null && System.currentTimeMillis() - mergeSince > 220) {
            mergeKey = null; pendingSpot = null
            dragView?.let { root.removeView(it) }
            dragKeys.clear(); root.dragHandler = null; pager.locked = false; dragView = null
            if (isWidget(merge)) mergeWidgets(keys.first(), merge) else mergeInto(keys, merge)
            return
        }
        pendingSpot?.let { applySpot(it) }
        // どこにも置けなかったもの（ドックからはみ出した等）は元に戻す
        for (k in keys) if (k !in pos && k !in dock) pos[k] = firstFree(pos, maxOf(0, pager.current - firstHome), sizeOf(k))
        mergeKey = null; pendingSpot = null
        dragKeys.clear(); root.dragHandler = null; pager.locked = false; primaryId = -1; tapId = -1
        saveLayout(); buildAll()
        val dv = dragView ?: return
        dragView = null
        val key = keys.first()
        root.post {
            val cell = visibleCells().firstOrNull { it.tag == key }
            val target: View? = if (isWidget(key)) (cell as? ViewGroup)?.getChildAt(0) else cell?.let { iconOf(it) }
            if (target == null) { root.removeView(dv); return@post }
            cell?.visibility = View.INVISIBLE
            val a = IntArray(2); target.getLocationInWindow(a)
            val b = IntArray(2); root.getLocationInWindow(b)
            dv.animate().x((a[0] - b[0]).toFloat()).y((a[1] - b[1]).toFloat()).scaleX(1f).scaleY(1f).setDuration(200)
                .withEndAction { root.removeView(dv); cell?.visibility = View.VISIBLE }.start()
        }
    }

    // アイコン（何個でも）を別のアイコンに重ねた：フォルダを作る／フォルダに入れる
    private fun mergeInto(keys: List<String>, target: String) {
        for (k in keys) { pos.remove(k); dock.remove(k) }
        val fk: String
        if (isFolder(target)) {
            fk = target; folders[fk]?.items?.addAll(keys)
        } else {
            fk = "f:${System.currentTimeMillis()}"
            folders[fk] = Folder(categoryName(apps[target]), (listOf(target) + keys).toMutableList())
            val at = pos.remove(target)
            if (at != null) pos[fk] = at else { val j = dock.indexOf(target); if (j >= 0) dock[j] = fk else pos[fk] = firstFree(pos, 0, 1 to 1) }
        }
        saveLayout(); buildAll()
        root.post { openFolder(fk, findIcon(fk)) }
    }

    private fun categoryName(a: App?): String = when (a?.category) {
        ApplicationInfo.CATEGORY_SOCIAL -> "ソーシャル"
        ApplicationInfo.CATEGORY_GAME -> "ゲーム"
        ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO -> "エンターテインメント"
        ApplicationInfo.CATEGORY_IMAGE -> "写真とビデオ"
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> "仕事効率化"
        ApplicationInfo.CATEGORY_NEWS -> "情報と読書"
        ApplicationInfo.CATEGORY_MAPS -> "ナビゲーション"
        else -> "ユーティリティ"
    }

    // ========================================================
    // 開く・戻る
    private var zoomView: ZoomView? = null
    private var returning = false
    private var lastKey: String? = null
    private val ease = PathInterpolator(0.22f, 0.9f, 0.28f, 1f)

    private fun launch(key: String, from: IconView?) {
        if (isFolder(key)) { openFolder(key, from); return }
        val app = apps[key] ?: return
        prefs.edit().putInt("cnt_$key", prefs.getInt("cnt_$key", 0) + 1).apply()
        if (from == null || !from.isAttachedToWindow) { startApp(app, null); return }
        val r = from.iconRect(root)
        val z = ZoomView(this).apply {
            this.from = r; icon = app.icon; startRadius = iconPx * 0.225f
            color = if (key == SETTINGS_KEY) (if (isLight) Color.parseColor("#F2F2F7") else Color.BLACK) else Ios.iconBg(app.icon)
        }
        zoomView?.let { root.removeView(it) }
        zoomView = z
        // 後ろのホームを少し暗く
        val dim = dimView ?: View(this).apply { setBackgroundColor(Color.BLACK) }.also { dimView = it }
        (dim.parent as? ViewGroup)?.removeView(dim)
        root.addView(dim, FrameLayout.LayoutParams(-1, -1)); dim.alpha = 0f
        root.addView(z, FrameLayout.LayoutParams(-1, -1))
        statusBar.bringToFront()
        from.visibility = View.INVISIBLE
        // 開く：アプリの板がアイコンからふわっと広がる。ホームは少し奥へ（前へ寄って見える）
        val spring = Spring(0.9f, 7.2f)
        for (v in listOf(pager, dockView, pill)) v.animate().scaleX(1.1f).scaleY(1.1f).setDuration(460).setInterpolator(spring).withLayer().start()
        var started = false
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 460; interpolator = spring
            addUpdateListener {
                val k = it.animatedValue as Float
                z.k = k
                z.iconAlpha = 1f - (it.animatedFraction / 0.38f)
                dim.alpha = 0.28f * it.animatedFraction
                if (!started && it.animatedFraction > 0.72f) { started = true; startApp(app, Rect(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())) }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) { from.visibility = View.VISIBLE }
            })
            start()
        }
    }
    private var dimView: View? = null

    private fun startApp(app: App, bounds: Rect?) {
        try {
            val opts = ActivityOptions.makeCustomAnimation(this, R.anim.iori_fade_in, R.anim.iori_hold).toBundle()
            when {
                app.key == SETTINGS_KEY -> startActivity(Intent(this, SettingsActivity::class.java), opts)
                app.shortcutId != null -> la.startShortcut(app.pkg, app.shortcutId, bounds, opts, me)
                else -> la.startMainActivity(app.comp, me, bounds, opts)
            }
            returning = true; lastKey = app.key
        } catch (e: Exception) {
            resetHome()
            Toast.makeText(this, "開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun resetHome() {
        zoomView?.let { root.removeView(it) }; zoomView = null
        dimView?.let { root.removeView(it) }
        for (v in listOf(pager, dockView, pill)) { v.animate().cancel(); v.scaleX = 1f; v.scaleY = 1f; v.alpha = 1f }
        updateChrome(pager.current.toFloat())
    }

    private fun playReturn() {
        val z = zoomView
        if (!returning || z == null) { returning = false; resetHome(); return }
        returning = false
        val target = lastKey?.let { findIcon(it) }
        // アイコンの「ホームでの位置」（ホームは拡大されているので、元の大きさでの位置を計算）
        val home0 = target?.let { Glass.offsetOf(it, root) }
        if (target != null && home0 != null) {
            val l = home0[0] + target.pad; val t = home0[1] + target.pad
            z.from = RectF(l, t, l + target.iconPx, t + target.iconPx); target.visibility = View.INVISIBLE
        } else { val cx = root.width / 2f; val cy = root.height / 2f; z.from = RectF(cx - iconPx / 2f, cy - iconPx / 2f, cx + iconPx / 2f, cy + iconPx / 2f) }
        val dim = dimView
        // 戻る：板がアイコンへふわっと縮んで、少し弾んで止まる。ホームは手前から元の大きさへ
        val spring = Spring(0.72f, 7.6f)
        for (v in listOf(pager, dockView, pill)) {
            v.scaleX = 1.1f; v.scaleY = 1.1f; v.alpha = 1f
            v.animate().scaleX(1f).scaleY(1f).setDuration(560).setInterpolator(Spring(0.9f, 7.2f)).withLayer().start()
        }
        z.k = 1f; z.iconAlpha = 0f; z.alpha = 1f
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 560; interpolator = spring
            addUpdateListener {
                val s = it.animatedValue as Float
                z.k = 1f - s
                z.iconAlpha = ((s - 0.35f) / 0.4f)
                dim?.alpha = 0.28f * (1f - it.animatedFraction)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    root.removeView(z); if (zoomView === z) zoomView = null
                    dim?.let { root.removeView(it) }
                    target?.visibility = View.VISIBLE
                    updateChrome(pager.current.toFloat())
                }
            })
            start()
        }
    }

    // アンインストール（Android 9 以降は REQUEST_DELETE_PACKAGES の許可が要る。無いと何も起きない）
    // 最初から入っているアプリ（消せないもの）は、アプリ情報の画面を開いて「無効にする」を選べるようにする
    private fun uninstall(pkg: String) {
        val sys = try { (packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0 } catch (e: Exception) { false }
        val upd = try { (packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 } catch (e: Exception) { false }
        if (sys && !upd) {
            Toast.makeText(this, "最初から入っているAppは削除できないため、アプリ情報を開きます", Toast.LENGTH_SHORT).show()
            safeStart(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))); return
        }
        try { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: Exception) { safeStart(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))) }
    }

    private fun safeStart(i: Intent) {
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) {
            Toast.makeText(this, "開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    // ========================================================
    // 重ねて出すもの
    private fun showOverlay(v: View, blur: Boolean = true, closed: (() -> Unit)? = null) {
        closeOverlay(fast = true)
        overlay = v; onOverlayClosed = closed
        root.addView(v, FrameLayout.LayoutParams(-1, -1))
        updateEdgeGestures()
        statusBar.bringToFront()
        v.alpha = 0f; v.animate().alpha(1f).setDuration(180).start()
        if (blur) setBlur(true)
    }

    private fun closeOverlay(fast: Boolean = false) {
        val v = overlay ?: return
        overlay = null; imeTarget = null
        updateEdgeGestures()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        if (fast) root.removeView(v) else v.animate().alpha(0f).setDuration(160).withEndAction { root.removeView(v) }.start()
        setBlur(false)
        val cb = onOverlayClosed; onOverlayClosed = null
        cb?.invoke()
    }

    // ホーム画面では、左右の端からはらっても Android の「戻る」を出さない（ページ送りを優先）
    // ホームアプリは 200dp の上限なしで、端全体を外せる。フォルダや検索を開いているときは「戻る」で閉じられるように戻す
    private fun updateEdgeGestures() {
        if (Build.VERSION.SDK_INT < 29 || !::root.isInitialized) return
        val w = root.width; val h = root.height
        root.systemGestureExclusionRects = if (overlay == null && w > 0)
            listOf(android.graphics.Rect(0, 0, dp(48), h), android.graphics.Rect(w - dp(48), 0, w, h)) else emptyList()
    }

    private fun hairline(color: Int) = View(this).apply { setBackgroundColor(color) }
    private val inkC get() = if (isLight) Color.BLACK else Color.WHITE
    private val lineC get() = if (isLight) Color.argb(50, 0, 0, 0) else Color.argb(60, 255, 255, 255)

    private fun pressBg() = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply { setColor(if (isLight) Color.argb(28, 0, 0, 0) else Color.argb(36, 255, 255, 255)) })
    }

    // ---------- 長押しメニュー ----------
    private fun appShortcuts(app: App): List<ShortcutInfo> = try {
        if (app.comp == null || app.shortcutId != null || !la.hasShortcutHostPermission()) emptyList()
        else {
            val q = LauncherApps.ShortcutQuery().setPackage(app.pkg).setActivity(app.comp)
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST)
            (la.getShortcuts(q, me) ?: emptyList()).filter { it.isEnabled }
                .sortedWith(compareBy<ShortcutInfo>({ if (it.isDeclaredInManifest) 0 else 1 }, { it.rank })).take(4)
        }
    } catch (e: Exception) { emptyList() }

    private fun drawableBmp(dr: Drawable?, size: Int): Bitmap? {
        dr ?: return null
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); dr.setBounds(0, 0, size, size); dr.draw(c)
        return b
    }

    private fun showItemMenu(key: String, iv: IconView, inFolder: String?, fromLibrary: Boolean = false) {
        val groups = mutableListOf<List<MItem>>()
        val app = apps[key]
        if (isFolder(key)) {
            groups.add(listOf(MItem("名称変更", "pencil") { renameFolder(key) }, MItem("ホーム画面を編集", "grid") { setEdit(true) }))
        } else if (key == SETTINGS_KEY) {
            groups.add(listOf(MItem("ホーム画面を編集", "grid") { setEdit(true) }))
        } else if (app?.shortcutId != null) {
            groups.add(listOf(MItem("ホーム画面を編集", "grid") { setEdit(true) }, MItem("ブックマークを削除", "trash", red = true) { askRemove(key) }))
        } else if (app != null) {
            val sc = appShortcuts(app)
            if (sc.isNotEmpty()) groups.add(sc.map { s ->
                val ic = try { la.getShortcutIconDrawable(s, resources.displayMetrics.densityDpi) } catch (e: Exception) { null }
                MItem(s.shortLabel?.toString() ?: "", bmp = drawableBmp(ic, dp(22))) {
                    try { la.startShortcut(s.`package`, s.id, null, null, me) } catch (e: Exception) { Toast.makeText(this, "開けませんでした", Toast.LENGTH_SHORT).show() }
                }
            })
            val g = mutableListOf<MItem>()
            if (fromLibrary && !onHome(key)) g.add(MItem("ホーム画面に追加", "plus") {
                hidden.remove(key); val lp = maxPage(pos); pos[key] = firstFree(pos, lp, 1 to 1, lastIndex(lp)); saveLayout(); buildAll()
            })
            if (inFolder != null) g.add(MItem("フォルダから取り除く", "folder") {
                if (folders[inFolder]?.items?.remove(key) == true) {
                    pos[key] = nearFolder(inFolder)
                    dissolveIfNeeded(inFolder); saveLayout(); buildAll()
                }
            })
            if (!fromLibrary) g.add(MItem("ホーム画面を編集", "grid") { setEdit(true) })
            g.add(MItem("Appを共有", "share") {
                safeStart(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "https://play.google.com/store/apps/details?id=${app.pkg}"), "Appを共有"))
            })
            g.add(MItem("Appの情報", "info") { try { la.startAppDetailsActivity(app.comp, me, null, null) } catch (e: Exception) {} })
            g.add(MItem("Appを削除", "minus", red = true) {
                if (fromLibrary) uninstall(app.pkg) else askRemove(key)
            })
            groups.add(g)
        }
        showMenu(iv, key, groups)
    }

    private fun showMenu(anchor: View, key: String?, groups: List<List<MItem>>, liftAnchor: Boolean = true) {
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.argb(if (liftAnchor) 40 else 0, 0, 0, 0)); setOnClickListener { closeOverlay() } }
        val a = IntArray(2); anchor.getLocationInWindow(a)
        val b = IntArray(2); root.getLocationInWindow(b)
        val r = if (anchor is IconView) anchor.iconRect(root)
            else RectF((a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat(), (a[0] - b[0] + anchor.width).toFloat(), (a[1] - b[1] + anchor.height).toFloat())
        if (liftAnchor) {
            if (anchor is IconView && key != null) {
                val lifted = newIcon(key).apply { elevation = dpf(10f) }
                fl.addView(lifted, FrameLayout.LayoutParams(-2, -2).apply { leftMargin = (r.left - iconPad).toInt(); topMargin = (r.top - iconPad).toInt() })
                lifted.animate().scaleX(1.06f).scaleY(1.06f).setDuration(200).start()
            } else {
                val snap = Bitmap.createBitmap(maxOf(1, anchor.width), maxOf(1, anchor.height), Bitmap.Config.ARGB_8888)
                try { anchor.draw(Canvas(snap)) } catch (e: Exception) {}
                val siv = ImageView(this).apply { setImageBitmap(snap); elevation = dpf(10f) }
                fl.addView(siv, FrameLayout.LayoutParams(anchor.width, anchor.height).apply { leftMargin = r.left.toInt(); topMargin = r.top.toInt() })
                siv.animate().scaleX(1.03f).scaleY(1.03f).setDuration(200).start()
            }
        }
        val mw = dp(250)
        val menu = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipToOutline = true; elevation = dpf(12f) }
        groups.forEachIndexed { gi, g ->
            if (gi > 0) menu.addView(View(this).apply { setBackgroundColor(if (isLight) Color.argb(22, 0, 0, 0) else Color.argb(90, 0, 0, 0)) }, LinearLayout.LayoutParams(-1, dp(8)))
            g.forEachIndexed { i, m ->
                if (i > 0) menu.addView(hairline(lineC), LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)))
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(12), dp(16), dp(12)); background = pressBg()
                    setOnClickListener { closeOverlay(); m.act() }
                }
                val col = if (m.red) Color.parseColor("#FF3B30") else inkC
                row.addView(TextView(this).apply { text = m.label; textSize = 16.5f; setTextColor(col); typeface = font; maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                    LinearLayout.LayoutParams(0, -2, 1f))
                if (m.bmp != null) row.addView(ImageView(this).apply { setImageBitmap(m.bmp) }, LinearLayout.LayoutParams(dp(22), dp(22)))
                else if (m.glyph != null) row.addView(GlyphView(this, m.glyph, col), LinearLayout.LayoutParams(dp(20), dp(20)))
                menu.addView(row, LinearLayout.LayoutParams(-1, -2))
            }
        }
        menu.measure(View.MeasureSpec.makeMeasureSpec(mw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val mh = menu.measuredHeight
        var top = r.bottom + dp(10)
        if (top + mh > root.height - navInset - dp(12)) top = r.top - dp(10) - mh
        top = top.coerceAtLeast(dp(4).toFloat())
        var left = if (r.centerX() < root.width / 2) r.left else r.right - mw
        left = left.coerceIn(dp(12).toFloat(), (root.width - mw - dp(12)).toFloat())
        fl.addView(menu, FrameLayout.LayoutParams(mw, -2).apply { leftMargin = left.toInt(); topMargin = top.toInt() })
        showOverlay(fl)
        menu.post { menu.background = Glass.Panel(menu, root, dpf(16f), 3) }
        menu.pivotX = (r.centerX() - left).coerceIn(0f, mw.toFloat()); menu.pivotY = if (top > r.top) 0f else mh.toFloat()
        menu.scaleX = 0.5f; menu.scaleY = 0.5f; menu.alpha = 0f
        menu.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(260).setInterpolator(PathInterpolator(0.3f, 1.25f, 0.4f, 1f)).start()
    }

    // ---------- iPhone の確認ダイアログ ----------
    private fun iosAlert(title: String, msg: String?, buttons: List<Triple<String, Int, () -> Unit>>) {
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.argb(90, 0, 0, 0)); isClickable = true }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipToOutline = true }
        box.addView(TextView(this).apply { text = title; textSize = 17f; setTypeface(font, Typeface.BOLD); setTextColor(inkC); gravity = Gravity.CENTER
            setPadding(dp(18), dp(20), dp(18), if (msg == null) dp(18) else dp(4)) })
        if (msg != null) box.addView(TextView(this).apply { text = msg; textSize = 13f; typeface = font; setTextColor(inkC); gravity = Gravity.CENTER
            setPadding(dp(18), 0, dp(18), dp(18)) })
        val side2 = buttons.size == 2
        val btnRow = LinearLayout(this).apply { orientation = if (side2) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        val ordered = if (side2) buttons.sortedBy { if (it.second == 1) 0 else 1 } else buttons
        ordered.forEachIndexed { i, btn ->
            if (i > 0) btnRow.addView(hairline(lineC), if (side2) LinearLayout.LayoutParams(maxOf(1, dp(1) / 2), -1) else LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)))
            btnRow.addView(TextView(this).apply {
                text = btn.first; textSize = 17f; gravity = Gravity.CENTER; setPadding(dp(8), dp(12), dp(8), dp(12)); maxLines = 1
                typeface = Typeface.create(font, if (btn.second == 1) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (btn.second == 2) Color.parseColor("#FF3B30") else Color.parseColor("#007AFF"))
                background = pressBg()
                setOnClickListener { closeOverlay(); btn.third() }
            }, if (side2) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2))
        }
        box.addView(hairline(lineC), LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)))
        box.addView(btnRow)
        fl.addView(box, FrameLayout.LayoutParams(dp(270), -2, Gravity.CENTER))
        showOverlay(fl, blur = false)
        box.post { box.background = Glass.Panel(box, root, dpf(22f), 3) }
        box.scaleX = 1.15f; box.scaleY = 1.15f
        box.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    private fun iosPrompt(title: String, value: String, done: (String) -> Unit) {
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.argb(90, 0, 0, 0)); isClickable = true }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipToOutline = true }
        box.addView(TextView(this).apply { text = title; textSize = 17f; setTypeface(font, Typeface.BOLD); setTextColor(inkC); gravity = Gravity.CENTER
            setPadding(dp(18), dp(20), dp(18), dp(12)) })
        val et = EditText(this).apply {
            setText(value); setSelectAllOnFocus(true); setSingleLine(true); textSize = 14f; typeface = font; setTextColor(inkC)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply { cornerRadius = dpf(7f); setColor(if (isLight) Color.WHITE else Color.parseColor("#1C1C1E")); setStroke(maxOf(1, dp(1) / 2), lineC) }
        }
        box.addView(et, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), 0, dp(16), dp(18)) })
        box.addView(hairline(lineC), LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(t: String, bold: Boolean, act: () -> Unit) = TextView(this).apply {
            text = t; textSize = 17f; gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(12))
            typeface = Typeface.create(font, if (bold) Typeface.BOLD else Typeface.NORMAL); setTextColor(Color.parseColor("#007AFF"))
            background = pressBg(); setOnClickListener { act() }
        }
        row.addView(btn("キャンセル", false) { closeOverlay() }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(hairline(lineC), LinearLayout.LayoutParams(maxOf(1, dp(1) / 2), -1))
        row.addView(btn("OK", true) { val t = et.text.toString().trim(); closeOverlay(); if (t.isNotEmpty()) done(t) }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(row)
        fl.addView(box, FrameLayout.LayoutParams(dp(270), -2, Gravity.CENTER).apply { bottomMargin = dp(120) })
        showOverlay(fl, blur = false)
        box.post { box.background = Glass.Panel(box, root, dpf(22f), 3) }
        showKeyboard(et)
    }

    private fun renameFolder(fk: String) {
        val f = folders[fk] ?: return
        iosPrompt("フォルダ名", f.name) { f.name = it; saveLayout(); buildAll() }
    }

    // ========================================================
    // フォルダを開く
    private fun openFolder(fk: String, from: IconView?) {
        val f = folders[fk] ?: return
        openGrid(f.name, f.items.toList(), fk, from)
    }

    private fun openGrid(title: String, keys: List<String>, fk: String?, from: IconView?) {
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.argb(50, 0, 0, 0)); setOnClickListener { closeOverlay() } }
        val pw = (screenW * 0.8f).toInt()
        val cellW = (pw - dp(28)) / 3
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val tv = TextView(this).apply {
            text = title; textSize = 30f; setTypeface(font, Typeface.BOLD); setTextColor(Color.WHITE); gravity = Gravity.CENTER
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            if (fk != null) setOnClickListener { closeOverlay(fast = true); renameFolder(fk) }
        }
        col.addView(tv, LinearLayout.LayoutParams(pw, -2).apply { bottomMargin = dp(18) })
        val panel = FrameLayout(this).apply { isClickable = true; clipToOutline = true }
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(18), dp(14), dp(10)) }
        keys.chunked(3).forEach { rowKeys ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowKeys.forEach { k ->
                val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                val iv = newIcon(k)
                iv.setOnTouchListener(if (fk != null) iconTouch(k, iv, fk) else libTouch(k, iv))
                c.addView(iv)
                c.addView(TextView(this).apply {
                    text = labelOf(k); textSize = 12f; setTextColor(Color.WHITE); typeface = font; maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = -iconPad + dp(5); bottomMargin = dp(10) })
                row.addView(c, LinearLayout.LayoutParams(cellW, -2))
            }
            grid.addView(row)
        }
        sc.addView(grid)
        val rowH = iconPx + iconPad + dp(30)
        val ph = maxOf(pw, dp(28) + rowH * 3)
        panel.addView(sc, FrameLayout.LayoutParams(-1, -1))
        col.addView(panel, LinearLayout.LayoutParams(pw, ph))
        fl.addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        showOverlay(fl) { if (fk != null) buildAll() }
        panel.post { panel.background = Glass.Panel(panel, root, dpf(40f), if (isLight) 1 else 0) }
        if (from != null) {
            val r = from.iconRect(root)
            col.post {
                val a = IntArray(2); col.getLocationInWindow(a); val b = IntArray(2); root.getLocationInWindow(b)
                col.pivotX = r.centerX() - (a[0] - b[0]); col.pivotY = r.centerY() - (a[1] - b[1])
                col.scaleX = 0.25f; col.scaleY = 0.25f
                col.animate().scaleX(1f).scaleY(1f).setDuration(300).setInterpolator(ease).withLayer().start()
            }
        } else { col.scaleX = 0.9f; col.scaleY = 0.9f; col.animate().scaleX(1f).scaleY(1f).setDuration(220).start() }
    }

    // ========================================================
    // 検索
    private fun updateIme() {
        val t = imeTarget ?: return
        val lp = t.layoutParams as? FrameLayout.LayoutParams ?: return
        lp.bottomMargin = maxOf(imeH, navInset) + dp(10)
        t.layoutParams = lp
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply { cornerRadius = dpf(22f); setColor(Color.argb(46, 255, 255, 255)) }
    }

    private fun sectionTitle(t: String) = TextView(this).apply {
        text = t; textSize = 14f; setTypeface(font, Typeface.BOLD); setTextColor(Color.argb(200, 255, 255, 255))
        setPadding(dp(4), dp(16), dp(4), dp(8))
    }

    private fun appGrid(list: List<App>, closeFirst: Boolean = true): LinearLayout {
        val g = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.chunked(4).forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { a ->
                val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                val iv = IconView(this, (iconPx * 0.9f).toInt()).apply { bitmap = a.icon }
                iv.setOnClickListener { if (editMode) return@setOnClickListener; if (closeFirst) { closeOverlay(fast = true); launch(a.key, null) } else launch(a.key, iv) }
                if (editMode && !closeFirst) iv.isClickable = false
                c.addView(iv)
                c.addView(TextView(this).apply { text = a.label; textSize = 11.5f; maxLines = 1; gravity = Gravity.CENTER; typeface = font
                    ellipsize = TextUtils.TruncateAt.END; setTextColor(Color.WHITE) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = -iv.pad + dp(4); bottomMargin = dp(6) })
                r.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
            }
            repeat(4 - row.size) { r.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
            g.addView(r)
        }
        return g
    }

    private fun searchField(hintText: String, mic: (() -> Unit)? = null, dark: Boolean = false, glassIcon: Boolean = true): Pair<FrameLayout, EditText> {
        val bar = FrameLayout(this)
        val et = EditText(this).apply {
            hint = hintText; textSize = if (dark) 18f else 17f; typeface = font; setSingleLine(true); imeOptions = EditorInfo.IME_ACTION_GO
            setTextColor(Color.WHITE); setHintTextColor(Color.argb(if (dark) 150 else 170, 255, 255, 255))
            background = null; setPadding(if (glassIcon) dp(42) else dp(20), 0, if (mic != null) dp(50) else dp(14), 0); gravity = Gravity.CENTER_VERTICAL
        }
        if (glassIcon) bar.addView(object : View(this) {
            override fun onDraw(c: Canvas) = Ios.magnifier(c, dpf(15f), height / 2f - dpf(8f), dpf(16f), Color.argb(200, 255, 255, 255))
        }, FrameLayout.LayoutParams(-1, -1))
        bar.addView(et, FrameLayout.LayoutParams(-1, -1))
        if (mic != null) bar.addView(GlyphView(this, "mic", Color.argb(200, 255, 255, 255)).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10)); setOnClickListener { mic() }
        }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(16) })
        bar.post { bar.background = Glass.Panel(bar, root, bar.height / 2f, 0, dark) }
        return bar to et
    }

    private fun voiceSearch() {
        closeOverlay(fast = true)
        val tries = listOf(
            Intent(android.speech.RecognizerIntent.ACTION_WEB_SEARCH),
            Intent(Intent.ACTION_VOICE_COMMAND),
            Intent(Intent.ACTION_ASSIST))
        for (i in tries) try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (e: Exception) {}
        Toast.makeText(this, "音声検索を開けませんでした", Toast.LENGTH_SHORT).show()
    }

    private fun suggestions(n: Int): List<App> {
        val all = apps.values.filter { it.shortcutId == null && it.key != SETTINGS_KEY }
        val used = all.filter { prefs.getInt("cnt_${it.key}", 0) > 0 }.sortedByDescending { prefs.getInt("cnt_${it.key}", 0) }
        return (used + (dock + pos.keys).mapNotNull { apps[it] }.filter { it.shortcutId == null && it.key != SETTINGS_KEY } + all).distinct().take(n)
    }

    private fun openSpotlight() {
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.argb(if (isLight) 60 else 90, 0, 0, 0)) }
        // iOS 26：上に黒っぽいガラスの「検索または頼む」、その下に提案
        val barTop = statusH + dp(2)
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), barTop + dp(66), dp(14), dp(90)) }
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(results) }
        fl.addView(sc, FrameLayout.LayoutParams(-1, -1))
        val (bar, field) = searchField("検索または頼む", mic = { voiceSearch() }, dark = true, glassIcon = false)
        fl.addView(bar, FrameLayout.LayoutParams(-1, dp(56), Gravity.TOP).apply { setMargins(dp(12), barTop, dp(12), 0) })
        var sy = 0f
        sc.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> sy = e.rawY
                MotionEvent.ACTION_UP -> if (sc.scrollY == 0 && e.rawY - sy > dp(70)) closeOverlay()
                    else if (abs(e.rawY - sy) < dp(8) && e.y + sc.scrollY > results.height) closeOverlay()
            }
            false
        }
        fun render(q: String) {
            results.removeAllViews()
            if (q.isBlank()) {
                results.addView(card().apply { setPadding(dp(4), dp(14), dp(4), dp(8)); addView(appGrid(suggestions(4))) })
                return
            }
            val ql = q.lowercase()
            val hits = apps.values.filter { it.label.lowercase().contains(ql) }
                .sortedWith(compareBy({ if (it.label.lowercase().startsWith(ql)) 0 else 1 }, { it.label.length }))
            if (hits.isNotEmpty()) {
                val top = hits.first()
                results.addView(sectionTitle("トップヒット"))
                results.addView(card().apply {
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        addView(ImageView(this@MainActivity).apply { setImageBitmap(top.icon) }, LinearLayout.LayoutParams(dp(48), dp(48)))
                        addView(LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
                            addView(TextView(this@MainActivity).apply { text = top.label; textSize = 17f; setTypeface(font, Typeface.BOLD); setTextColor(Color.WHITE) })
                            addView(TextView(this@MainActivity).apply { text = if (top.shortcutId != null) "ブックマーク" else "App"; textSize = 13f; typeface = font; setTextColor(Color.argb(180, 255, 255, 255)) })
                        })
                        setOnClickListener { closeOverlay(fast = true); launch(top.key, null) }
                    })
                })
                if (hits.size > 1) {
                    results.addView(sectionTitle("App"))
                    results.addView(card().apply { addView(appGrid(hits.drop(1).take(8))) })
                }
            }
            results.addView(sectionTitle("Web で検索"))
            results.addView(card().apply {
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4))
                    addView(GlyphView(this@MainActivity, "search", Color.WHITE), LinearLayout.LayoutParams(dp(20), dp(20)))
                    addView(TextView(this@MainActivity).apply { text = q; textSize = 17f; typeface = font; setTextColor(Color.WHITE); setPadding(dp(12), 0, 0, 0) })
                    setOnClickListener { closeOverlay(fast = true); webSearch(q) }
                })
            })
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = render(s?.toString() ?: "")
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        field.setOnEditorActionListener { _, _, _ ->
            val q = field.text.toString().trim()
            val ql = q.lowercase()
            val hit = apps.values.filter { it.label.lowercase().contains(ql) }.minByOrNull { if (it.label.lowercase().startsWith(ql)) 0 else 1 }
            closeOverlay(fast = true)
            if (q.isNotEmpty()) { if (hit != null) launch(hit.key, null) else webSearch(q) }
            true
        }
        render("")
        showOverlay(fl)
        bar.scaleX = 0.92f; bar.alpha = 0f
        bar.animate().scaleX(1f).alpha(1f).setDuration(420).setInterpolator(Spring(0.8f, 7.2f)).start()
        results.translationY = -dpf(24f); results.alpha = 0f
        results.animate().translationY(0f).alpha(1f).setDuration(300).setStartDelay(40).setInterpolator(ease).start()
        showKeyboard(field)
    }

    private fun showKeyboard(et: EditText) {
        et.requestFocus()
        val show = Runnable {
            if (overlay == null) return@Runnable
            et.requestFocus()
            if (Build.VERSION.SDK_INT >= 30) window.insetsController?.show(WindowInsets.Type.ime())
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
        }
        et.postDelayed(show, 120)
        et.postDelayed({ if (imeH == 0) show.run() }, 500)
    }

    private fun webSearch(q: String) {
        try { startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, q).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: Exception) { safeStart(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q)))) }
    }

    // ========================================================
    // 今日（左のページ）
    private fun buildToday(): View {
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipChildren = false }
        val left = (side + (cw - iconPx) / 2).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(left, statusH + dp(10), left, navInset + dp(40)); clipChildren = false }
        sc.addView(col)
        val search = PillView(this).apply { wide = true; label = "検索"; font = this@MainActivity.font; setOnClickListener { openSpotlight() } }
        col.addView(search, LinearLayout.LayoutParams(-1, dp(40)))
        search.post { search.background = Glass.Panel(search, root, dpf(20f), 0) }
        fun box(content: View, w: Int, tap: () -> Unit): View {
            if (content is WidgetView) { content.light = isLight; content.font = font; content.glass = widgetGlass; widgets.add(content) }
            return FrameLayout(this).apply {
                addView(content, FrameLayout.LayoutParams(-1, -1))
                setOnClickListener { tap() }
                if (widgetGlass) post { background = Glass.Panel(this, root, smallW * 0.155f) }
            }.also { it.layoutParams = LinearLayout.LayoutParams(w, smallW) }
        }
        col.addView(box(WeatherWidget(this, true).apply { data = Weather.cur }, mediumW) { openWeatherApp() }.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(20) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        row.addView(box(ClockWidget(this), smallW) { widgetTap("clock") }.apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = widgetGap })
        row.addView(box(BatteryWidget(this).apply { level = batteryLevel; charging = this@MainActivity.charging }, smallW) { widgetTap("battery") })
        col.addView(row, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(20) })
        val sug = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(14), dp(8), dp(6)) }
        sug.addView(TextView(this).apply { text = "Siri からの提案"; textSize = 13f; setTypeface(font, Typeface.BOLD); setTextColor(Color.argb(210, 255, 255, 255)); setPadding(dp(8), 0, 0, dp(8)) })
        sug.addView(appGrid(suggestions(8), closeFirst = false))
        col.addView(sug, LinearLayout.LayoutParams(mediumW, -2).apply { topMargin = dp(20) })
        sug.post { sug.background = Glass.Panel(sug, root, smallW * 0.155f, 0) }
        col.addView(TextView(this).apply {
            text = "編集"; textSize = 15f; gravity = Gravity.CENTER; setTypeface(font, Typeface.BOLD); setTextColor(Color.WHITE)
            setPadding(dp(18), dp(8), dp(18), dp(8)); setOnClickListener { pager.snapTo(firstHome); setEdit(true) }
            post { background = Glass.Panel(this, root, height / 2f, 0) }
        }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(24) })
        return sc
    }

    // ========================================================
    // App ライブラリ
    private fun libraryList() = apps.values.filter { it.key != SETTINGS_KEY && it.shortcutId == null }

    private fun buildLibrary(): View {
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val left = (side + (cw - iconPx) / 2).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(left, statusH + dp(10), left, navInset + dp(40)) }
        sc.addView(col)
        val search = PillView(this).apply { wide = true; label = "App ライブラリ"; font = this@MainActivity.font; setOnClickListener { openLibrarySearch() } }
        col.addView(search, LinearLayout.LayoutParams(-1, dp(40)))
        search.post { search.background = Glass.Panel(search, root, dpf(20f), 0) }
        val list = libraryList()
        val groups = LinkedHashMap<String, List<App>>()
        groups["提案"] = suggestions(4)
        groups["最近追加した項目"] = list.sortedByDescending { it.installed }.take(8)
        list.groupBy { categoryName(it) }.toSortedMap(compareBy { if (it == "ユーティリティ") "￿" else it }).forEach { (k, v) ->
            groups[k] = v.sortedByDescending { prefs.getInt("cnt_${it.key}", 0) }
        }
        groups.keys.toList().chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { i, n ->
                row.addView(libFolder(n, groups[n]!!), LinearLayout.LayoutParams(smallW, -2).apply { if (i == 0) rightMargin = widgetGap })
            }
            col.addView(row, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(20) })
        }
        return sc
    }

    private fun libFolder(name: String, list: List<App>): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val card = FrameLayout(this)
        val g = smallW * 0.09f
        val q = ((smallW - g * 3) / 2).toInt()
        val more = list.size > 4
        for (i in 0 until 4) {
            val x = (g + (i % 2) * (q + g)).toInt(); val y = (g + (i / 2) * (q + g)).toInt()
            if (more && i == 3) {
                val mini = FrameLayout(this).apply { setOnClickListener { openGrid(name, list.map { it.key }, null, null) } }
                val mq = (q - g * 0.5f) / 2
                for (j in 0 until 4) {
                    val a = list.getOrNull(3 + j) ?: continue
                    mini.addView(ImageView(this).apply { setImageBitmap(a.icon) }, FrameLayout.LayoutParams(mq.toInt(), mq.toInt()).apply {
                        leftMargin = ((j % 2) * (mq + g * 0.5f)).toInt(); topMargin = ((j / 2) * (mq + g * 0.5f)).toInt() })
                }
                card.addView(mini, FrameLayout.LayoutParams(q, q).apply { leftMargin = x; topMargin = y })
            } else {
                val a = list.getOrNull(i) ?: continue
                val iv = IconView(this, q).apply { bitmap = a.icon }
                iv.setOnTouchListener(libTouch(a.key, iv))
                card.addView(iv, FrameLayout.LayoutParams(-2, -2).apply { leftMargin = x - iv.pad; topMargin = y - iv.pad })
            }
        }
        box.addView(card, LinearLayout.LayoutParams(smallW, smallW))
        card.post { card.background = Glass.Panel(card, root, smallW * 0.16f, 0) }
        box.addView(TextView(this).apply {
            text = name; textSize = 12.5f; setTextColor(Color.WHITE); typeface = font; gravity = Gravity.CENTER
            setShadowLayer(dpf(3f), 0f, dpf(0.5f), Color.argb(70, 0, 0, 0)); setPadding(0, dp(6), 0, 0)
            setOnClickListener { openGrid(name, list.map { it.key }, null, null) }
        })
        return box
    }

    private fun libTouch(key: String, iv: IconView): View.OnTouchListener {
        var longFired = false; var moved = false; var dx = 0f; var dy = 0f
        val lp = Runnable {
            longFired = true; iv.isPressed = false
            iv.parent?.requestDisallowInterceptTouchEvent(true)
            iv.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); showItemMenu(key, iv, null, fromLibrary = true)
        }
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; longFired = false; moved = false; iv.isPressed = true; iv.postDelayed(lp, 420) }
                MotionEvent.ACTION_MOVE -> {
                    val dist = hypot(e.rawX - dx, e.rawY - dy)
                    if (!longFired && dist > dp(9)) { iv.removeCallbacks(lp); moved = true; iv.isPressed = false }
                    if (longFired && dist > dp(14) && dragKeys.isEmpty() && !onHome(key) && key in apps) dragFromLibrary(key, e)
                }
                MotionEvent.ACTION_UP -> { iv.removeCallbacks(lp); iv.isPressed = false; if (!moved && !longFired) launch(key, null) }
                MotionEvent.ACTION_CANCEL -> { iv.removeCallbacks(lp); iv.isPressed = false }
            }
            true
        }
    }

    // App ライブラリから掴んでホームへ：いちばん後ろのホームのページへ移って、そのまま置ける
    private fun dragFromLibrary(key: String, e: MotionEvent) {
        startDrag(key, e)
        main.post {
            closeOverlay(fast = true)
            hidden.remove(key)
            editMode = true
            snapshotBase(recapture = true)
            buildAll(full = false)
            pager.snapTo(firstHome + maxOf(0, maxPage(pos)))
            main.postDelayed({ hideDragged() }, 400)
        }
    }

    private fun kanaIndex(label: String): String {
        var c = label.trim().firstOrNull() ?: return "#"
        if (c in 'ァ'..'ヶ') c -= 0x60
        if (c in 'ａ'..'ｚ' || c in 'Ａ'..'Ｚ') c = (c.code - 0xFEE0).toChar()
        if (c.code < 128 && c.isLetter()) return c.uppercaseChar().toString()
        val rows = listOf("あ" to 'お', "か" to 'ご', "さ" to 'ぞ', "た" to 'ど', "な" to 'の', "は" to 'ぽ', "ま" to 'も', "や" to 'よ', "ら" to 'ろ', "わ" to 'ん')
        if (c in 'ぁ'..'ん') for ((h, end) in rows) if (c <= end) return h
        return "#"
    }

    private fun openLibrarySearch() {
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.argb(if (isLight) 70 else 100, 0, 0, 0)) }
        // 上：ガラスの検索欄＋「キャンセル」（iOS 26）
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val (bar, field) = searchField("App ライブラリ")
        top.addView(bar, LinearLayout.LayoutParams(0, dp(48), 1f))
        top.addView(TextView(this).apply {
            text = "キャンセル"; textSize = 17f; typeface = font; setTextColor(Color.WHITE); setPadding(dp(14), dp(8), dp(4), dp(8))
            setOnClickListener { closeOverlay() }
        })
        fl.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(16), statusH + dp(14), dp(16), 0) })
        // 一覧：区切り線だけの平らなリスト
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(6), dp(34), navInset + dp(30)) }
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(listCol) }
        fl.addView(sc, FrameLayout.LayoutParams(-1, -1).apply { topMargin = statusH + dp(76) })
        // 右の索引（A ● D ● F …）
        val index = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        fl.addView(index, FrameLayout.LayoutParams(dp(22), -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(6); topMargin = statusH / 2 })
        val coll = Collator.getInstance(Locale.JAPANESE)
        val all = libraryList().sortedWith { a, b -> coll.compare(a.label, b.label) }
        val anchors = LinkedHashMap<String, View>()
        fun order(h: String) = when { h == "#" -> "3"; h[0] in 'A'..'Z' -> "1$h"; else -> "2$h" }
        fun render(q: String) {
            listCol.removeAllViews(); anchors.clear(); index.removeAllViews()
            val ql = q.lowercase()
            val hits = if (q.isBlank()) all else all.filter { it.label.lowercase().contains(ql) }
            val sorted = hits.groupBy { kanaIndex(it.label) }.toSortedMap(compareBy { order(it) })
            var first = true
            for ((h, list) in sorted) for (a in list) {
                if (!first) listCol.addView(hairline(Color.argb(55, 255, 255, 255)), LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)).apply { leftMargin = dp(68) })
                first = false
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(9), 0, dp(9))
                    addView(ImageView(this@MainActivity).apply { setImageBitmap(a.icon) }, LinearLayout.LayoutParams(dp(54), dp(54)))
                    addView(TextView(this@MainActivity).apply { text = a.label; textSize = 18f; typeface = font; setTextColor(Color.WHITE); setPadding(dp(14), 0, 0, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                    setOnClickListener { closeOverlay(fast = true); launch(a.key, null) }
                }
                if (h !in anchors) anchors[h] = row
                listCol.addView(row)
            }
            if (q.isNotBlank()) return
            anchors.keys.forEachIndexed { i, h ->
                if (i > 0) index.addView(View(this).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(200, 255, 255, 255)) }
                }, LinearLayout.LayoutParams(dp(5), dp(5)).apply { topMargin = dp(4); bottomMargin = dp(4) })
                index.addView(TextView(this).apply {
                    text = h; tag = h; textSize = 11f; setTypeface(font, Typeface.BOLD); setTextColor(Color.WHITE); gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(-1, -2))
            }
        }
        var lastH: String? = null
        index.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) {
                index.parent?.requestDisallowInterceptTouchEvent(true)
                var hit: String? = null; var best = Float.MAX_VALUE
                for (i in 0 until index.childCount) {
                    val c = index.getChildAt(i); val h = c.tag as? String ?: continue
                    val d = abs(c.top + c.height / 2f - e.y)
                    if (d < best) { best = d; hit = h }
                }
                if (hit != null && hit != lastH) {
                    lastH = hit
                    anchors[hit]?.let { sc.scrollTo(0, it.top) }
                    index.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            } else lastH = null
            true
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = render(s?.toString() ?: "")
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        render("")
        showOverlay(fl)
        sc.alpha = 0f; sc.translationY = dpf(24f)
        sc.animate().alpha(1f).translationY(0f).setDuration(300).setInterpolator(ease).start()
        showKeyboard(field)
    }

    // ========================================================
    // カレンダーの予定（許可したとき）
    private fun loadEvents() {
        if (!calEvents || checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            cachedEvents = null; widgets.filterIsInstance<CalendarWidget>().forEach { it.events = null }; return
        }
        thread {
            val out = mutableListOf<CalendarWidget.Ev>()
            try {
                val now = System.currentTimeMillis()
                val end = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59) }.timeInMillis
                val start = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis
                val b = CalendarContract.Instances.CONTENT_URI.buildUpon()
                ContentUris.appendId(b, start); ContentUris.appendId(b, end)
                contentResolver.query(b.build(), arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.DISPLAY_COLOR),
                    null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
                    while (c.moveToNext()) {
                        val e = c.getLong(2); if (e < now) continue
                        val allDay = c.getInt(3) == 1
                        val bg = Calendar.getInstance().apply { timeInMillis = c.getLong(1) }
                        val en = Calendar.getInstance().apply { timeInMillis = e }
                        val time = if (allDay) "終日" else "%d:%02d〜%d:%02d".format(bg.get(Calendar.HOUR_OF_DAY), bg.get(Calendar.MINUTE), en.get(Calendar.HOUR_OF_DAY), en.get(Calendar.MINUTE))
                        out.add(CalendarWidget.Ev(c.getString(0) ?: "（タイトルなし）", time, c.getInt(4) or 0xFF000000.toInt()))
                    }
                }
            } catch (e: Exception) {}
            main.post { cachedEvents = out; widgets.filterIsInstance<CalendarWidget>().forEach { it.events = out } }
        }
    }
}
