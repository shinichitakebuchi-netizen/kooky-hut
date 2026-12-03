package com.kooky.launcher

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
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
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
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
import kotlin.math.hypot

// ===== Hut：iPhone のホーム画面のようなランチャー =====
// ホームの並び（order）には アプリ・フォルダ（f:）・ショートカット（s:）・ウィジェット（w:種類:大きさ:番号）が入る。
// ページは、4列×6段のマスに先頭から詰めて作る（ウィジェットは 2×2 か 4×2）
class MainActivity : Activity() {

    // ---------- データ ----------
    data class App(val key: String, val label: String, val pkg: String, val comp: ComponentName?,
                   val icon: Bitmap, val category: Int, val installed: Long, val shortcutId: String? = null)
    class Folder(var name: String, val items: MutableList<String>)
    data class Place(val key: String, val row: Int, val col: Int, val w: Int, val h: Int)
    private class MItem(val label: String, val glyph: String? = null, val red: Boolean = false,
                        val bmp: Bitmap? = null, val act: () -> Unit)

    private val SETTINGS_KEY = "hut:settings"
    private val prefs by lazy { getSharedPreferences("hut", MODE_PRIVATE) }
    private val la by lazy { getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps }
    private val me: UserHandle by lazy { Process.myUserHandle() }
    private val main = Handler(Looper.getMainLooper())

    private val apps = LinkedHashMap<String, App>()
    private val order = mutableListOf<String>()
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

