package com.kooky.launcher

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
import android.app.Dialog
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
import android.provider.Settings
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
class MainActivity : Activity() {

    // ---------- データ ----------
    data class App(val key: String, val label: String, val pkg: String, val comp: ComponentName?,
                   val icon: Bitmap, val category: Int, val installed: Long, val shortcutId: String? = null)
    class Folder(var name: String, val items: MutableList<String>)
    private class MItem(val label: String, val glyph: String? = null, val red: Boolean = false,
                        val bmp: Bitmap? = null, val act: () -> Unit)

    private val SETTINGS_KEY = "hut:settings"
    private val prefs by lazy { getSharedPreferences("hut", MODE_PRIVATE) }
    private val la by lazy { getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps }
    private val me: UserHandle by lazy { Process.myUserHandle() }
    private val main = Handler(Looper.getMainLooper())

    private val apps = LinkedHashMap<String, App>()
    private val order = mutableListOf<String>()   // ホームの並び（アプリ・フォルダ・ショートカット）
    private val dock = mutableListOf<String>()
    private val hidden = mutableSetOf<String>()
    private val folders = LinkedHashMap<String, Folder>()   // キーは "f:番号"

    // ---------- 設定 ----------
    private var isLight = true
    private var showLabels = true
    private var showBadges = true
    private var iosBar = true
    private var widgetGlass = false
    private var homeWidgets = true
    private var calEvents = false
    private lateinit var font: Typeface

