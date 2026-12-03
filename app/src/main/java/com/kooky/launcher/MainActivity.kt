package com.kooky.launcher

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread
import kotlin.math.abs

// ===== Hut：iPhone のホーム画面のようなランチャー =====
// ページをめくるホーム（4列×6段）、ドック、検索の丸いボタン、左に「今日」のウィジェット、
// 右の端に「App ライブラリ」、下スワイプで検索、長押しでメニューと編集（アイコンが揺れて並べ替え）
class MainActivity : Activity() {

    // ---------- データ ----------
    data class App(val key: String, val label: String, val pkg: String, val comp: ComponentName?,
                   val icon: Bitmap, val category: Int, val installed: Long)

    private val SETTINGS_KEY = "hut:settings"
    private val prefs by lazy { getSharedPreferences("hut", MODE_PRIVATE) }
    private val la by lazy { getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps }
    private val me: UserHandle by lazy { Process.myUserHandle() }
    private val main = Handler(Looper.getMainLooper())

    private val apps = LinkedHashMap<String, App>()
    private val order = mutableListOf<String>()   // ホームに並べる順（ドック以外）
    private val dock = mutableListOf<String>()    // ドック（最大4）
    private val hidden = mutableSetOf<String>()   // ホームから外した（App ライブラリにはある）