    // ---------- 寸法（iPhone の比率に合わせる） ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float) = v * resources.displayMetrics.density
    private val screenW by lazy { resources.displayMetrics.widthPixels }
    private val iconPx by lazy { (screenW * 0.153f).toInt() }
    private val cw by lazy { (screenW + iconPx) / 5f }
    private val side by lazy { (screenW - cw * 4) / 2f }
    private val iconPad by lazy { (iconPx * 0.15f).toInt() }
    private val statusH by lazy { resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(28) } }
    private var navInset = 0
    private var imeH = 0
    private val dockH by lazy { iconPx + dp(30) }
    private val pillH by lazy { dp(32) }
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
    private lateinit var editBtn: TextView
    private lateinit var doneBtn: TextView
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
        dockView = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        home.addView(dockView)
        pill = PillView(this).apply { font = this@MainActivity.font; setOnClickListener { if (!editMode) openSpotlight() } }
        home.addView(pill)
        editBtn = glassButton("編集") { showEditMenu() }
        doneBtn = glassButton("完了") { setEdit(false) }
        home.addView(editBtn); home.addView(doneBtn)
        statusBar = StatusBarView(this).apply { font = this@MainActivity.font }
        root.addView(statusBar)
        setContentView(root)
        setupWindow()
        layoutChrome()

        pager.onPageChanged = { pill.showDots(it - firstHome, homePages) }
        pager.onScrollFraction = { updateChrome(it) }
        pager.onPullDown = { if (!editMode && overlay == null && pager.current in firstHome..homePages) openSpotlight() }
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
        NotificationService.onChange = { runOnUiThread { if (showBadges && overlay == null && !root.dragging && !editMode) buildAll() } }
        la.registerCallback(appsCallback, main)
        loadApps()
        Weather.load(this) { updateWeather() }
        loadEvents()
    }

    private fun loadSettings() {
        showLabels = prefs.getBoolean("labels", true)
        showBadges = prefs.getBoolean("badges", true)
        iosBar = prefs.getBoolean("ios_bar", true)
        widgetGlass = prefs.getBoolean("widget_glass", false)
        calEvents = prefs.getBoolean("cal_events", false)
        isLight = ThemeClock.isLight(this, prefs.getInt("theme", 2))
    }

    // 設定を変えたら rev が増える（設定アプリから戻ったときに反映）
    private fun bump() = prefs.edit().putInt("rev", prefs.getInt("rev", 0) + 1).apply().also { seenRev = prefs.getInt("rev", 0) }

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

    private fun layoutChrome() {
        val m = (side * 0.45f).toInt()
        dockView.layoutParams = FrameLayout.LayoutParams(-1, dockH, Gravity.BOTTOM).apply {
            leftMargin = m; rightMargin = m; bottomMargin = navInset + dp(6)
        }
        dockView.setPadding(side.toInt() - m, 0, side.toInt() - m, 0)
        pill.layoutParams = FrameLayout.LayoutParams(dp(96), pillH, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = navInset + dp(6) + dockH + dp(12)
        }
        val bm = (side + (cw - iconPx) / 2 - dp(4)).toInt()
        val bt = ((statusH - BTN_H()) / 2).coerceAtLeast(dp(4)) + dp(2)
        editBtn.layoutParams = FrameLayout.LayoutParams(-2, BTN_H(), Gravity.TOP or Gravity.START).apply { topMargin = bt; leftMargin = bm }
        doneBtn.layoutParams = FrameLayout.LayoutParams(-2, BTN_H(), Gravity.TOP or Gravity.END).apply { topMargin = bt; rightMargin = bm }
        statusBar.layoutParams = FrameLayout.LayoutParams(-1, statusH, Gravity.TOP)
        dockView.post { dockView.background = Glass.Panel(dockView, root, dockH * 0.42f) }
        pill.post { pill.background = Glass.Panel(pill, root, pillH / 2f) }
    }

    private fun BTN_H() = dp(32)

    // 編集・完了：すりガラスのカプセル（高さが決まる前でも丸くなるよう、半径は固定）
    private fun glassButton(t: String, act: () -> Unit) = TextView(this).apply {
        text = t; textSize = 15f; gravity = Gravity.CENTER; setTypeface(font, Typeface.BOLD)
        setPadding(dp(18), 0, dp(18), 0); visibility = View.GONE
        setOnClickListener { act() }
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
        // 設定アプリで何か変わっていたら反映
        val rev = prefs.getInt("rev", 0)
        if (rev != seenRev) {
            seenRev = rev
            loadSettings(); setupWindow()
            if (prefs.getBoolean("relayout", false)) { prefs.edit().remove("relayout").apply(); if (apps.isNotEmpty()) restoreLayout() }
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
    private fun loadApps() {
        thread {
            val list = try { la.getActivityList(null, me) } catch (e: Exception) { emptyList<LauncherActivityInfo>() }
            val map = LinkedHashMap<String, App>()
            for (info in list) {
                if (info.componentName.packageName == packageName) continue
                val key = info.componentName.flattenToShortString()
                val bmp = try { Ios.appIcon(info.getIcon(0), iconPx) } catch (e: Exception) { Ios.appIcon(null, iconPx) }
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
                        map[key] = App(key, si.shortLabel?.toString() ?: "", si.`package`, si.activity, Ios.appIcon(dr, iconPx), -1, 0L, si.id)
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
    private fun isWidget(k: String) = k.startsWith("w:")
    private fun wType(k: String) = k.split(":").getOrElse(1) { "" }
    private fun wSize(k: String) = k.split(":").getOrElse(2) { "s" }
    private val WIDGET_TYPES = listOf("weather", "calendar", "clock", "battery", "siri")
    private fun valid(k: String) = when {
        isFolder(k) -> folders[k]?.items?.isNotEmpty() == true
        isWidget(k) -> wType(k) in WIDGET_TYPES
        else -> k in apps
    }

    private fun restoreLayout() {
        val first = !prefs.contains("order")
        order.clear(); dock.clear(); hidden.clear(); folders.clear()
        prefs.getString("folders", "")!!.split("\n").filter { it.startsWith("f:") }.forEach { fk ->
            val items = prefs.getString("fitems_$fk", "")!!.split("\n").filter { it in apps }.toMutableList()
            folders[fk] = Folder(prefs.getString("fname_$fk", "フォルダ")!!, items)
        }
        prefs.getString("order", "")!!.split("\n").filter { it.isNotEmpty() }.forEach { order.add(it) }
        prefs.getString("dock", "")!!.split("\n").filter { it in apps }.forEach { dock.add(it) }
        prefs.getString("hidden", "")!!.split("\n").filter { it in apps }.forEach { hidden.add(it) }
        for (fk in folders.keys.toList()) dissolveIfNeeded(fk)
        // 前の版からの引き継ぎ・初めて：1ページ目の上に 天気とカレンダー
        if (first || !prefs.getBoolean("v3", false)) {
            if (prefs.getBoolean("home_widgets", true) && order.none { isWidget(it) }) {
                order.add(0, "w:calendar:s:2"); order.add(0, "w:weather:s:1")
            }
            prefs.edit().putBoolean("v3", true).apply()
        }
        order.retainAll { valid(it) }
        if (first) for (k in defaultDock()) if (k in apps && k !in dock && dock.size < 4) dock.add(k)
        val inFolders = folders.values.flatMap { it.items }.toSet()
        val placed = order.toSet() + dock + inFolders + hidden
        val rest = apps.keys.filter { it !in placed }
            .sortedBy { if (it == SETTINGS_KEY) "￿" else apps[it]!!.label.lowercase() }
        order.addAll(rest)
        saveLayout()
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
        e.putString("order", order.joinToString("\n")).putString("dock", dock.joinToString("\n"))
            .putString("hidden", hidden.joinToString("\n")).putString("folders", folders.keys.joinToString("\n"))
        for ((k, f) in folders) e.putString("fname_$k", f.name).putString("fitems_$k", f.items.joinToString("\n"))
        e.apply()
    }

    private fun homeItems() = order.filter { valid(it) && it !in hidden }
    private fun onHome(k: String) = k in order || k in dock || folders.values.any { k in it.items }

    // ---------- ページ割り：4列×6段に先頭から詰める ----------
    private fun sizeOf(k: String): Pair<Int, Int> = if (!isWidget(k)) 1 to 1 else when (wSize(k)) { "m" -> 4 to 2; else -> 2 to 2 }

    private fun computePages(items: List<String>): List<List<Place>> {
        val out = mutableListOf<List<Place>>()
        var grid = Array(6) { BooleanArray(4) }
        var cur = mutableListOf<Place>()
        fun free(w: Int, h: Int): Pair<Int, Int>? {
            for (r in 0..6 - h) for (c in 0..4 - w) {
                var ok = true
                for (i in r until r + h) for (j in c until c + w) if (grid[i][j]) ok = false
                if (ok) return r to c
            }
            return null
        }
        for (k in items) {
            val (w, h) = sizeOf(k)
            var pos = free(w, h)
            if (pos == null) { out.add(cur); cur = mutableListOf(); grid = Array(6) { BooleanArray(4) }; pos = free(w, h) ?: continue }
            for (i in pos.first until pos.first + h) for (j in pos.second until pos.second + w) grid[i][j] = true
            cur.add(Place(k, pos.first, pos.second, w, h))
        }
        out.add(cur)
        return out
    }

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
            b.setTextColor(inkC)
            b.background = Glass.Panel(b, root, BTN_H() / 2f, 3)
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

    // ========================================================
    // ぼかし（Android 12 以降）：ホーム全体を1枚でぼかす
    private var blurAmt = 0f
    private var blurAnim: ValueAnimator? = null
    private fun setBlur(on: Boolean) {
        if (Build.VERSION.SDK_INT < 31) return
        blurAnim?.cancel()
        blurAnim = ValueAnimator.ofFloat(blurAmt, if (on) dpf(24f) else 0f).apply {
            duration = if (on) 240 else 200
            addUpdateListener {
                blurAmt = it.animatedValue as Float
                home.setRenderEffect(if (blurAmt < 0.5f) null else RenderEffect.createBlurEffect(blurAmt, blurAmt, Shader.TileMode.CLAMP))
            }
            start()
        }
    }

    // ========================================================
    // ページを作る
    private fun cancelJiggles() { jiggles.forEach { it.cancel() }; jiggles.clear() }

    private fun buildAll() {
        if (root.width == 0 || apps.isEmpty()) return
        val oldHome = homePages
        val keep = if (!firstBuildDone) firstHome else pager.current
        cancelJiggles()
        pager.removeAllViews()
        widgets.clear()
        pages = computePages(homeItems())
        homePages = pages.size + if (editMode && pages.last().isNotEmpty()) 1 else 0
        pager.addView(buildToday())
        for (p in 0 until homePages) pager.addView(buildHomePage(pages.getOrElse(p) { emptyList() }))
        pager.addView(buildLibrary())
        buildDock()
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

    private fun gridTop() = statusH + dp(6)
    private fun pillTopY() = root.height - (navInset + dp(6) + dockH + dp(12) + pillH)
    private fun cellH() = (pillTopY() - dp(6) - gridTop()) / 6f
    private fun dockTopY() = root.height - (navInset + dp(6) + dockH)

    private fun buildHomePage(places: List<Place>): View {
        val page = FrameLayout(this).apply { clipChildren = false }
        page.setOnLongClickListener { if (!editMode) { page.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); setEdit(true) }; true }
        page.setOnClickListener { if (editMode) setEdit(false) }
        val ch = cellH(); val top = gridTop()
        for (pl in places) {
            if (isWidget(pl.key)) {
                val w = if (pl.w == 4) mediumW else smallW
                page.addView(widgetBox(pl.key), FrameLayout.LayoutParams(w, smallW).apply {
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
    private fun widgetName(type: String) = when (type) {
        "weather" -> "天気"; "calendar" -> "カレンダー"; "clock" -> "時計"; "battery" -> "バッテリー"; else -> "Siri からの提案"
    }
    private fun widgetDesc(type: String) = when (type) {
        "weather" -> "現在地の天気と、この先の予報を表示します。"
        "calendar" -> "日付と、今日これからの予定を表示します。"
        "clock" -> "時刻を表示します。中サイズは世界の4都市の時刻です。"
        "battery" -> "このスマホのバッテリー残量を表示します。"
        else -> "よく使うAppをすぐに開けます。"
    }
    private fun widgetSizes(type: String) = when (type) { "siri" -> listOf("m"); else -> listOf("s", "m") }

    // 中身（板の上に描くもの）
    private fun widgetContent(type: String, size: String): View = when (type) {
        "weather" -> WeatherWidget(this, size == "m").apply { data = Weather.cur }
        "calendar" -> CalendarWidget(this, size == "m").apply { events = cachedEvents }
        "clock" -> if (size == "m") WorldClockWidget(this) else ClockWidget(this)
        "battery" -> BatteryWidget(this, size == "m").apply { level = batteryLevel; charging = this@MainActivity.charging }
        else -> suggestionsView(4)
    }

    private fun widgetTap(type: String) {
        when (type) {
            "weather" -> openWeatherApp()
            "calendar" -> safeStart(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR))
            "clock" -> safeStart(Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS))
            "battery" -> safeStart(Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
        }
    }

    // Siri からの提案（アイコンが並ぶ、すりガラスの板）
    private fun suggestionsView(n: Int): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(8), dp(6), dp(4)) }
        box.addView(appGrid(suggestions(n), closeFirst = false))
        return box
    }

    private fun widgetBox(key: String): View {
        val type = wType(key); val size = wSize(key)
        val content = widgetContent(type, size)
        val glass = widgetGlass || type == "siri"
        if (content is WidgetView) { content.light = isLight; content.font = font; content.glass = glass; widgets.add(content) }
        val box = FrameLayout(this).apply { tag = key; clipChildren = false }
        val inner = FrameLayout(this)
        inner.addView(content, FrameLayout.LayoutParams(-1, -1))
        box.addView(inner, FrameLayout.LayoutParams(-1, -1))
        if (glass) inner.post { inner.background = Glass.Panel(inner, root, smallW * 0.14f) }
        if (editMode) {
            jiggle(inner)
            box.addView(minusBadge { askRemoveWidget(key) }, FrameLayout.LayoutParams(dp(24), dp(24)).apply { leftMargin = -dp(8); topMargin = -dp(8) })
            val t = editTouch(key, null)
            box.setOnTouchListener(t)
            if (content !is WidgetView) content.setOnTouchListener(t)
        } else {
            box.setOnClickListener { widgetTap(type) }
            box.setOnLongClickListener { box.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); showWidgetMenu(key, inner); true }
        }
        return box
    }

    private fun askRemoveWidget(key: String) {
        iosAlert("“${widgetName(wType(key))}”ウィジェットを削除しますか？", "このウィジェットを削除しても、データは削除されません。",
            listOf(Triple("削除", 2) { order.remove(key); saveLayout(); buildAll() }, Triple("キャンセル", 1) {}))
    }

    private fun showWidgetMenu(key: String, anchor: View) {
        val type = wType(key); val size = wSize(key)
        val items = mutableListOf<MItem>()
        for (s in widgetSizes(type)) if (s != size) items.add(MItem(if (s == "m") "中サイズにする" else "小サイズにする", "grid") {
            val i = order.indexOf(key); if (i >= 0) { order[i] = "w:$type:$s:${key.split(":").getOrElse(3) { "0" }}"; saveLayout(); buildAll() }
        })
        items.add(MItem("ホーム画面を編集", "grid") { setEdit(true) })
        items.add(MItem("ウィジェットを削除", "minus", red = true) { askRemoveWidget(key) })
        showMenu(anchor, null, listOf(items))
    }

    private fun addWidget(type: String, size: String) {
        val k = "w:$type:$size:${System.currentTimeMillis()}"
        val p = (pager.current - firstHome).coerceIn(0, pages.size - 1)
        val first = pages.getOrNull(p)?.firstOrNull()?.key
        if (first != null && first in order) order.add(order.indexOf(first), k) else order.add(k)
        saveLayout()
        if (!editMode) editMode = true
        buildAll()
        pager.snapTo(firstHome + p, false)
    }

    // ウィジェットを追加（下から出てくるシート。見本をタップで追加）
    private fun openWidgetGallery() {
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.argb(60, 0, 0, 0)); setOnClickListener { closeOverlay() } }
        val sheetH = (root.height * 0.86f).toInt()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true; clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(dpf(34f), dpf(34f), dpf(34f), dpf(34f), 0f, 0f, 0f, 0f)
                setColor(if (isLight) Color.parseColor("#F2F2F7") else Color.parseColor("#1C1C1E"))
            }
        }
        // つまみ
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
        for (type in WIDGET_TYPES) {
            col.addView(TextView(this).apply { text = widgetName(type); textSize = 22f; setTypeface(font, Typeface.BOLD); setTextColor(inkC); setPadding(dp(20), dp(18), dp(20), dp(2)) })
            col.addView(TextView(this).apply { text = widgetDesc(type); textSize = 14f; typeface = font; setTextColor(sub); setPadding(dp(20), 0, dp(20), dp(10)) })
            val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false; setPadding(dp(20), dp(4), dp(20), dp(8)) }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
            for (size in widgetSizes(type)) {
                val w = if (size == "m") mediumW else smallW
                val item = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                val prev = FrameLayout(this).apply { elevation = dpf(3f) }
                val content = widgetContent(type, size)
                if (content is WidgetView) { content.light = isLight; content.font = font; content.glass = false; widgets.add(content) }
                else prev.background = GradientDrawable().apply { cornerRadius = smallW * 0.14f; setColor(if (isLight) Color.parseColor("#8E8E93") else Color.parseColor("#3A3A3C")) }
                prev.addView(content, FrameLayout.LayoutParams(-1, -1))
                // 見本はさわれない（タップで追加）
                prev.addView(View(this).apply { setOnClickListener { closeOverlay(fast = true); addWidget(type, size) } }, FrameLayout.LayoutParams(-1, -1))
                item.addView(prev, LinearLayout.LayoutParams(w, smallW))
                item.addView(TextView(this).apply { text = if (size == "m") "中" else "小"; textSize = 13f; typeface = font; setTextColor(sub); setPadding(0, dp(8), 0, 0) })
                row.addView(item, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(18) })
            }
            hs.addView(row)
            col.addView(hs)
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
                leftMargin = ((cw - ivSize) / 2 + iconPad - dp(9)).toInt(); topMargin = topOff + iconPad - dp(9)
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
                listOf(Triple("フォルダを削除", 2) { val f = folders.remove(key); order.remove(key); dock.remove(key); f?.items?.forEach { hidden.add(it) }; saveLayout(); buildAll() },
                    Triple("キャンセル", 1) {}))
            key == SETTINGS_KEY -> iosAlert("“ホーム設定”を取り除きますか？", "App ライブラリからいつでも開けます。",
                listOf(Triple("ホーム画面から取り除く", 0) { removeFromHome(key) }, Triple("キャンセル", 1) {}))
            apps[key]?.shortcutId != null -> iosAlert("“${labelOf(key)}”を削除しますか？", null,
                listOf(Triple("削除", 2) { unpin(key) }, Triple("キャンセル", 1) {}))
            else -> iosAlert("“${labelOf(key)}”を削除しますか？", "Appを削除すると、そのデータも削除されます。ホーム画面から取り除くと、AppはApp ライブラリに残ります。",
                listOf(Triple("Appを削除", 2) { apps[key]?.let { safeStart(Intent(Intent.ACTION_DELETE, Uri.parse("package:${it.pkg}"))) } },
                    Triple("ホーム画面から取り除く", 0) { removeFromHome(key) },
                    Triple("キャンセル", 1) {}))
        }
    }

    private fun removeFromHome(key: String) {
        order.remove(key); dock.remove(key)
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
        order.remove(key); dock.remove(key); apps.remove(key); saveLayout(); buildAll()
    }

    private fun dissolveIfNeeded(fk: String) {
        val f = folders[fk] ?: return
        if (f.items.size > 1) return
        val i = order.indexOf(fk)
        if (i >= 0) { order.removeAt(i); f.items.firstOrNull()?.let { order.add(i, it) } }
        else { val j = dock.indexOf(fk); if (j >= 0) { dock.removeAt(j); f.items.firstOrNull()?.let { dock.add(j, it) } } }
        folders.remove(fk)
    }

    // ========================================================
    // ふつうのときのアイコン：タップで開く／長押しでメニュー／長押ししたまま動かすと編集に入ってドラッグ
    private fun iconTouch(key: String, iv: IconView, inFolder: String?): View.OnTouchListener {
        var dx = 0f; var dy = 0f
        var longFired = false; var moved = false
        val slop = dp(9)
        val lp = Runnable {
            longFired = true; iv.isPressed = false
            iv.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showItemMenu(key, iv, inFolder)
        }
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; longFired = false; moved = false; iv.isPressed = true; iv.postDelayed(lp, 420) }
                MotionEvent.ACTION_MOVE -> {
                    val dist = hypot(e.rawX - dx, e.rawY - dy)
                    if (!longFired && dist > slop) { iv.removeCallbacks(lp); moved = true; iv.isPressed = false }
                    if (longFired && dist > dp(14) && dragKey == null) dragFromMenu(key, inFolder, e)
                }
                MotionEvent.ACTION_UP -> { iv.removeCallbacks(lp); iv.isPressed = false; if (!moved && !longFired) launch(key, iv) }
                MotionEvent.ACTION_CANCEL -> { iv.removeCallbacks(lp); iv.isPressed = false }
            }
            true
        }
    }

    private fun dragFromMenu(key: String, inFolder: String?, e: MotionEvent) {
        startDrag(key, e.rawX, e.rawY)
        main.post {
            closeOverlay(fast = true)
            if (inFolder != null) {
                val f = folders[inFolder]
                if (f != null && f.items.remove(key)) {
                    val i = order.indexOf(inFolder)
                    order.add(if (i >= 0) i + 1 else order.size, key)
                    dissolveIfNeeded(inFolder)
                }
            }
            editMode = true
            rebuildKeepingDrag()
        }
    }

    private fun editTouch(key: String, iv: IconView?): View.OnTouchListener {
        var dx = 0f; var dy = 0f; var started = false
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; started = false; pager.locked = true }
                MotionEvent.ACTION_MOVE -> if (!started && hypot(e.rawX - dx, e.rawY - dy) > dp(6)) { started = true; startDrag(key, e.rawX, e.rawY) }
                MotionEvent.ACTION_UP -> { if (dragKey == null) pager.locked = false; if (!started && isFolder(key) && iv != null) openFolder(key, iv) }
                MotionEvent.ACTION_CANCEL -> if (dragKey == null) pager.locked = false
            }
            true
        }
    }

    // ========================================================
    // 編集モード
    private fun setEdit(on: Boolean) {
        if (editMode == on) return
        editMode = on
        if (!on) saveLayout()
        buildAll()
    }

    // 「編集」ボタン：iPhone と同じメニュー
    private fun showEditMenu() {
        showMenu(editBtn, null, listOf(listOf(
            MItem("ウィジェットを追加", "plus") { openWidgetGallery() },
            MItem("カスタマイズ", "sun") { openCustomize() }),
            listOf(MItem("ホーム設定", "gear") { launch(SETTINGS_KEY, null) })), liftAnchor = false)
    }

    // カスタマイズ：下に出るすりガラスの板。変えるとすぐホームに反映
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

    // ---------- ドラッグ ----------
    private var dragKey: String? = null
    private var dragView: View? = null
    private var dragHalfW = 0f; private var dragHalfH = 0f
    private var edgeSince = 0L
    private var lastFlip = 0L
    private var mergeKey: String? = null
    private var mergeSince = 0L
    private var pendingSpot: String? = null
    private val applyPending = Runnable { pendingSpot?.let { applySpot(it) } }

    private fun rootXY(rx: Float, ry: Float): Pair<Float, Float> {
        val b = IntArray(2); root.getLocationOnScreen(b)
        return (rx - b[0]) to (ry - b[1])
    }

    private fun startDrag(key: String, rx: Float, ry: Float) {
        if (dragKey != null) return
        dragKey = key
        pager.locked = true
        root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val dv: View
        if (isWidget(key)) {
            val cell = visibleCells().firstOrNull { it.tag == key }
            val src = (cell as? ViewGroup)?.getChildAt(0) ?: cell
            val bw = maxOf(1, src?.width ?: smallW); val bh = maxOf(1, src?.height ?: smallW)
            val snap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            src?.draw(Canvas(snap))
            dv = ImageView(this).apply { setImageBitmap(snap); scaleX = 1.05f; scaleY = 1.05f; elevation = dpf(14f) }
            root.addView(dv, FrameLayout.LayoutParams(bw, bh))
            dragHalfW = bw / 2f; dragHalfH = bh / 2f
        } else {
            dv = newIcon(key).apply { badge = 0; scaleX = 1.12f; scaleY = 1.12f; elevation = dpf(14f); alpha = 0.96f }
            root.addView(dv, FrameLayout.LayoutParams(-2, -2))
            dragHalfW = (iconPx + iconPad * 2) / 2f; dragHalfH = dragHalfW
        }
        dragView = dv
        val (x, y) = rootXY(rx, ry)
        dv.x = x - dragHalfW; dv.y = y - dragHalfH
        hideDragged()
        root.dragHandler = { ev -> onDragEvent(ev) }
    }

    private fun hideDragged() {
        val k = dragKey ?: return
        for (c in visibleCells()) if (c.tag == k) c.visibility = View.INVISIBLE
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

    private fun onDragEvent(e: MotionEvent): Boolean {
        val key = dragKey ?: return false
        val (x, y) = rootXY(e.rawX, e.rawY)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                dragView?.x = x - dragHalfW; dragView?.y = y - dragHalfH
                val edge = x < dp(22) || x > root.width - dp(22)
                val now = System.currentTimeMillis()
                if (edge && now - lastFlip > 800) {
                    if (edgeSince == 0L) edgeSince = now
                    else if (now - edgeSince > 450) {
                        val np = pager.current + if (x < dp(22)) -1 else 1
                        if (np in firstHome..homePages) { pager.snapTo(np); main.postDelayed({ hideDragged() }, 400) }
                        edgeSince = 0L; lastFlip = now
                    }
                } else if (!edge) edgeSince = 0L
                // ウィジェットは左上の角あたりで場所を決める
                if (isWidget(key)) track(key, x - dragHalfW + cw / 2, y - dragHalfH + cellH() / 2) else track(key, x, y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drop(key)
        }
        return true
    }

    // 指の下を調べる：ドック／アイコンの真ん中（フォルダにする）／マス（並べ替え）
    private fun track(key: String, x: Float, y: Float) {
        var spot: String? = null
        var merge: String? = null
        if (y > dockTopY() - dp(4) && !isWidget(key)) {
            if (!isFolder(key)) spot = "d:" + ((x - dockView.left - dockView.paddingLeft) / cw).toInt().coerceIn(0, 3)
        } else {
            val p = pager.current - firstHome
            if (p in 0 until homePages && y > gridTop()) {
                val ch = cellH()
                val col = ((x - side) / cw).toInt().coerceIn(0, 3)
                val row = ((y - gridTop()) / ch).toInt().coerceIn(0, 5)
                val places = pages.getOrElse(p) { emptyList() }
                val cover = places.firstOrNull { row in it.row until it.row + it.h && col in it.col until it.col + it.w }
                if (cover != null && cover.key != key) {
                    val cx = side + cover.col * cw + cw / 2
                    val cy = gridTop() + cover.row * ch + iconPad + iconPx / 2f
                    if (!isWidget(cover.key) && !isWidget(key) && !isFolder(key) &&
                        abs(x - cx) < iconPx * 0.32f && abs(y - cy) < iconPx * 0.32f) merge = cover.key
                    else spot = "k:${cover.key}"
                } else if (cover == null) {
                    val idx = row * 4 + col
                    val after = places.firstOrNull { it.key != key && it.row * 4 + it.col > idx }
                    spot = if (after != null) "k:${after.key}" else "e:$p"
                }
            }
        }
        if (merge != mergeKey) {
            mergeKey?.let { k -> findIcon(k)?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(150)?.start() }
            mergeKey = merge; mergeSince = System.currentTimeMillis()
            merge?.let { k -> findIcon(k)?.animate()?.scaleX(1.18f)?.scaleY(1.18f)?.setDuration(180)?.start() }
        }
        if (spot != pendingSpot) {
            pendingSpot = spot
            main.removeCallbacks(applyPending)
            if (spot != null) main.postDelayed(applyPending, 160)
        }
    }

    // 並べ替えを実行（変わらないときは何もしない）
    private fun applySpot(spot: String) {
        val key = dragKey ?: return
        val newOrder = order.toMutableList(); val newDock = dock.toMutableList()
        val kind = spot.substringBefore(":"); val arg = spot.substringAfter(":")
        when (kind) {
            "d" -> {
                val slot = arg.toInt()
                if (key in newDock) { val cur = newDock.indexOf(key); newDock.removeAt(cur); newDock.add(slot.coerceAtMost(newDock.size), key) }
                else { if (newDock.size >= 4) return; newOrder.remove(key); newDock.add(slot.coerceAtMost(newDock.size), key) }
            }
            "k" -> {
                if (arg == key || arg !in newOrder) return
                newOrder.remove(key); newDock.remove(key)
                newOrder.add(newOrder.indexOf(arg), key)
            }
            "e" -> {
                val p = arg.toInt()
                val last = pages.getOrElse(p) { emptyList() }.lastOrNull { it.key != key }?.key
                newOrder.remove(key); newDock.remove(key)
                if (last == null || last !in newOrder) newOrder.add(key) else newOrder.add(newOrder.indexOf(last) + 1, key)
            }
        }
        if (newOrder == order && newDock == dock) return
        order.clear(); order.addAll(newOrder); dock.clear(); dock.addAll(newDock)
        rebuildKeepingDrag()
    }

    private fun rebuildKeepingDrag() {
        val old = HashMap<String, Pair<Float, Float>>()
        for (c in visibleCells()) { val a = IntArray(2); c.getLocationInWindow(a); old[c.tag as String] = a[0].toFloat() to a[1].toFloat() }
        buildAll()
        hideDragged()
        root.post {
            for (c in visibleCells()) {
                val o = old[c.tag as String] ?: continue
                val a = IntArray(2); c.getLocationInWindow(a)
                val tx = o.first - a[0]; val ty = o.second - a[1]
                if (abs(tx) < 1 && abs(ty) < 1) continue
                c.translationX = tx; c.translationY = ty
                c.animate().translationX(0f).translationY(0f).setDuration(230).setInterpolator(DecelerateInterpolator(1.6f)).start()
            }
        }
    }

    private fun drop(key: String) {
        main.removeCallbacks(applyPending)
        val merge = mergeKey
        if (merge != null && System.currentTimeMillis() - mergeSince > 220) {
            mergeKey = null; pendingSpot = null
            dragView?.let { root.removeView(it) }
            dragKey = null; root.dragHandler = null; pager.locked = false; dragView = null
            mergeInto(key, merge)
            return
        }
        pendingSpot?.let { applySpot(it) }
        mergeKey = null; pendingSpot = null
        dragKey = null; root.dragHandler = null; pager.locked = false
        saveLayout(); buildAll()
        val dv = dragView ?: return
        dragView = null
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

    private fun mergeInto(key: String, target: String) {
        order.remove(key); dock.remove(key)
        val fk: String
        if (isFolder(target)) {
            fk = target; folders[fk]?.items?.add(key)
        } else {
            fk = "f:${System.currentTimeMillis()}"
            folders[fk] = Folder(categoryName(apps[target]), mutableListOf(target, key))
            val i = order.indexOf(target)
            if (i >= 0) order[i] = fk else { val j = dock.indexOf(target); if (j >= 0) dock[j] = fk else order.add(fk) }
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
        root.addView(z, FrameLayout.LayoutParams(-1, -1))
        statusBar.bringToFront()
        for (v in listOf(pager, dockView, pill)) v.animate().scaleX(1.12f).scaleY(1.12f).alpha(0f).setDuration(300).setInterpolator(ease).start()
        var started = false
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 330; interpolator = ease
            addUpdateListener {
                z.k = it.animatedValue as Float
                if (!started && it.animatedFraction > 0.6f) { started = true; startApp(app, Rect(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())) }
            }
            start()
        }
    }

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
        for (v in listOf(pager, dockView, pill)) { v.animate().cancel(); v.scaleX = 1f; v.scaleY = 1f; v.alpha = 1f }
        updateChrome(pager.current.toFloat())
    }

    private fun playReturn() {
        val z = zoomView
        if (!returning || z == null) { returning = false; resetHome(); return }
        returning = false
        val target = lastKey?.let { findIcon(it) }
        if (target != null) { z.from = target.iconRect(root); target.visibility = View.INVISIBLE }
        else { val cx = root.width / 2f; val cy = root.height / 2f; z.from = RectF(cx - iconPx / 2f, cy - iconPx / 2f, cx + iconPx / 2f, cy + iconPx / 2f) }
        for (v in listOf(pager, dockView, pill)) {
            v.scaleX = 1.12f; v.scaleY = 1.12f; v.alpha = 0f
            v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(380).setInterpolator(ease).start()
        }
        ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 380; interpolator = ease
            addUpdateListener { z.k = it.animatedValue as Float; if (it.animatedFraction > 0.75f) z.alpha = (1 - it.animatedFraction) * 4 }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    root.removeView(z); if (zoomView === z) zoomView = null
                    target?.visibility = View.VISIBLE
                    updateChrome(pager.current.toFloat())
                }
            })
            start()
        }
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
        statusBar.bringToFront()
        v.alpha = 0f; v.animate().alpha(1f).setDuration(180).start()
        if (blur) setBlur(true)
    }

    private fun closeOverlay(fast: Boolean = false) {
        val v = overlay ?: return
        overlay = null; imeTarget = null
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        if (fast) root.removeView(v) else v.animate().alpha(0f).setDuration(160).withEndAction { root.removeView(v) }.start()
        setBlur(false)
        val cb = onOverlayClosed; onOverlayClosed = null
        cb?.invoke()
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
            if (fromLibrary && !onHome(key)) g.add(MItem("ホーム画面に追加", "plus") { hidden.remove(key); order.add(key); saveLayout(); buildAll() })
            if (inFolder != null) g.add(MItem("フォルダから取り除く", "folder") {
                if (folders[inFolder]?.items?.remove(key) == true) {
                    val i = order.indexOf(inFolder); order.add(if (i >= 0) i + 1 else order.size, key)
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
                if (fromLibrary) safeStart(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}"))) else askRemove(key)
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
                anchor.draw(Canvas(snap))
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
                col.animate().scaleX(1f).scaleY(1f).setDuration(300).setInterpolator(ease).start()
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

    private fun searchField(hintText: String): Pair<FrameLayout, EditText> {
        val bar = FrameLayout(this)
        val et = EditText(this).apply {
            hint = hintText; textSize = 17f; typeface = font; setSingleLine(true); imeOptions = EditorInfo.IME_ACTION_GO
            setTextColor(Color.WHITE); setHintTextColor(Color.argb(170, 255, 255, 255))
            background = null; setPadding(dp(42), 0, dp(14), 0); gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(object : View(this) {
            override fun onDraw(c: Canvas) = Ios.magnifier(c, dpf(15f), height / 2f - dpf(8f), dpf(16f), Color.argb(200, 255, 255, 255))
        }, FrameLayout.LayoutParams(-1, -1))
        bar.addView(et, FrameLayout.LayoutParams(-1, -1))
        bar.post { bar.background = Glass.Panel(bar, root, bar.height / 2f, 0) }
        return bar to et
    }

    private fun suggestions(n: Int): List<App> {
        val all = apps.values.filter { it.shortcutId == null && it.key != SETTINGS_KEY }
        val used = all.filter { prefs.getInt("cnt_${it.key}", 0) > 0 }.sortedByDescending { prefs.getInt("cnt_${it.key}", 0) }
        return (used + (dock + order).mapNotNull { apps[it] }.filter { it.shortcutId == null && it.key != SETTINGS_KEY } + all).distinct().take(n)
    }

    private fun openSpotlight() {
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.argb(if (isLight) 60 else 90, 0, 0, 0)) }
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), statusH + dp(8), dp(16), dp(90)) }
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(results) }
        fl.addView(sc, FrameLayout.LayoutParams(-1, -1))
        val (bar, field) = searchField("検索")
        fl.addView(bar, FrameLayout.LayoutParams(-1, dp(46), Gravity.BOTTOM).apply { setMargins(dp(16), 0, dp(16), maxOf(imeH, navInset) + dp(10)) })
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
                results.addView(sectionTitle("Siri からの提案"))
                results.addView(card().apply { addView(appGrid(suggestions(8))) })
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
        imeTarget = bar
        results.translationY = -dpf(20f); results.animate().translationY(0f).setDuration(260).setInterpolator(ease).start()
        showKeyboard(field)
        main.postDelayed({
            if (imeTarget === bar && imeH == 0 && overlay === fl) {
                imeTarget = null
                fl.removeView(bar)
                fl.addView(bar, FrameLayout.LayoutParams(-1, dp(46), Gravity.TOP).apply { setMargins(dp(16), statusH + dp(8), dp(16), 0) })
                results.setPadding(dp(16), statusH + dp(62), dp(16), dp(40))
            }
        }, 1300)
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
                if (widgetGlass) post { background = Glass.Panel(this, root, smallW * 0.14f) }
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
        sug.post { sug.background = Glass.Panel(sug, root, smallW * 0.14f, 0) }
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
        val lp = Runnable { longFired = true; iv.isPressed = false; iv.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); showItemMenu(key, iv, null, fromLibrary = true) }
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; longFired = false; moved = false; iv.isPressed = true; iv.postDelayed(lp, 420) }
                MotionEvent.ACTION_MOVE -> if (hypot(e.rawX - dx, e.rawY - dy) > dp(9)) { iv.removeCallbacks(lp); moved = true; iv.isPressed = false }
                MotionEvent.ACTION_UP -> { iv.removeCallbacks(lp); iv.isPressed = false; if (!moved && !longFired) launch(key, null) }
                MotionEvent.ACTION_CANCEL -> { iv.removeCallbacks(lp); iv.isPressed = false }
            }
            true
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
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.argb(if (isLight) 60 else 90, 0, 0, 0)) }
        val (bar, field) = searchField("App ライブラリ")
        fl.addView(bar, FrameLayout.LayoutParams(-1, dp(44), Gravity.TOP).apply { setMargins(dp(16), statusH + dp(8), dp(16), 0) })
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), navInset + dp(30)) }
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(listCol) }
        fl.addView(sc, FrameLayout.LayoutParams(-1, -1).apply { topMargin = statusH + dp(60) })
        val coll = Collator.getInstance(Locale.JAPANESE)
        val all = libraryList().sortedWith { a, b -> coll.compare(a.label, b.label) }
        fun render(q: String) {
            listCol.removeAllViews()
            val ql = q.lowercase()
            val hits = if (q.isBlank()) all else all.filter { it.label.lowercase().contains(ql) }
            val sorted = hits.groupBy { kanaIndex(it.label) }.toSortedMap(compareBy {
                when { it == "#" -> "3"; it[0] in 'A'..'Z' -> "2$it"; else -> "1$it" }
            })
            for ((h, list) in sorted) {
                listCol.addView(TextView(this).apply { text = h; textSize = 15f; setTypeface(font, Typeface.BOLD); setTextColor(Color.argb(210, 255, 255, 255)); setPadding(dp(4), dp(14), 0, dp(6)) })
                val c = card().apply { setPadding(dp(14), dp(4), dp(14), dp(4)) }
                list.forEachIndexed { i, a ->
                    if (i > 0) c.addView(hairline(Color.argb(50, 255, 255, 255)), LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)).apply { leftMargin = dp(52) })
                    c.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(7), 0, dp(7))
                        addView(ImageView(this@MainActivity).apply { setImageBitmap(a.icon) }, LinearLayout.LayoutParams(dp(40), dp(40)))
                        addView(TextView(this@MainActivity).apply { text = a.label; textSize = 17f; typeface = font; setTextColor(Color.WHITE); setPadding(dp(12), 0, 0, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                        setOnClickListener { closeOverlay(fast = true); launch(a.key, null) }
                    })
                }
                listCol.addView(c)
            }
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = render(s?.toString() ?: "")
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        render("")
        showOverlay(fl)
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