    // ---------- 寸法（iPhone の比率に合わせる） ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float) = v * resources.displayMetrics.density
    private val screenW by lazy { resources.displayMetrics.widthPixels }
    private val iconPx by lazy { (screenW * 0.153f).toInt() }          // アイコンは画面幅の約15%
    private val cw by lazy { (screenW + iconPx) / 5f }                  // 1列の幅（外側と内側のすき間が同じ）
    private val side by lazy { (screenW - cw * 4) / 2f }
    private val iconPad by lazy { (iconPx * 0.15f).toInt() }
    private val statusH by lazy { resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(28) } }
    private var navInset = 0
    private var imeH = 0
    private val dockH by lazy { iconPx + dp(30) }
    private val pillH by lazy { dp(32) }
    private val smallW by lazy { (cw + iconPx).toInt() }                // 小さいウィジェット（正方形）
    private val mediumW by lazy { (cw * 3 + iconPx).toInt() }           // 中くらいのウィジェット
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
        navInset = resources.getIdentifier("navigation_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(16) }

        root = RootLayout(this)
        home = FrameLayout(this)
        root.addView(home, FrameLayout.LayoutParams(-1, -1))
        wallView = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        home.addView(wallView, FrameLayout.LayoutParams(-1, -1))
        // 今日・App ライブラリのときの、ぼかした背景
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
        editBtn = glassButton("編集") { openSettings() }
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
        root.onTopSwipe = { fx ->
            if (iosBar && overlay == null && !editMode) { expandShade(fx > 0.6f); true } else false
        }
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
        homeWidgets = prefs.getBoolean("home_widgets", true)
        calEvents = prefs.getBoolean("cal_events", false)
        isLight = ThemeClock.isLight(this, prefs.getInt("theme", 2))
    }

    // 画面いっぱいに描く。Android のステータスバーは隠して、iPhone 風のものを自分で描く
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
        val bh = dp(32)
        val bt = ((statusH - bh) / 2).coerceAtLeast(dp(4)) + dp(2)
        editBtn.layoutParams = FrameLayout.LayoutParams(-2, bh, Gravity.TOP or Gravity.START).apply { topMargin = bt; leftMargin = bm }
        doneBtn.layoutParams = FrameLayout.LayoutParams(-2, bh, Gravity.TOP or Gravity.END).apply { topMargin = bt; rightMargin = bm }
        statusBar.layoutParams = FrameLayout.LayoutParams(-1, statusH, Gravity.TOP)
        dockView.post { dockView.background = Glass.Panel(dockView, root, dockH * 0.42f) }
        pill.post { pill.background = Glass.Panel(pill, root, pillH / 2f) }
    }

    private fun glassButton(t: String, act: () -> Unit) = TextView(this).apply {
        text = t; textSize = 15f; gravity = Gravity.CENTER; setTypeface(font, Typeface.BOLD)
        setPadding(dp(16), 0, dp(16), 0); visibility = View.GONE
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
        playReturn()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        try { unregisterReceiver(batteryRx) } catch (e: Exception) {}
        main.removeCallbacks(tick)
    }

    // ホームボタン：ほかのアプリから戻るときは、そのままのページ
    // ホームにいるときに押したら：開いているものを閉じる → 編集をやめる → 最初のページ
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

    // 画面のいちばん上から下へ：通知（右寄りはクイック設定）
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
            // ブラウザなどから「ホーム画面に追加」したもの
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
    private fun valid(k: String) = if (isFolder(k)) folders[k]?.items?.isNotEmpty() == true else k in apps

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
        // フォルダの中身が1つ以下になったら、フォルダをなくす
        for (fk in folders.keys.toList()) dissolveIfNeeded(fk)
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
        // 壁紙の上のほうが明るければ、ステータスバーの文字を黒に
        Glass.wall?.let { b ->
            var sum = 0f; var n = 0
            val y = (statusH * 0.6f).toInt().coerceIn(0, b.height - 1)
            var x = 0
            while (x < b.width) { val c = b.getPixel(x, y); sum += (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f; n++; x += maxOf(1, b.width / 24) }
            statusBar.dark = n > 0 && sum / n > 0.7f
        }
        for (b in listOf(editBtn, doneBtn)) {
            b.setTextColor(inkC)
            b.post { b.background = Glass.Panel(b, root, b.height / 2f, 3) }
        }
        dockView.background?.invalidateSelf(); pill.background?.invalidateSelf()
    }

    private fun applyTheme() {
        isLight = ThemeClock.isLight(this, prefs.getInt("theme", 2))
        applyWallpaper()
        buildAll()
    }

    // 今日・App ライブラリでは、ドックと検索を隠して背景をぼかす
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
    // ぼかし（Android 12 以降）：メニューやフォルダを開いたとき、後ろのホームをぼかす
    private var blurAmt = 0f
    private var blurAnim: ValueAnimator? = null
    private fun setBlur(on: Boolean) {
        if (Build.VERSION.SDK_INT < 31) return
        blurAnim?.cancel()
        blurAnim = ValueAnimator.ofFloat(blurAmt, if (on) dpf(24f) else 0f).apply {
            duration = if (on) 240 else 200
            addUpdateListener { blurAmt = it.animatedValue as Float; applyBlur() }
            start()
        }
    }
    private fun applyBlur() {
        if (Build.VERSION.SDK_INT < 31) return
        val fx = if (blurAmt < 0.5f) null else RenderEffect.createBlurEffect(blurAmt, blurAmt, Shader.TileMode.CLAMP)
        home.setRenderEffect(fx)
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
        val items = homeItems()
        val firstCap = if (homeWidgets) 16 else 24
        homePages = if (items.size <= firstCap) 1 else 1 + (items.size - firstCap + 23) / 24
        if (editMode) homePages += 1      // 編集中は空のページを1つ足す
        pager.addView(buildToday())
        var idx = 0
        for (p in 0 until homePages) {
            val n = if (p == 0) firstCap else 24
            val keys = items.subList(minOf(idx, items.size), minOf(idx + n, items.size))
            pager.addView(buildHomePage(p, keys))
            idx += n
        }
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

    private fun buildHomePage(p: Int, keys: List<String>): View {
        val page = FrameLayout(this).apply { clipChildren = false }
        page.setOnLongClickListener { if (!editMode) { page.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); setEdit(true) }; true }
        page.setOnClickListener { if (editMode) setEdit(false) }
        val ch = cellH(); val top = gridTop()
        var slot = 0
        if (p == 0 && homeWidgets) {
            val ws = listOf<WidgetView>(WeatherWidget(this, false).apply { data = Weather.cur }, CalendarWidget(this).apply { events = cachedEvents })
            ws.forEachIndexed { i, w ->
                val box = widgetBox(w, smallW, smallW, removable = true) {
                    if (i == 0) openWeatherApp()
                    else safeStart(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR))
                }
                page.addView(box, FrameLayout.LayoutParams(smallW, smallW).apply {
                    leftMargin = (side + i * 2 * cw + (cw - iconPx) / 2).toInt(); topMargin = top + iconPad
                })
            }
            slot = 8
        }
        keys.forEachIndexed { i, k ->
            val s = slot + i
            page.addView(itemCell(k, inDock = false), FrameLayout.LayoutParams(cw.toInt(), ch.toInt()).apply {
                leftMargin = (side + (s % 4) * cw).toInt(); topMargin = (top + (s / 4) * ch).toInt()
            })
        }
        return page
    }

    // ウィジェットの箱：標準は色の板、ガラスはすりガラス。長押しでメニュー、編集中は揺れて「−」
    private fun widgetBox(w: WidgetView, width: Int, height: Int, removable: Boolean, onTap: () -> Unit): FrameLayout {
        w.light = isLight; w.font = font; w.glass = widgetGlass; widgets.add(w)
        val box = FrameLayout(this).apply { clipChildren = false }
        val inner = FrameLayout(this)
        inner.addView(w, FrameLayout.LayoutParams(-1, -1))
        box.addView(inner, FrameLayout.LayoutParams(width, height))
        if (widgetGlass) inner.post { inner.background = Glass.Panel(inner, root, minOf(width, height) * 0.14f) }
        box.setOnClickListener { if (editMode) setEdit(false) else onTap() }
        box.setOnLongClickListener {
            if (!editMode) { box.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); if (removable) showWidgetMenu(inner) else setEdit(true) }
            true
        }
        if (editMode && removable) {
            jiggle(inner)
            box.addView(minusBadge { askRemoveWidgets() }, FrameLayout.LayoutParams(dp(24), dp(24)).apply { leftMargin = -dp(8); topMargin = -dp(8) })
        }
        return box
    }

    private fun askRemoveWidgets() {
        iosAlert("ウィジェットを削除しますか？", "このウィジェットを削除しても、データは削除されません。",
            listOf(Triple("削除", 2) { homeWidgets = false; prefs.edit().putBoolean("home_widgets", false).apply(); buildAll() },
                Triple("キャンセル", 1) {}))
    }

    private fun showWidgetMenu(anchor: View) {
        showMenu(anchor, null, listOf(listOf(
            MItem("ホーム画面を編集", "grid") { setEdit(true) },
            MItem("ウィジェットを削除", "minus", red = true) { askRemoveWidgets() })))
    }

    private fun openWeatherApp() {
        val k = apps.values.firstOrNull { it.shortcutId == null && (it.label.contains("天気") || it.label.contains("Weather", true)) }
        if (k != null) launch(k.key, null) else { Weather.load(this) { updateWeather() }; safeStart(Intent(Intent.ACTION_VIEW, Uri.parse("https://tenki.jp/"))) }
    }

    private fun updateWeather() { widgets.filterIsInstance<WeatherWidget>().forEach { it.data = Weather.cur } }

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

    // ホーム・ドックの1マス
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
            // アイコン本体が指を受け取るので、アイコンとマスの両方に同じ動きをつける
            val t = editTouch(key, iv)
            iv.setOnTouchListener(t); cell.setOnTouchListener(t)
        } else {
            iv.setOnTouchListener(iconTouch(key, iv, null))
        }
        return cell
    }

    private fun jiggle(v: View) {
        val dur = 118L + (Math.random() * 30).toLong()
        val a = ObjectAnimator.ofFloat(v, "rotation", -1.9f, 1.9f).apply {
            duration = dur; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
        }
        a.start(); a.currentPlayTime = (Math.random() * dur).toLong(); jiggles.add(a)
    }

    // 左上の「−」（iPhone の、グレーの丸）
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

    // 「−」やメニューの「Appを削除」：iPhone と同じ確認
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
                MotionEvent.ACTION_DOWN -> {
                    dx = e.rawX; dy = e.rawY; longFired = false; moved = false
                    iv.isPressed = true; iv.postDelayed(lp, 420)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dist = hypot(e.rawX - dx, e.rawY - dy)
                    if (!longFired && dist > slop) { iv.removeCallbacks(lp); moved = true; iv.isPressed = false }
                    if (longFired && dist > dp(14) && dragKey == null) dragFromMenu(key, inFolder, e)
                }
                MotionEvent.ACTION_UP -> {
                    iv.removeCallbacks(lp); iv.isPressed = false
                    if (!moved && !longFired) launch(key, iv)
                }
                MotionEvent.ACTION_CANCEL -> { iv.removeCallbacks(lp); iv.isPressed = false }
            }
            true
        }
    }

    // 長押しメニューが出たまま指を動かした：メニューを閉じて編集モードに入り、そのままドラッグ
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

    // 編集中のアイコン：少し動かすとドラッグ。タップでフォルダを開く
    private fun editTouch(key: String, iv: IconView): View.OnTouchListener {
        var dx = 0f; var dy = 0f; var started = false
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; started = false; pager.locked = true }
                MotionEvent.ACTION_MOVE -> if (!started && hypot(e.rawX - dx, e.rawY - dy) > dp(6)) { started = true; startDrag(key, e.rawX, e.rawY) }
                MotionEvent.ACTION_UP -> { if (dragKey == null) pager.locked = false; if (!started && isFolder(key)) openFolder(key, iv) }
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

    // ---------- ドラッグ ----------
    private var dragKey: String? = null
    private var dragView: IconView? = null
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
        val dv = newIcon(key).apply { badge = 0; scaleX = 1.12f; scaleY = 1.12f; elevation = dpf(14f); alpha = 0.96f }
        dragView = dv
        root.addView(dv, FrameLayout.LayoutParams(-2, -2))
        val (x, y) = rootXY(rx, ry)
        val half = (iconPx + iconPad * 2) / 2f
        dv.x = x - half; dv.y = y - half
        hideDragged()
        root.dragHandler = { ev -> onDragEvent(ev) }
    }

    private fun hideDragged() {
        val k = dragKey ?: return
        for (c in visibleCells()) if (c.tag == k) c.visibility = View.INVISIBLE
    }

    // 今のページとドックにある、マス（tag にキー）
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
        val half = (iconPx + iconPad * 2) / 2f
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                dragView?.x = x - half; dragView?.y = y - half
                // 端で止めると、となりのページへ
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
                track(key, x, y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drop(key)
        }
        return true
    }

    // 指の下を調べる：ドック／アイコンの真ん中（フォルダにする）／マス（並べ替え）
    private fun track(key: String, x: Float, y: Float) {
        var spot: String? = null
        var merge: String? = null
        if (y > dockTopY() - dp(4)) {
            if (!isFolder(key)) {
                val slot = ((x - dockView.left - dockView.paddingLeft) / cw).toInt().coerceIn(0, 3)
                spot = "d:$slot"
            }
        } else {
            val p = pager.current - firstHome
            if (p in 0 until homePages && y > gridTop()) {
                val ch = cellH()
                val col = ((x - side) / cw).toInt().coerceIn(0, 3)
                val row = ((y - gridTop()) / ch).toInt().coerceIn(0, 5)
                var s = row * 4 + col
                if (p == 0 && homeWidgets) s -= 8
                if (s >= 0) {
                    val cx = side + col * cw + cw / 2
                    val cy = gridTop() + row * ch + iconPad + iconPx / 2f
                    val target = itemAt(p, s)
                    if (target != null && target != key && !isFolder(key) &&
                        abs(x - cx) < iconPx * 0.32f && abs(y - cy) < iconPx * 0.32f) merge = target
                    else spot = "h:$p:$s"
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

    private fun itemAt(page: Int, s: Int): String? {
        val firstCap = if (homeWidgets) 16 else 24
        val base = if (page == 0) 0 else firstCap + (page - 1) * 24
        return homeItems().getOrNull(base + s)
    }

    // 並べ替えを実行
    private fun applySpot(spot: String) {
        val key = dragKey ?: return
        val parts = spot.split(":")
        if (parts[0] == "d") {
            val slot = parts[1].toInt()
            if (key in dock) {
                val cur = dock.indexOf(key); val t = slot.coerceAtMost(dock.size - 1)
                if (t == cur) return
                dock.removeAt(cur); dock.add(t, key)
            } else {
                if (dock.size >= 4) return
                order.remove(key); dock.add(slot.coerceAtMost(dock.size), key)
            }
        } else {
            val page = parts[1].toInt(); val s = parts[2].toInt()
            val firstCap = if (homeWidgets) 16 else 24
            val cap = if (page == 0) firstCap else 24
            val base = if (page == 0) 0 else firstCap + (page - 1) * 24
            val cur = homeItems().indexOf(key)
            val wasDock = key in dock
            dock.remove(key); order.remove(key)
            val list = homeItems()
            val t = minOf(base + s, list.size, base + cap - 1).coerceAtLeast(0)
            val anchor = list.getOrNull(t)
            if (anchor == null) order.add(key) else order.add(order.indexOf(anchor), key)
            if (!wasDock && cur == t) return
        }
        rebuildKeepingDrag()
    }

    // 作り直して、ほかのアイコンは元の場所からすっと動かす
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
            val target = findIcon(key)
            if (target == null) { root.removeView(dv); return@post }
            val cell = visibleCells().firstOrNull { it.tag == key }
            cell?.visibility = View.INVISIBLE
            val a = IntArray(2); target.getLocationInWindow(a)
            val b = IntArray(2); root.getLocationInWindow(b)
            dv.animate().x((a[0] - b[0]).toFloat()).y((a[1] - b[1]).toFloat()).scaleX(1f).scaleY(1f).setDuration(200)
                .withEndAction { root.removeView(dv); cell?.visibility = View.VISIBLE }.start()
        }
    }

    // アイコンをアイコンに重ねた：フォルダを作る（フォルダなら中に入れる）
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
    // 開く：アイコンが角丸の板になって画面いっぱいに広がる（ホームは少し奥へ）
    private var zoomView: ZoomView? = null
    private var returning = false
    private var lastKey: String? = null
    private val ease = PathInterpolator(0.22f, 0.9f, 0.28f, 1f)

    private fun launch(key: String, from: IconView?) {
        if (isFolder(key)) { openFolder(key, from); return }
        if (key == SETTINGS_KEY) { openSettings(); return }
        val app = apps[key] ?: return
        prefs.edit().putInt("cnt_$key", prefs.getInt("cnt_$key", 0) + 1).apply()
        if (from == null || !from.isAttachedToWindow) { startApp(app, null); return }
        val r = from.iconRect(root)
        val z = ZoomView(this).apply { this.from = r; color = Ios.iconBg(app.icon); icon = app.icon; startRadius = iconPx * 0.225f }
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
            if (app.shortcutId != null) la.startShortcut(app.pkg, app.shortcutId, bounds, opts, me)
            else la.startMainActivity(app.comp, me, bounds, opts)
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

    // 戻ってきた：画面いっぱいの板が、開いたアイコンへ縮んで戻る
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
    // 重ねて出すもの（メニュー・フォルダ・検索・確認）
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
            groups.add(listOf(MItem("名称変更", "pencil") { renameFolder(key) },
                MItem("ホーム画面を編集", "grid") { setEdit(true) }))
        } else if (key == SETTINGS_KEY) {
            groups.add(listOf(MItem("ホーム画面を編集", "grid") { setEdit(true) }))
        } else if (app?.shortcutId != null) {
            groups.add(listOf(MItem("ホーム画面を編集", "grid") { setEdit(true) },
                MItem("ブックマークを削除", "trash", red = true) { askRemove(key) }))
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

    // メニュー本体（すりガラス、項目の右に記号）。後ろはぼけて、押したものが浮く
    private fun showMenu(anchor: View, key: String?, groups: List<List<MItem>>) {
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.argb(40, 0, 0, 0)); setOnClickListener { closeOverlay() } }
        val a = IntArray(2); anchor.getLocationInWindow(a)
        val b = IntArray(2); root.getLocationInWindow(b)
        val r = if (anchor is IconView) anchor.iconRect(root)
            else RectF((a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat(), (a[0] - b[0] + anchor.width).toFloat(), (a[1] - b[1] + anchor.height).toFloat())
        // 押したものを、ぼけていない状態で浮かせる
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
        val mw = dp(250)
        val menu = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipToOutline = true; elevation = dpf(12f) }
        groups.forEachIndexed { gi, g ->
            if (gi > 0) menu.addView(View(this).apply { setBackgroundColor(if (isLight) Color.argb(22, 0, 0, 0) else Color.argb(90, 0, 0, 0)) }, LinearLayout.LayoutParams(-1, dp(8)))
            g.forEachIndexed { i, m ->
                if (i > 0) menu.addView(hairline(lineC), LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)))
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    background = pressBg()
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
        var top = r.bottom + dp(12)
        if (top + mh > root.height - navInset - dp(12)) top = r.top - dp(12) - mh
        top = top.coerceAtLeast((statusH + dp(4)).toFloat())
        var left = if (r.centerX() < root.width / 2) r.left else r.right - mw
        left = left.coerceIn(dp(12).toFloat(), (root.width - mw - dp(12)).toFloat())
        fl.addView(menu, FrameLayout.LayoutParams(mw, -2).apply { leftMargin = left.toInt(); topMargin = top.toInt() })
        showOverlay(fl)
        menu.post { menu.background = Glass.Panel(menu, root, dpf(16f), 3) }
        menu.pivotX = r.centerX() - left; menu.pivotY = if (top > r.top) 0f else mh.toFloat()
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
        et.requestFocus()
        et.postDelayed({ (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(et, 0) }, 150)
    }

    private fun renameFolder(fk: String) {
        val f = folders[fk] ?: return
        iosPrompt("フォルダ名", f.name) { f.name = it; saveLayout(); buildAll() }
    }

    // ========================================================
    // フォルダを開く：後ろがぼけて、すりガラスの大きな板に 3列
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
        // アイコンの場所から広がる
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
    // 検索（ホームで下へスワイプ・検索ボタン）。iPhone と同じく、入力欄はキーボードのすぐ上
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

    private fun appGrid(list: List<App>): LinearLayout {
        val g = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.chunked(4).forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { a ->
                val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                val iv = IconView(this, (iconPx * 0.9f).toInt()).apply { bitmap = a.icon; setOnClickListener { closeOverlay(fast = true); launch(a.key, null) } }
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
        // 何もないところをタップ・下へスワイプで閉じる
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
        // キーボードの高さが取れない端末向け：取れなければ入力欄を上に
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
        col.addView(widgetBox(WeatherWidget(this, true).apply { data = Weather.cur }, mediumW, smallW, false) { openWeatherApp() },
            LinearLayout.LayoutParams(mediumW, smallW).apply { topMargin = dp(20) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        row.addView(widgetBox(ClockWidget(this), smallW, smallW, false) { safeStart(Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)) },
            LinearLayout.LayoutParams(smallW, smallW).apply { rightMargin = widgetGap })
        row.addView(widgetBox(BatteryWidget(this).apply { level = batteryLevel; charging = this@MainActivity.charging }, smallW, smallW, false) { safeStart(Intent(Intent.ACTION_POWER_USAGE_SUMMARY)) },
            LinearLayout.LayoutParams(smallW, smallW))
        col.addView(row, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(20) })
        // Siri からの提案
        val sug = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(14), dp(8), dp(6)) }
        sug.addView(TextView(this).apply { text = "Siri からの提案"; textSize = 13f; setTypeface(font, Typeface.BOLD); setTextColor(Color.argb(210, 255, 255, 255)); setPadding(dp(8), 0, 0, dp(8)) })
        sug.addView(appGrid(suggestions(8)))
        col.addView(sug, LinearLayout.LayoutParams(mediumW, -2).apply { topMargin = dp(20) })
        sug.post { sug.background = Glass.Panel(sug, root, smallW * 0.14f, 0) }
        col.addView(TextView(this).apply {
            text = "編集"; textSize = 15f; gravity = Gravity.CENTER; setTypeface(font, Typeface.BOLD); setTextColor(Color.WHITE)
            setPadding(dp(18), dp(8), dp(18), dp(8)); setOnClickListener { openSettings() }
            post { background = Glass.Panel(this, root, height / 2f, 0) }
        }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(24) })
        return sc
    }

    // ========================================================
    // App ライブラリ（右の端のページ）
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

    // ライブラリのフォルダ：大きいアイコン3つ＋右下に小さい4つ（押すと全部）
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

    // ライブラリの検索：五十音・ABC 順の一覧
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

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7) loadEvents()
    }

    // ========================================================
    // ホーム設定（iPhone の「設定」アプリ風）
    private fun openSettings() {
        val d = Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        val bg = if (isLight) Color.parseColor("#F2F2F7") else Color.BLACK
        val cardC = if (isLight) Color.WHITE else Color.parseColor("#1C1C1E")
        val ink = inkC
        val sub = if (isLight) Color.parseColor("#8A8A8E") else Color.parseColor("#98989F")
        val line = if (isLight) Color.parseColor("#C6C6C8") else Color.parseColor("#38383A")
        val blue = Color.parseColor("#007AFF")
        val sc = ScrollView(this).apply { setBackgroundColor(bg) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), statusH + dp(8), dp(16), navInset + dp(40)) }
        sc.addView(col)
        fun rebuild() { d.dismiss(); openSettings() }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(TextView(this).apply {
            text = "完了"; textSize = 17f; setTypeface(font, Typeface.BOLD); setTextColor(blue)
            setPadding(dp(12), dp(6), dp(4), dp(6)); setOnClickListener { d.dismiss() }
        })
        col.addView(bar)
        col.addView(TextView(this).apply { text = "ホーム画面"; textSize = 32f; setTypeface(font, Typeface.BOLD); setTextColor(ink); setPadding(dp(4), dp(4), 0, dp(4)) })
        var cur: LinearLayout = col
        fun group(title: String) {
            col.addView(TextView(this).apply { text = title; textSize = 13f; setTextColor(sub); typeface = font; setPadding(dp(16), dp(22), dp(16), dp(7)) })
            cur = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; clipToOutline = true
                background = GradientDrawable().apply { cornerRadius = dpf(12f); setColor(cardC) }
            }
            col.addView(cur)
        }
        fun footer(t: String) = col.addView(TextView(this).apply { text = t; textSize = 13f; setTextColor(sub); typeface = font; setPadding(dp(16), dp(6), dp(16), 0) })
        fun sep(indent: Int) { if (cur.childCount > 0) cur.addView(View(this).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)).apply { leftMargin = indent }) }
        fun icon(r: LinearLayout, g: String?, c: Int) {
            if (g == null) return
            r.addView(GlyphBox(this, g, c), LinearLayout.LayoutParams(dp(29), dp(29)).apply { rightMargin = dp(14) })
        }
        fun row(t: String, value: String = "", color: Int = ink, glyph: String? = null, gc: Int = 0, chevron: Boolean = false, act: () -> Unit) {
            sep(if (glyph != null) dp(59) else dp(16))
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10)); minimumHeight = dp(46); background = pressBg(); setOnClickListener { act() } }
            icon(r, glyph, gc)
            r.addView(TextView(this).apply { text = t; textSize = 17f; setTextColor(color); typeface = font }, LinearLayout.LayoutParams(0, -2, 1f))
            if (value.isNotEmpty()) r.addView(TextView(this).apply { text = value; textSize = 17f; setTextColor(sub); typeface = font })
            if (chevron) r.addView(TextView(this).apply { text = "›"; textSize = 22f; setTextColor(sub); setPadding(dp(8), 0, 0, dp(2)) })
            cur.addView(r)
        }
        fun switch(t: String, on: Boolean, glyph: String? = null, gc: Int = 0, act: (Boolean) -> Unit) {
            sep(if (glyph != null) dp(59) else dp(16))
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)); minimumHeight = dp(46); setOnClickListener { act(!on) } }
            icon(r, glyph, gc)
            r.addView(TextView(this).apply { text = t; textSize = 17f; setTextColor(ink); typeface = font }, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(object : View(this) {
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(c: Canvas) {
                    val w = width.toFloat(); val h = height.toFloat()
                    p.color = if (on) Color.parseColor("#34C759") else (if (isLight) Color.parseColor("#E9E9EA") else Color.parseColor("#39393D"))
                    c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, p)
                    p.color = Color.WHITE; p.setShadowLayer(dpf(2f), 0f, dpf(1f), Color.argb(50, 0, 0, 0))
                    c.drawCircle(if (on) w - h / 2 else h / 2, h / 2, h / 2 - dpf(2f), p); p.clearShadowLayer()
                }
            }.apply { setLayerType(View.LAYER_TYPE_SOFTWARE, null) }, LinearLayout.LayoutParams(dp(51), dp(31)))
            cur.addView(r)
        }
        fun segment(items: List<String>, sel: Int, act: (Int) -> Unit) {
            sep(dp(16))
            val t = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(dp(2), dp(2), dp(2), dp(2))
                background = GradientDrawable().apply { cornerRadius = dpf(9f); setColor(if (isLight) Color.parseColor("#EEEEEF") else Color.parseColor("#2C2C2E")) }
            }
            items.forEachIndexed { i, s ->
                t.addView(TextView(this).apply {
                    text = s; textSize = 13f; gravity = Gravity.CENTER; setTextColor(ink); maxLines = 1
                    typeface = Typeface.create(font, if (i == sel) Typeface.BOLD else Typeface.NORMAL)
                    setPadding(dp(4), dp(7), dp(4), dp(7))
                    background = if (i == sel) GradientDrawable().apply { cornerRadius = dpf(7f); setColor(if (isLight) Color.WHITE else Color.parseColor("#636366")) } else null
                    setOnClickListener { act(i) }
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            cur.addView(t, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(10), dp(12), dp(10)) })
        }

        group("外観")
        segment(listOf("ライト", "ダーク", "自動"), when (prefs.getInt("theme", 2)) { 1 -> 0; 0 -> 1; else -> 2 }) {
            prefs.edit().putInt("theme", when (it) { 0 -> 1; 1 -> 0; else -> 2 }).apply(); applyTheme(); rebuild()
        }
        footer("自動は、日の出から日の入りまでライトになります。")

        group("壁紙")
        segment(Glass.PRESET_NAMES, if (prefs.getString("wall_uri", null) != null) -1 else prefs.getInt("wall_preset", 0)) {
            prefs.edit().putInt("wall_preset", it).remove("wall_uri").apply(); applyTheme(); rebuild()
        }
        row("写真から選ぶ…", color = blue, glyph = "photo", gc = Color.parseColor("#34AADC")) {
            d.dismiss()
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 41)
        }

        group("ガラス")
        segment(Glass.LEVEL_NAMES, prefs.getInt("glass", 1)) { prefs.edit().putInt("glass", it).apply(); applyTheme(); rebuild() }
        footer("ドック・フォルダ・メニューなどのすりガラスの透け具合です。")

        group("ウィジェット")
        switch("ホーム画面のウィジェット", homeWidgets, "grid", blue) { homeWidgets = it; prefs.edit().putBoolean("home_widgets", it).apply(); buildAll(); rebuild() }
        segment(listOf("標準", "ガラス"), if (widgetGlass) 1 else 0) { widgetGlass = it == 1; prefs.edit().putBoolean("widget_glass", widgetGlass).apply(); buildAll(); rebuild() }
        switch("カレンダーの予定を表示", calEvents, "calendar", Color.parseColor("#FF3B30")) {
            calEvents = it; prefs.edit().putBoolean("cal_events", it).apply()
            if (it && checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 7)
            loadEvents(); rebuild()
        }
        footer("天気は前橋市の予報です（Open-Meteo）。")

        group("ホーム画面")
        switch("iPhone風のステータスバー", iosBar, "sun", Color.parseColor("#5856D6")) {
            iosBar = it; prefs.edit().putBoolean("ios_bar", it).apply(); setupWindow(); rebuild()
        }
        switch("App の名前を表示", showLabels, "pencil", Color.parseColor("#8E8E93")) { showLabels = it; prefs.edit().putBoolean("labels", it).apply(); buildAll(); rebuild() }
        switch("通知の数（バッジ）", showBadges, "bell", Color.parseColor("#FF3B30")) {
            showBadges = it; prefs.edit().putBoolean("badges", it).apply()
            if (it && !Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty().contains(packageName))
                safeStart(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
            buildAll(); rebuild()
        }
        row("取り除いたAppを戻す", value = if (hidden.isEmpty()) "なし" else "${hidden.size}", glyph = "plus", gc = Color.parseColor("#34C759")) {
            hidden.clear(); saveLayout(); restoreLayout(); buildAll(); rebuild()
        }
        row("ホーム画面のレイアウトをリセット", color = Color.parseColor("#FF3B30")) {
            d.dismiss()
            iosAlert("ホーム画面のレイアウトをリセットしますか？", "並び順・フォルダ・ドックが最初の状態に戻ります。",
                listOf(Triple("リセット", 2) {
                    prefs.edit().remove("order").remove("dock").remove("hidden").remove("folders").putBoolean("home_widgets", true).apply()
                    homeWidgets = true
                    restoreLayout(); buildAll()
                }, Triple("キャンセル", 1) {}))
        }
        footer("アイコンを長押しするとメニュー、そのまま動かすと並べ替えです。アイコンを別のアイコンに重ねるとフォルダになります。画面のいちばん上から下へなぞると通知（右寄りはクイック設定）が開きます。")

        group("情報")
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
        row("バージョン", value = ver, glyph = "info", gc = Color.parseColor("#8E8E93")) {}
        row("ソフトウェア・アップデート", glyph = "gear", gc = Color.parseColor("#8E8E93"), chevron = true) {
            safeStart(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/shinichitakebuchi-netizen/kooky-hut/releases/latest")))
        }
        row("通知へのアクセス", glyph = "bell", gc = Color.parseColor("#FF9500"), chevron = true) { safeStart(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) }
        row("ホームアプリの選択", glyph = "grid", gc = blue, chevron = true) { safeStart(Intent(Settings.ACTION_HOME_SETTINGS)) }
        footer("Hut は Inter（SIL Open Font License 1.1）を使っています。")

        d.setContentView(sc)
        d.window?.apply {
            statusBarColor = bg; navigationBarColor = bg
            @Suppress("DEPRECATION")
            decorView.systemUiVisibility = if (isLight) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
            setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        d.show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 41 && resultCode == RESULT_OK) {
            val u = data?.data ?: return
            try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) {}
            prefs.edit().putString("wall_uri", u.toString()).apply()
            applyTheme()
        }
    }
}