    // ---------- 見た目 ----------
    private var isLight = true
    private var showLabels = true
    private var showBadges = true
    private lateinit var font: Typeface
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float) = v * resources.displayMetrics.density
    private val statusH by lazy { resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(24) } }
    private val navH by lazy { resources.getIdentifier("navigation_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(16) } }
    private val iconPx by lazy { dp(60) }

    // ---------- 画面の部品 ----------
    private lateinit var root: RootLayout
    private lateinit var wallView: ImageView
    private lateinit var pager: Pager
    private lateinit var dockView: LinearLayout
    private lateinit var pill: PillView
    private lateinit var doneBtn: TextView
    private var overlay: View? = null
    private var editMode = false
    private val widgets = mutableListOf<WidgetView>()
    private var batteryLevel = 100; private var charging = false

    // ページ：0=今日、1..n=ホーム、n+1=App ライブラリ
    private var homePages = 1
    private val firstHome = 1

    // ========================================================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        font = AppFonts.typeface(this, 0)
        Wa.loadAccent(this)
        showLabels = prefs.getBoolean("labels", true)
        showBadges = prefs.getBoolean("badges", true)
        isLight = ThemeClock.isLight(this, prefs.getInt("theme", 2))

        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION

        root = RootLayout(this)
        wallView = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        root.addView(wallView, FrameLayout.LayoutParams(-1, -1))
        pager = Pager(this)
        root.addView(pager, FrameLayout.LayoutParams(-1, -1))

        dockView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(12), dp(10), dp(12))
        }
        root.addView(dockView, FrameLayout.LayoutParams(-1, dp(96), Gravity.BOTTOM).apply {
            setMargins(dp(12), 0, dp(12), navH + dp(8))
        })
        pill = PillView(this).apply { setOnClickListener { openSpotlight() } }
        root.addView(pill, FrameLayout.LayoutParams(dp(110), dp(34), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = navH + dp(8) + dp(96) + dp(12)
        })
        doneBtn = TextView(this).apply {
            text = "完了"; textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setTypeface(font, Typeface.BOLD); visibility = View.GONE
            setPadding(dp(18), dp(7), dp(18), dp(7))
            setOnClickListener { setEdit(false) }
        }
        root.addView(doneBtn, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            setMargins(0, statusH + dp(6), dp(14), 0)
        })
        setContentView(root)

        pager.onPageChanged = { pill.showDots(it - firstHome, homePages) }
        pager.onScrollFraction = { f -> updateChrome(f) }
        pager.onPullDown = { if (!editMode) openSpotlight() }

        root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.width > 0 && (v.width != lastW || v.height != lastH)) { lastW = v.width; lastH = v.height; applyWallpaper(); buildAll() }
        }
        NotificationService.onChange = { runOnUiThread { if (showBadges && overlay == null && !root.dragging) buildAll() } }
        la.registerCallback(appsCallback, main)
        loadApps()
    }
    private var lastW = 0; private var lastH = 0

    override fun onDestroy() {
        super.onDestroy()
        try { la.unregisterCallback(appsCallback) } catch (e: Exception) {}
        NotificationService.onChange = null
    }

    // アプリが入った・消えた・更新された
    private val appsCallback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(p: String?, u: UserHandle?) = loadApps()
        override fun onPackageAdded(p: String?, u: UserHandle?) = loadApps()
        override fun onPackageChanged(p: String?, u: UserHandle?) = loadApps()
        override fun onPackagesAvailable(p: Array<out String>?, u: UserHandle?, r: Boolean) = loadApps()
        override fun onPackagesUnavailable(p: Array<out String>?, u: UserHandle?, r: Boolean) = loadApps()
    }

    private val tick = object : Runnable {
        override fun run() {
            widgets.forEach { it.invalidate() }
            val mode = prefs.getInt("theme", 2)
            if (mode == 2 && ThemeClock.isLight(this@MainActivity, 2) != isLight) applyTheme()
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
        }
    }

    override fun onResume() {
        super.onResume()
        registerReceiver(batteryRx, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        main.post(tick)
        zoomView?.let { root.removeView(it) }; zoomView = null
        // アプリから戻ったとき：ホームが少し大きいところから、すっと元の大きさに（iPhone の戻り方）
        if (returning) {
            returning = false
            pager.scaleX = 1.08f; pager.scaleY = 1.08f; pager.alpha = 0.4f
            pager.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(300)
                .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
        }
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(batteryRx) } catch (e: Exception) {}
        main.removeCallbacks(tick)
    }

    // ホームボタン：検索やメニューを閉じる → 編集をやめる → 最初のホームへ
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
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
            else -> pager.snapTo(firstHome)
        }
    }

    // ========================================================
    // アプリの読み込み（アイコンは時間がかかるので別スレッドで）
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
                map[key] = App(key, info.label.toString(), info.componentName.packageName, info.componentName, bmp,
                    if (android.os.Build.VERSION.SDK_INT >= 26) ai.category else -1, inst)
            }
            map[SETTINGS_KEY] = App(SETTINGS_KEY, "ホーム設定", packageName, null,
                Ios.glyphIcon(iconPx, Color.parseColor("#A2A2A8"), Color.parseColor("#6E6E73")) { c, s -> Ios.gear(c, s) }, -1, 0L)
            main.post {
                apps.clear(); apps.putAll(map)
                restoreLayout()
                buildAll()
            }
        }
    }

    // 並び順を読み込み、新しいアプリは後ろへ、消えたアプリは外す
    private fun restoreLayout() {
        val first = !prefs.contains("order")
        order.clear(); dock.clear(); hidden.clear()
        prefs.getString("order", "")!!.split("\n").filter { it in apps }.forEach { order.add(it) }
        prefs.getString("dock", "")!!.split("\n").filter { it in apps }.forEach { dock.add(it) }
        prefs.getString("hidden", "")!!.split("\n").filter { it in apps }.forEach { hidden.add(it) }
        if (first) {
            // はじめて：ドックに 電話・メッセージ・ブラウザ・カメラ
            for (k in defaultDock()) if (k in apps && k !in dock && dock.size < 4) dock.add(k)
        }
        val rest = apps.keys.filter { it !in order && it !in dock && it !in hidden }
            .sortedBy { if (it == SETTINGS_KEY) "￿" else apps[it]!!.label.lowercase() }
        order.addAll(rest)
        saveLayout()
    }

    private fun defaultDock(): List<String> {
        fun keyFor(i: Intent): String? {
            return try {
                val ri = packageManager.resolveActivity(i, 0) ?: return null
                val pkg = ri.activityInfo?.packageName ?: return null
                apps.keys.firstOrNull { apps[it]!!.pkg == pkg }
            } catch (e: Exception) { null }
        }
        return listOfNotNull(
            keyFor(Intent(Intent.ACTION_DIAL)),
            keyFor(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING)),
            keyFor(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.apple.com"))),
            keyFor(Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)))
    }

    private fun saveLayout() {
        prefs.edit().putString("order", order.joinToString("\n")).putString("dock", dock.joinToString("\n"))
            .putString("hidden", hidden.joinToString("\n")).apply()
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
    }

    private fun applyTheme() {
        isLight = ThemeClock.isLight(this, prefs.getInt("theme", 2))
        applyWallpaper()
        buildAll()
    }

    // ページ位置に合わせて、ドックと検索ボタンを出し入れ（今日・App ライブラリでは隠す）
    private fun updateChrome(f: Float) {
        val lib = (homePages + 1).toFloat()
        val a = when {
            f < firstHome -> (f - (firstHome - 1)).coerceIn(0f, 1f)
            f > homePages -> (lib - f).coerceIn(0f, 1f)
            else -> 1f
        }
        dockView.alpha = a; pill.alpha = a
        dockView.translationY = (1 - a) * dp(40)
        dockView.visibility = if (a < 0.02f) View.INVISIBLE else View.VISIBLE
        pill.visibility = dockView.visibility
    }

    // ========================================================
    // ページを作る
    private fun buildAll() {
        if (root.width == 0 || apps.isEmpty()) return
        val keep = pager.current
        pager.removeAllViews()
        widgets.clear()
        val visible = order.filter { it in apps && it !in hidden }
        val firstCap = 16; val cap = 24
        homePages = if (visible.size <= firstCap) 1 else 1 + (visible.size - firstCap + cap - 1) / cap
        if (editMode) homePages += 1   // 編集中は空のページを1つ足す（そこへ移せる）
        pager.addView(buildToday())
        var idx = 0
        for (p in 0 until homePages) {
            val n = if (p == 0) firstCap else cap
            val keys = visible.subList(minOf(idx, visible.size), minOf(idx + n, visible.size))
            pager.addView(buildHomePage(p, keys, idx))
            idx += n
        }
        pager.addView(buildLibrary())
        buildDock()
        pager.snapTo(if (keep == 0 && lastW == root.width && pager.childCount > 0 && firstBuildDone) 0 else keep.coerceIn(firstHome, homePages + 1).let { if (!firstBuildDone) firstHome else it }, false)
        firstBuildDone = true
        updateChrome(pager.current.toFloat())
        pill.showDots(pager.current - firstHome, homePages, quiet = true)
    }
    private var firstBuildDone = false

    // ホームの1マスの大きさ
    private fun cellW() = root.width / 4
    private fun gridTop() = statusH + dp(14)
    private fun gridBottom() = root.height - (navH + dp(8) + dp(96) + dp(12) + dp(34) + dp(10))
    private fun cellH() = (gridBottom() - gridTop()) / 6

    private fun buildHomePage(p: Int, keys: List<String>, startIndex: Int): View {
        val page = FrameLayout(this)
        page.setOnLongClickListener { if (!editMode) { page.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); setEdit(true) }; true }
        page.setOnClickListener { if (editMode) setEdit(false) }
        val cw = cellW(); val ch = cellH(); val top = gridTop()
        var slot = 0
        if (p == 0) {
            // 最初のページの上2段：ウィジェット（カレンダー・バッテリー）
            val ws = listOf(CalendarWidget(this), BatteryWidget(this).apply { level = batteryLevel; charging = this@MainActivity.charging })
            ws.forEachIndexed { i, w ->
                w.light = isLight; w.font = font; widgets.add(w)
                val box = FrameLayout(this)
                box.addView(w, FrameLayout.LayoutParams(-1, -1))
                box.setOnClickListener {
                    if (editMode) return@setOnClickListener
                    if (i == 0) safeStart(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR))
                    else safeStart(Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
                }
                box.setOnLongClickListener { if (!editMode) setEdit(true); true }
                page.addView(box, FrameLayout.LayoutParams(cw * 2 - dp(28), ch * 2 - dp(22)).apply {
                    leftMargin = i * cw * 2 + dp(14); topMargin = top + dp(4)
                })
                box.post { box.background = Glass.Panel(box, root, dpf(24f)) }
            }
            slot = 8
        }
        keys.forEachIndexed { i, k ->
            val s = slot + i
            val cell = appCell(k, label = true)
            page.addView(cell, FrameLayout.LayoutParams(cw, ch).apply {
                leftMargin = (s % 4) * cw; topMargin = top + (s / 4) * ch
            })
        }
        return page
    }

    private fun buildDock() {
        dockView.removeAllViews()
        dockView.post { dockView.background = Glass.Panel(dockView, root, dpf(34f)) }
        for (k in dock) if (k in apps) dockView.addView(appCell(k, label = false), LinearLayout.LayoutParams(0, -1, 1f))
        // 空きは見えない枠（ドラッグで入れられる）
        repeat(4 - dockView.childCount) { dockView.addView(View(this), LinearLayout.LayoutParams(0, -1, 1f)) }
    }

    // アプリ1つ分：アイコン（＋通知の数）＋白い名前。編集中は揺れて、左上に「−」
    private fun appCell(key: String, label: Boolean): View {
        val app = apps[key]!!
        val cell = FrameLayout(this)
        cell.tag = key
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val count = if (showBadges && key != SETTINGS_KEY) NotificationService.counts[app.pkg] ?: 0 else 0
        val bmp = if (count > 0) withBadge(app.icon, count) else app.icon
        val iv = ImageView(this).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_CENTER }
        val pad = dp(8)
        col.addView(iv, LinearLayout.LayoutParams(iconPx + pad * 2, iconPx + pad))
        iv.setPadding(pad, pad, pad, 0)
        if (label && showLabels) col.addView(TextView(this).apply {
            text = app.label; textSize = 11.5f; setTextColor(Color.WHITE); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER
            typeface = font
            setShadowLayer(dpf(3f), 0f, dpf(0.5f), Color.parseColor("#59000000"))
            setPadding(dp(4), dp(4), dp(4), 0)
        }, LinearLayout.LayoutParams(-1, -2))
        cell.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(2) })

        if (editMode) {
            // 揺れる
            ObjectAnimator.ofFloat(col, "rotation", -1.8f, 1.8f).apply {
                duration = 120L + (abs(key.hashCode()) % 40); repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; start()
            }
            // 左上の「−」：ホームから取り除く（App ライブラリには残る）
            if (key != SETTINGS_KEY) cell.addView(TextView(this).apply {
                text = "−"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(Color.BLACK)
                setTypeface(typeface, Typeface.BOLD)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#E5E5EA")) }
                setOnClickListener { removeFromHome(key) }
            }, FrameLayout.LayoutParams(dp(24), dp(24)).apply { leftMargin = dp(4) })
            cell.setOnTouchListener(editTouch(key, cell))
        } else {
            iv.setOnClickListener { launch(key, iv) }
            iv.setOnLongClickListener { iv.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); showContextMenu(key, iv); true }
            iv.setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.92f).scaleY(0.92f).alpha(0.75f).setDuration(90).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140).start()
                }
                false
            }
        }
        return cell
    }

    private fun withBadge(src: Bitmap, count: Int): Bitmap {
        val pad = dp(8)
        val b = Bitmap.createBitmap(src.width + pad, src.height + pad, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawBitmap(src, 0f, pad.toFloat(), null)
        Ios.badge(c, src.width.toFloat(), pad.toFloat(), count, resources.displayMetrics.density)
        return b
    }

    // ========================================================
    // 起動：アイコンが角丸のまま画面いっぱいに広がってからアプリを開く
    private var zoomView: View? = null
    private var returning = false

    private fun launch(key: String, from: View?) {
        if (key == SETTINGS_KEY) { openSettings(); return }
        val app = apps[key] ?: return
        prefs.edit().putInt("cnt_$key", prefs.getInt("cnt_$key", 0) + 1).apply()
        val start = {
            try {
                val r = Rect(); from?.getGlobalVisibleRect(r)
                val opts = if (from != null) android.app.ActivityOptions.makeCustomAnimation(this, R.anim.iori_open_rise, R.anim.iori_hold).toBundle() else null
                la.startMainActivity(app.comp, me, r, opts)
                returning = true
            } catch (e: Exception) {
                zoomView?.let { root.removeView(it) }; zoomView = null
                Toast.makeText(this, "開けませんでした", Toast.LENGTH_SHORT).show()
            }
        }
        if (from == null) { start(); return }
        val a = IntArray(2); from.getLocationInWindow(a)
        val b = IntArray(2); root.getLocationInWindow(b)
        val sr = RectF((a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat(), (a[0] - b[0] + from.width).toFloat(), (a[1] - b[1] + from.height).toFloat())
        val icon = app.icon
        val z = object : View(this) {
            var k = 0f
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            override fun onDraw(c: Canvas) {
                val w = width.toFloat(); val h = height.toFloat()
                val l = sr.left * (1 - k); val t = sr.top * (1 - k)
                val r = sr.right + (w - sr.right) * k; val bt = sr.bottom + (h - sr.bottom) * k
                val rad = dpf(14f + 30f * k)
                p.color = if (isLight) Color.WHITE else Color.parseColor("#1C1C1E")
                c.drawRoundRect(l, t, r, bt, rad, rad, p)
                // 最初はアイコンの絵、広がるにつれて消える
                p.alpha = ((1 - k * 1.6f).coerceIn(0f, 1f) * 255).toInt()
                c.drawBitmap(icon, null, RectF(l, t, l + (r - l), t + (r - l)).apply {
                    val s = minOf(r - l, bt - t); set((l + r - s) / 2, (t + bt - s) / 2, (l + r + s) / 2, (t + bt + s) / 2)
                }, p)
                p.alpha = 255
            }
        }
        zoomView = z
        root.addView(z, FrameLayout.LayoutParams(-1, -1))
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260; interpolator = android.view.animation.DecelerateInterpolator(1.8f)
            addUpdateListener { z.k = it.animatedValue as Float; z.invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { start() }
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
    // 編集モード（アイコンが揺れる）
    private fun setEdit(on: Boolean) {
        if (editMode == on) return
        editMode = on
        doneBtn.visibility = if (on) View.VISIBLE else View.GONE
        doneBtn.post { doneBtn.background = Glass.Panel(doneBtn, root, dpf(20f)) }
        if (!on) { saveLayout() }
        buildAll()
    }

    private fun removeFromHome(key: String) {
        order.remove(key); dock.remove(key); hidden.add(key)
        saveLayout(); buildAll()
    }

    // 編集中のアイコン：少し動かすとドラッグ開始。指の場所に合わせて並べ替える
    private fun editTouch(key: String, cell: View): View.OnTouchListener {
        var dx = 0f; var dy = 0f
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(e.rawX - dx) + abs(e.rawY - dy) > dp(10)) startDrag(key, cell, e)
                    true
                }
                MotionEvent.ACTION_UP -> { if (abs(e.rawX - dx) + abs(e.rawY - dy) < dp(10)) setEdit(false); true }
                else -> true
            }
        }
    }

    private var dragKey: String? = null
    private var dragView: ImageView? = null
    private var edgeSince = 0L

    private fun startDrag(key: String, cell: View, e: MotionEvent) {
        if (dragKey != null) return
        dragKey = key
        pager.locked = true
        cell.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val iv = ImageView(this).apply {
            setImageBitmap(apps[key]!!.icon); scaleX = 1.12f; scaleY = 1.12f; alpha = 0.95f; elevation = dpf(12f)
        }
        dragView = iv
        root.addView(iv, FrameLayout.LayoutParams(iconPx, iconPx))
        moveDragView(e)
        cell.visibility = View.INVISIBLE
        root.dragging = true
        root.dragHandler = { ev -> onDragEvent(ev) }
    }

    private fun moveDragView(e: MotionEvent) {
        val b = IntArray(2); root.getLocationOnScreen(b)
        dragView?.x = e.rawX - b[0] - iconPx / 2f
        dragView?.y = e.rawY - b[1] - iconPx / 2f
    }

    private fun onDragEvent(e: MotionEvent): Boolean {
        val key = dragKey ?: return false
        val b = IntArray(2); root.getLocationOnScreen(b)
        val x = e.rawX - b[0]; val y = e.rawY - b[1]
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                moveDragView(e)
                // 端で止めると、となりのページへ
                val edge = x < dp(26) || x > root.width - dp(26)
                if (edge) {
                    if (edgeSince == 0L) edgeSince = System.currentTimeMillis()
                    else if (System.currentTimeMillis() - edgeSince > 550) {
                        val np = pager.current + if (x < dp(26)) -1 else 1
                        if (np in firstHome..homePages) pager.snapTo(np)
                        edgeSince = 0L
                    }
                } else edgeSince = 0L
                placeDragged(key, x, y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragView?.let { root.removeView(it) }; dragView = null
                dragKey = null; root.dragHandler = null; root.dragging = false; pager.locked = false
                saveLayout(); buildAll()
            }
        }
        return true
    }

    // 指の場所に入れる（ドックの上ならドック、それ以外は今のページのそのマス）
    private fun placeDragged(key: String, x: Float, y: Float) {
        val dockTop = root.height - (navH + dp(8) + dp(96))
        if (y > dockTop) {
            val slot = ((x - dp(12)) / ((root.width - dp(24)) / 4f)).toInt().coerceIn(0, 3)
            if (key in dock) {
                val cur = dock.indexOf(key)
                val t = slot.coerceAtMost(dock.size - 1)
                if (t != cur) { dock.removeAt(cur); dock.add(t, key); buildDock() }
            } else if (dock.size < 4) {
                order.remove(key); dock.add(slot.coerceAtMost(dock.size), key); rebuildKeepingDrag()
            }
            return
        }
        val p = pager.current - firstHome
        if (p < 0 || p >= homePages) return
        val top = gridTop()
        if (y < top || y > gridBottom()) return
        var s = ((y - top) / cellH()).toInt() * 4 + (x / cellW()).toInt().coerceIn(0, 3)
        if (p == 0) s -= 8
        if (s < 0) return
        val visible = order.filter { it in apps && it !in hidden }
        val base = if (p == 0) 0 else 16 + (p - 1) * 24
        val targetVisibleIdx = (base + s).coerceAtMost(visible.size - if (key in order) 1 else 0)
        val fromDock = key in dock
        val curIdx = visible.indexOf(key)
        if (!fromDock && curIdx == targetVisibleIdx) return
        if (fromDock) dock.remove(key)
        order.remove(key)
        val v2 = order.filter { it in apps && it !in hidden }
        val anchor = v2.getOrNull(targetVisibleIdx)
        if (anchor == null) order.add(key) else order.add(order.indexOf(anchor), key)
        rebuildKeepingDrag()
    }

    private fun rebuildKeepingDrag() {
        val k = dragKey
        buildAll()
        // 作り直した中の、ドラッグ中のアイコンは隠しておく
        fun hide(v: View) {
            if (v.tag == k) v.visibility = View.INVISIBLE
            if (v is ViewGroup) for (i in 0 until v.childCount) hide(v.getChildAt(i))
        }
        hide(pager); hide(dockView)
    }

    // ========================================================
    // 長押しメニュー（iPhone の、すりガラスのメニュー）
    private fun showContextMenu(key: String, anchor: View) {
        val app = apps[key] ?: return
        val dim = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#4D000000"))
            setOnClickListener { closeOverlay() }
        }
        val menu = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipToOutline = true }
        fun item(t: String, red: Boolean = false, act: () -> Unit) {
            if (menu.childCount > 0) menu.addView(View(this).apply { setBackgroundColor(if (isLight) Color.parseColor("#33000000") else Color.parseColor("#33FFFFFF")) },
                LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)))
            menu.addView(TextView(this).apply {
                text = t; textSize = 16f; typeface = font
                setTextColor(if (red) Color.parseColor("#FF3B30") else (if (isLight) Color.BLACK else Color.WHITE))
                setPadding(dp(16), dp(13), dp(16), dp(13))
                setOnClickListener { closeOverlay(); act() }
            })
        }
        item("ホーム画面を編集") { setEdit(true) }
        if (key != SETTINGS_KEY) {
            item("Appの情報") { try { la.startAppDetailsActivity(app.comp, me, null, null) } catch (e: Exception) {} }
            if (key in dock || key in order) item("ホーム画面から取り除く") { removeFromHome(key) }
            item("Appを削除", red = true) { safeStart(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}"))) }
        }
        val a = IntArray(2); anchor.getLocationInWindow(a)
        val b = IntArray(2); root.getLocationInWindow(b)
        val ay = a[1] - b[1]; val ax = a[0] - b[0]
        val mw = dp(250)
        val lp = FrameLayout.LayoutParams(mw, -2)
        lp.leftMargin = (ax + anchor.width / 2 - mw / 2).coerceIn(dp(12), root.width - mw - dp(12))
        // 下に空きがあれば下、なければ上
        if (ay + anchor.height + dp(220) < root.height) lp.topMargin = ay + anchor.height + dp(6)
        else lp.topMargin = maxOf(statusH, ay - dp(220))
        // 長押ししたアイコンを、メニューの上に浮かせて見せる
        val iconCopy = ImageView(this).apply { setImageBitmap(app.icon) }
        dim.addView(iconCopy, FrameLayout.LayoutParams(iconPx, iconPx).apply {
            leftMargin = ax + (anchor.width - iconPx) / 2; topMargin = ay + dp(8)
        })
        dim.addView(menu, lp)
        showOverlay(dim)
        menu.post { menu.background = Glass.Panel(menu, root, dpf(14f)).also { Glass.level = maxOf(Glass.level, 1) } }
        menu.scaleX = 0.85f; menu.scaleY = 0.85f; menu.alpha = 0f
        menu.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(180).start()
    }

    private fun showOverlay(v: View) {
        closeOverlay()
        overlay = v
        root.addView(v, FrameLayout.LayoutParams(-1, -1))
        v.alpha = 0f; v.animate().alpha(1f).setDuration(160).start()
    }

    private fun closeOverlay() {
        val v = overlay ?: return
        overlay = null
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        v.animate().alpha(0f).setDuration(140).withEndAction { root.removeView(v) }.start()
    }

    // ========================================================
    // 検索（下スワイプ・検索ボタン）
    private fun openSpotlight(fromLibrary: Boolean = false) {
        val fl = FrameLayout(this)
        fl.setBackgroundColor(if (isLight) Color.parseColor("#59FFFFFF") else Color.parseColor("#80000000"))
        val bgGlass = View(this)
        fl.addView(bgGlass, FrameLayout.LayoutParams(-1, -1))
        bgGlass.post { bgGlass.background = Glass.Panel(bgGlass, root, 0f) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), statusH + dp(10), dp(14), 0) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val field = EditText(this).apply {
            hint = if (fromLibrary) "App ライブラリ" else "検索"; textSize = 17f; typeface = font
            setSingleLine(true); imeOptions = EditorInfo.IME_ACTION_GO
            val ink = if (isLight) Color.BLACK else Color.WHITE
            setTextColor(ink); setHintTextColor(if (isLight) Color.parseColor("#8A8A8E") else Color.parseColor("#98989F"))
            setPadding(dp(38), dp(9), dp(12), dp(9))
            background = object : android.graphics.drawable.Drawable() {
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun draw(c: Canvas) {
                    p.color = if (isLight) Color.parseColor("#1F767680") else Color.parseColor("#3D767680")
                    val r = RectF(bounds); c.drawRoundRect(r, r.height() / 2, r.height() / 2, p)
                    Ios.magnifier(c, dpf(12f), r.centerY() - dpf(8f), dpf(16f), if (isLight) Color.parseColor("#8A8A8E") else Color.parseColor("#98989F"))
                }
                override fun setAlpha(a: Int) {}
                override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
                @Deprecated("Deprecated in Java")
                override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
            }
        }
        bar.addView(field, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(TextView(this).apply {
            text = "キャンセル"; textSize = 17f; setTextColor(Wa.accent); typeface = font
            setPadding(dp(12), dp(8), dp(4), dp(8)); setOnClickListener { closeOverlay() }
        })
        col.addView(bar)
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sc = ScrollView(this).apply { addView(results); isVerticalScrollBarEnabled = false }
        col.addView(sc, LinearLayout.LayoutParams(-1, -1).apply { topMargin = dp(14) })
        fl.addView(col, FrameLayout.LayoutParams(-1, -1))

        fun render(q: String) {
            results.removeAllViews()
            val all = apps.values.sortedBy { it.label.lowercase() }
            val hits = if (q.isBlank()) apps.values.sortedByDescending { prefs.getInt("cnt_${it.key}", 0) }.take(8)
                else all.filter { it.label.lowercase().contains(q.lowercase()) }
            results.addView(sectionTitle(if (q.isBlank()) "Siri からの提案" else "App"))
            val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            hits.chunked(4).forEach { row ->
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.forEach { a ->
                    val c = smallCell(a) { closeOverlay(); launch(a.key, null) }
                    r.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
                }
                repeat(4 - row.size) { r.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
                grid.addView(r)
            }
            results.addView(grid)
            if (q.isNotBlank()) {
                results.addView(sectionTitle("Web"))
                results.addView(TextView(this).apply {
                    text = "「$q」をWebで検索"; textSize = 16f; typeface = font
                    setTextColor(if (isLight) Color.BLACK else Color.WHITE)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    background = GradientDrawable().apply { cornerRadius = dpf(12f); setColor(if (isLight) Color.parseColor("#99FFFFFF") else Color.parseColor("#661C1C1E")) }
                    setOnClickListener { closeOverlay(); safeStart(Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, q)) }
                })
            }
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = render(s?.toString() ?: "")
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        field.setOnEditorActionListener { _, _, _ ->
            val q = field.text.toString()
            val first = apps.values.sortedBy { it.label.lowercase() }.firstOrNull { it.label.lowercase().contains(q.lowercase()) }
            if (first != null) { closeOverlay(); launch(first.key, null) }
            true
        }
        render("")
        showOverlay(fl)
        col.translationY = -dpf(30f)
        col.animate().translationY(0f).setDuration(220).start()
        field.requestFocus()
        field.postDelayed({ (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, 0) }, 120)
    }

    private fun sectionTitle(t: String) = TextView(this).apply {
        text = t; textSize = 15f; setTypeface(font, Typeface.BOLD)
        setTextColor(if (isLight) Color.parseColor("#3C3C43") else Color.WHITE)
        setPadding(dp(4), dp(14), dp(4), dp(8))
    }

    // 検索やフォルダの中の小さめのアプリ
    private fun smallCell(a: App, onTap: () -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(6), 0, dp(10))
        addView(ImageView(this@MainActivity).apply { setImageBitmap(a.icon) }, LinearLayout.LayoutParams(dp(56), dp(56)))
        addView(TextView(this@MainActivity).apply {
            text = a.label; textSize = 11f; maxLines = 1; gravity = Gravity.CENTER; typeface = font
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(if (isLight) Color.BLACK else Color.WHITE)
            setPadding(dp(2), dp(4), dp(2), 0)
        }, LinearLayout.LayoutParams(-1, -2))
        setOnClickListener { onTap() }
    }

    // ========================================================
    // 今日（左のページ）：検索と、大きめのウィジェット
    private fun buildToday(): View {
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), statusH + dp(10), dp(14), navH + dp(30)) }
        sc.addView(col)
        val search = PillView(this).apply { wide = true; setOnClickListener { openSpotlight() } }
        col.addView(search, LinearLayout.LayoutParams(-1, dp(40)))
        search.post { search.background = Glass.Panel(search, root, dpf(20f)) }
        fun widgetBox(w: WidgetView, h: Int, onTap: () -> Unit): FrameLayout {
            w.light = isLight; w.font = font; widgets.add(w)
            return FrameLayout(this).apply {
                addView(w, FrameLayout.LayoutParams(-1, -1))
                setOnClickListener { onTap() }
                post { background = Glass.Panel(this, root, dpf(24f)) }
            }
        }
        col.addView(widgetBox(ClockWidget(this), 170) { safeStart(Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)) },
            LinearLayout.LayoutParams(-1, dp(170)).apply { topMargin = dp(16) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(widgetBox(CalendarWidget(this), 160) { safeStart(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)) },
            LinearLayout.LayoutParams(0, dp(160), 1f).apply { rightMargin = dp(8) })
        row.addView(widgetBox(BatteryWidget(this).apply { level = batteryLevel; charging = this@MainActivity.charging }, 160) { safeStart(Intent(Intent.ACTION_POWER_USAGE_SUMMARY)) },
            LinearLayout.LayoutParams(0, dp(160), 1f).apply { leftMargin = dp(8) })
        col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        col.addView(TextView(this).apply {
            text = "編集"; textSize = 14f; gravity = Gravity.CENTER; typeface = font
            setTextColor(Color.WHITE); setPadding(dp(18), dp(8), dp(18), dp(8))
            setOnClickListener { openSettings() }
            post { background = Glass.Panel(this, root, dpf(18f)) }
        }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(22) })
        return sc
    }

    // ========================================================
    // App ライブラリ（右の端のページ）：カテゴリごとのフォルダ
    private fun buildLibrary(): View {
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), statusH + dp(10), dp(18), navH + dp(30)) }
        sc.addView(col)
        val search = PillView(this).apply { wide = true; label = "App ライブラリ"; setOnClickListener { openSpotlight(true) } }
        col.addView(search, LinearLayout.LayoutParams(-1, dp(40)))
        search.post { search.background = Glass.Panel(search, root, dpf(20f)) }

        val list = apps.values.filter { it.key != SETTINGS_KEY }
        val groups = LinkedHashMap<String, List<App>>()
        groups["提案"] = list.sortedByDescending { prefs.getInt("cnt_${it.key}", 0) }.take(4)
        groups["最近追加した項目"] = list.sortedByDescending { it.installed }.take(8)
        fun cat(a: App) = when (a.category) {
            ApplicationInfo.CATEGORY_SOCIAL -> "ソーシャル"
            ApplicationInfo.CATEGORY_GAME, ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO -> "エンターテインメント"
            ApplicationInfo.CATEGORY_IMAGE -> "写真とビデオ"
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> "仕事効率化"
            ApplicationInfo.CATEGORY_NEWS -> "情報と読書"
            ApplicationInfo.CATEGORY_MAPS -> "ナビゲーション"
            else -> "ユーティリティ"
        }
        list.groupBy { cat(it) }.toSortedMap(compareBy { if (it == "ユーティリティ") "￿" else it }).forEach { (k, v) ->
            groups[k] = v.sortedBy { it.label.lowercase() }
        }
        val names = groups.keys.toList()
        names.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { n -> row.addView(folder(n, groups[n]!!), LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(6), 0, dp(6), 0) }) }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        }
        return sc
    }

    // フォルダ：すりガラスの板に 2×2。4つより多いときは、右下が小さい4つ（押すと全部を開く）
    private fun folder(name: String, list: List<App>): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        val more = list.size > 4
        for (r in 0 until 2) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 2) {
                val i = r * 2 + c
                val v: View = if (more && i == 3) {
                    // 小さい4つ
                    val g = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setOnClickListener { openFolder(name, list) } }
                    for (rr in 0 until 2) {
                        val l2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        for (cc in 0 until 2) {
                            val a = list.getOrNull(3 + rr * 2 + cc)
                            l2.addView(ImageView(this).apply { a?.let { setImageBitmap(it.icon) }; setPadding(dp(2), dp(2), dp(2), dp(2)) },
                                LinearLayout.LayoutParams(0, dp(30), 1f))
                        }
                        g.addView(l2)
                    }
                    g
                } else {
                    val a = list.getOrNull(i)
                    ImageView(this).apply {
                        if (a != null) { setImageBitmap(a.icon); setOnClickListener { launch(a.key, this) } }
                        setPadding(dp(4), dp(4), dp(4), dp(4))
                    }
                }
                line.addView(v, LinearLayout.LayoutParams(0, dp(64), 1f))
            }
            card.addView(line)
        }
        card.post { card.background = Glass.Panel(card, root, dpf(24f)) }
        box.addView(card, LinearLayout.LayoutParams(-1, -2))
        box.addView(TextView(this).apply {
            text = name; textSize = 12f; setTextColor(Color.WHITE); typeface = font; gravity = Gravity.CENTER
            setShadowLayer(dpf(3f), 0f, dpf(0.5f), Color.parseColor("#59000000"))
            setPadding(0, dp(6), 0, 0)
            setOnClickListener { openFolder(name, list) }
        })
        return box
    }

    private fun openFolder(name: String, list: List<App>) {
        val fl = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#4D000000")); setOnClickListener { closeOverlay() } }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)); isClickable = true }
        col.addView(TextView(this).apply {
            text = name; textSize = 26f; setTypeface(font, Typeface.BOLD); setTextColor(Color.WHITE)
            setPadding(dp(6), 0, 0, dp(12))
        })
        val sc = ScrollView(this)
        val g = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.chunked(4).forEach { row ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { a -> r.addView(smallCell(a) { closeOverlay(); launch(a.key, null) }.also {
                (it as LinearLayout).getChildAt(1).let { t -> (t as TextView).setTextColor(Color.WHITE) } }, LinearLayout.LayoutParams(0, -2, 1f)) }
            repeat(4 - row.size) { r.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
            g.addView(r)
        }
        sc.addView(g)
        col.addView(sc, LinearLayout.LayoutParams(-1, -2))
        fl.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { setMargins(dp(18), 0, dp(18), 0) })
        col.post { col.background = Glass.Panel(col, root, dpf(36f)) }
        showOverlay(fl)
        col.scaleX = 0.8f; col.scaleY = 0.8f
        col.animate().scaleX(1f).scaleY(1f).setDuration(220).start()
    }

    // ========================================================
    // ホーム設定（iPhone の「設定」アプリ風）
    private fun openSettings() {
        val d = Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        val bg = if (isLight) Color.parseColor("#F2F2F7") else Color.BLACK
        val card = if (isLight) Color.WHITE else Color.parseColor("#1C1C1E")
        val ink = if (isLight) Color.BLACK else Color.WHITE
        val sub = if (isLight) Color.parseColor("#8A8A8E") else Color.parseColor("#98989F")
        val line = if (isLight) Color.parseColor("#C6C6C8") else Color.parseColor("#38383A")
        val sc = ScrollView(this).apply { setBackgroundColor(bg) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), statusH + dp(8), dp(16), navH + dp(40)) }
        sc.addView(col)
        fun rebuild() { d.dismiss(); openSettings() }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(TextView(this).apply {
            text = "完了"; textSize = 17f; setTypeface(font, Typeface.BOLD); setTextColor(Wa.accent)
            setPadding(dp(12), dp(6), dp(4), dp(6)); setOnClickListener { d.dismiss() }
        })
        col.addView(bar)
        col.addView(TextView(this).apply { text = "ホーム設定"; textSize = 32f; setTypeface(font, Typeface.BOLD); setTextColor(ink); setPadding(dp(4), dp(4), 0, dp(6)) })
        var cur: LinearLayout = col
        fun group(title: String) {
            col.addView(TextView(this).apply { text = title; textSize = 13f; setTextColor(sub); typeface = font; setPadding(dp(16), dp(24), dp(16), dp(7)) })
            cur = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply { cornerRadius = dpf(12f); setColor(card) }
            }
            col.addView(cur)
        }
        fun footer(t: String) = col.addView(TextView(this).apply { text = t; textSize = 13f; setTextColor(sub); typeface = font; setPadding(dp(16), dp(6), dp(16), 0) })
        fun sep() { if (cur.childCount > 0) cur.addView(View(this).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)).apply { leftMargin = dp(16) }) }
        fun row(t: String, value: String = "", color: Int = ink, act: () -> Unit) {
            sep()
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(13), dp(16), dp(13)); setOnClickListener { act() } }
            r.addView(TextView(this).apply { text = t; textSize = 16f; setTextColor(color); typeface = font }, LinearLayout.LayoutParams(0, -2, 1f))
            if (value.isNotEmpty()) r.addView(TextView(this).apply { text = value; textSize = 16f; setTextColor(sub); typeface = font })
            cur.addView(r)
        }
        fun switch(t: String, on: Boolean, act: (Boolean) -> Unit) {
            sep()
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(9), dp(16), dp(9)); setOnClickListener { act(!on) } }
            r.addView(TextView(this).apply { text = t; textSize = 16f; setTextColor(ink); typeface = font }, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(object : View(this) {
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(c: Canvas) {
                    val w = width.toFloat(); val h = height.toFloat()
                    p.color = if (on) Color.parseColor("#34C759") else (if (isLight) Color.parseColor("#E9E9EA") else Color.parseColor("#39393D"))
                    c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, p)
                    p.color = Color.WHITE; c.drawCircle(if (on) w - h / 2 else h / 2, h / 2, h / 2 - dpf(2f), p)
                }
            }, LinearLayout.LayoutParams(dp(51), dp(31)))
            cur.addView(r)
        }
        fun segment(items: List<String>, sel: Int, act: (Int) -> Unit) {
            sep()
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
        segment(ThemeClock.NAMES.let { listOf(it[1], it[0], it[2]) }, when (prefs.getInt("theme", 2)) { 1 -> 0; 0 -> 1; else -> 2 }) {
            prefs.edit().putInt("theme", when (it) { 0 -> 1; 1 -> 0; else -> 2 }).apply(); applyTheme(); rebuild()
        }
        footer("自動は、日の出から日の入りまでライトになります。")

        group("壁紙")
        segment(Glass.PRESET_NAMES, if (prefs.getString("wall_uri", null) != null) -1 else prefs.getInt("wall_preset", 0)) {
            prefs.edit().putInt("wall_preset", it).remove("wall_uri").apply(); applyTheme(); rebuild()
        }
        row("写真から選ぶ…", color = Wa.accent) {
            d.dismiss()
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 41)
        }

        group("ガラス")
        segment(Glass.LEVEL_NAMES, prefs.getInt("glass", 1)) { prefs.edit().putInt("glass", it).apply(); applyTheme(); rebuild() }
        footer("ドック・ウィジェット・フォルダなどのすりガラスの透け具合です。")

        group("ホーム画面")
        switch("App の名前を表示", showLabels) { showLabels = it; prefs.edit().putBoolean("labels", it).apply(); buildAll(); rebuild() }
        switch("通知の数（バッジ）", showBadges) {
            showBadges = it; prefs.edit().putBoolean("badges", it).apply()
            if (it && !Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty().contains(packageName)) {
                safeStart(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
            }
            buildAll(); rebuild()
        }
        row("取り除いたアプリを戻す", value = if (hidden.isEmpty()) "なし" else "${hidden.size}") {
            hidden.clear(); restoreLayout(); buildAll(); rebuild()
        }
        row("ホーム画面のレイアウトをリセット", color = Color.parseColor("#FF3B30")) {
            AlertDialog.Builder(this, if (isLight) R.style.WaDialog_Light else R.style.WaDialog)
                .setTitle("レイアウトをリセットしますか？").setMessage("並び順とドックが最初の状態に戻ります。")
                .setPositiveButton("リセット") { _, _ -> prefs.edit().remove("order").remove("dock").remove("hidden").apply(); restoreLayout(); buildAll(); rebuild() }
                .setNegativeButton("キャンセル", null).show()
        }
        footer("アイコンを長押しすると、メニューや「ホーム画面を編集」が出ます。何もないところを長押しでも編集できます。")

        group("アクセントカラー")
        sep()
        val dots = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(10), dp(12), dp(10), dp(12)) }
        Wa.PICK.forEachIndexed { i, c ->
            dots.addView(View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(c)
                    if (i == Wa.accentIndex) setStroke(dp(3), if (isLight) Color.parseColor("#C7C7CC") else Color.parseColor("#636366"))
                }
                setOnClickListener { Wa.setAccent(i); prefs.edit().putInt(Wa.KEY_ACCENT, i).apply()
                    getSharedPreferences("usage", MODE_PRIVATE).edit().putInt(Wa.KEY_ACCENT, i).apply(); rebuild() }
            }, LinearLayout.LayoutParams(0, dp(26), 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        cur.addView(dots)

        group("情報")
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
        row("バージョン", value = ver) {}
        row("ソフトウェア・アップデート", color = Wa.accent) {
            safeStart(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/shinichitakebuchi-netizen/kooky-hut/releases/latest")))
        }
        row("通知へのアクセス", value = "›") { safeStart(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) }
        footer("Hut は Inter（SIL Open Font License 1.1）を使っています。")

        applyFontTo(col)
        d.setContentView(sc)
        d.window?.apply {
            statusBarColor = bg; navigationBarColor = bg
            @Suppress("DEPRECATION")
            decorView.systemUiVisibility = if (isLight) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
            setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        d.show()
    }

    private fun applyFontTo(v: View) {
        if (v is TextView && v.typeface == null) v.typeface = font
        if (v is ViewGroup) for (i in 0 until v.childCount) applyFontTo(v.getChildAt(i))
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(event)
}

// ドラッグ中は、指の動きを全部ここで受け取る（下のページやアイコンには渡さない）
class RootLayout(context: Context) : FrameLayout(context) {
    var dragHandler: ((MotionEvent) -> Boolean)? = null
    var dragging = false
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = dragHandler != null || super.onInterceptTouchEvent(ev)
    override fun onTouchEvent(event: MotionEvent): Boolean = dragHandler?.invoke(event) ?: super.onTouchEvent(event)
}

// ドックの上の「検索」の丸いボタン。ページをめくった直後は、ページの点に変わる
class PillView(context: Context) : View(context) {
    var wide = false
    var label = "検索"
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var dots = false
    private var page = 0; private var pages = 1
    private val back = Runnable { dots = false; invalidate() }

    init { isClickable = true; post { if (!wide) background = Glass.Panel(this, rootView, height / 2f) } }

    fun showDots(cur: Int, total: Int, quiet: Boolean = false) {
        page = cur; pages = total
        if (quiet || cur < 0 || cur >= total) return
        dots = true; invalidate()
        removeCallbacks(back); postDelayed(back, 1400)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (dots && pages > 1) {
            val gap = 14f * d
            val x0 = w / 2 - (pages - 1) * gap / 2
            for (i in 0 until pages) {
                p.color = if (i == page) Color.WHITE else Color.parseColor("#66FFFFFF")
                c.drawCircle(x0 + i * gap, h / 2, 3.6f * d, p)
            }
            return
        }
        p.color = Color.WHITE
        p.textSize = (if (wide) 16f else 14f) * d
        p.typeface = Typeface.DEFAULT_BOLD
        val tw = p.measureText(label)
        val iconW = 14f * d
        val total = iconW + 6f * d + tw
        val x = if (wide) 14f * d else (w - total) / 2
        Ios.magnifier(c, x, h / 2 - iconW / 2, iconW, Color.WHITE)
        c.drawText(label, x + iconW + 6f * d, h / 2 - (p.descent() + p.ascent()) / 2, p)
    }
}
