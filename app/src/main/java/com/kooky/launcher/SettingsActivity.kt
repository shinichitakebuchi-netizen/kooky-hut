package com.kooky.launcher

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

// ===== ホーム設定：iPhone の「設定」アプリのような画面 =====
// 一覧 → 項目をタップで右から次の画面が出る。左上の「‹ 戻る」かバックで戻る
// 変えた内容は prefs（hut）に書き、rev を増やす。ホームに戻ったときに反映される
class SettingsActivity : Activity() {

    private val prefs by lazy { getSharedPreferences("hut", MODE_PRIVATE) }
    private lateinit var font: Typeface
    private lateinit var host: FrameLayout
    private val stack = mutableListOf<Pair<String, View>>()   // （題名, 画面）
    private var isLight = true
    private val ease = PathInterpolator(0.25f, 0.9f, 0.3f, 1f)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float) = v * resources.displayMetrics.density
    private val statusH by lazy { resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(28) } }
    private val navH by lazy { resources.getIdentifier("navigation_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(16) } }

    private val bg get() = if (isLight) Color.parseColor("#F2F2F7") else Color.BLACK
    private val cardC get() = if (isLight) Color.WHITE else Color.parseColor("#1C1C1E")
    private val ink get() = if (isLight) Color.BLACK else Color.WHITE
    private val sub get() = if (isLight) Color.parseColor("#8A8A8E") else Color.parseColor("#98989F")
    private val line get() = if (isLight) Color.parseColor("#C6C6C8") else Color.parseColor("#38383A")
    private val blue = Color.parseColor("#007AFF")
    private val red = Color.parseColor("#FF3B30")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        font = AppFonts.typeface(this, 0)
        isLight = ThemeClock.isLight(this, prefs.getInt("theme", 2))
        host = FrameLayout(this)
        setContentView(host)
        styleWindow()
        push("設定", buildTop(), animate = false)
    }

    private fun styleWindow() {
        window.decorView.setBackgroundColor(bg)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { c ->
                c.show(WindowInsets.Type.statusBars())
                val f = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                c.setSystemBarsAppearance(if (isLight) f else 0, f)
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or (if (isLight) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0)
        }
    }

    private fun bump() { prefs.edit().putInt("rev", prefs.getInt("rev", 0) + 1).apply() }

    // ---------- 画面の出し入れ ----------
    private fun push(title: String, page: View, animate: Boolean = true) {
        val prev = stack.lastOrNull()?.second
        page.setBackgroundColor(bg)
        host.addView(page, FrameLayout.LayoutParams(-1, -1))
        stack.add(title to page)
        if (animate) {
            val w = host.width.toFloat()
            page.translationX = w
            page.elevation = dpf(8f)
            page.animate().translationX(0f).setDuration(350).setInterpolator(ease).start()
            prev?.animate()?.translationX(-w * 0.3f)?.alpha(0.6f)?.setDuration(350)?.setInterpolator(ease)?.start()
        }
    }

    private fun pop() {
        if (stack.size <= 1) { finish(); return }
        val (_, page) = stack.removeAt(stack.size - 1)
        val prev = stack.last().second
        val w = host.width.toFloat()
        page.animate().translationX(w).setDuration(300).setInterpolator(ease).withEndAction { host.removeView(page) }.start()
        prev.animate().translationX(0f).alpha(1f).setDuration(300).setInterpolator(ease).start()
    }

    // いまの画面を作り直す（値の表示を更新）
    private fun refresh() {
        val titles = stack.map { it.first }
        // 作り直しても、いま見ている位置のまま（＋／−を押しても上に戻らない）
        val scrolls = stack.map { (it.second as? ScrollView)?.scrollY ?: 0 }
        host.removeAllViews(); stack.clear()
        isLight = ThemeClock.isLight(this, prefs.getInt("theme", 2))
        styleWindow()
        for ((i, t) in titles.withIndex()) {
            val v = if (i == 0) buildTop() else pageFor(t) ?: continue
            push(t, v, animate = false)
            val y = scrolls.getOrElse(i) { 0 }
            if (y > 0 && v is ScrollView) v.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    v.viewTreeObserver.removeOnPreDrawListener(this); v.scrollTo(0, y); return true
                }
            })
            if (i < titles.size - 1) { v.translationX = -host.width * 0.3f; v.alpha = 0.6f }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = pop()

    // ---------- 部品 ----------
    private class Page(val scroll: ScrollView, val col: LinearLayout)

    private fun page(title: String, back: String?): Page {
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isClickable = true }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), statusH + dp(6), dp(16), navH + dp(40)) }
        sc.addView(col)
        // ナビゲーションの行
        val nav = FrameLayout(this)
        if (back != null) nav.addView(TextView(this).apply {
            text = "‹ $back"; textSize = 17f; typeface = font; setTextColor(blue); setPadding(0, dp(8), dp(12), dp(8))
            setOnClickListener { pop() }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
        col.addView(nav, LinearLayout.LayoutParams(-1, dp(44)))
        col.addView(TextView(this).apply { text = title; textSize = 32f; setTypeface(font, Typeface.BOLD); setTextColor(ink); setPadding(dp(4), 0, 0, dp(6)) })
        return Page(sc, col)
    }

    private var cur: LinearLayout? = null
    private fun group(p: Page, title: String? = null) {
        if (title != null) p.col.addView(TextView(this).apply { text = title; textSize = 13f; setTextColor(sub); typeface = font; setPadding(dp(16), dp(22), dp(16), dp(7)) })
        else p.col.addView(View(this), LinearLayout.LayoutParams(-1, dp(22)))
        val g = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = dpf(12f); setColor(cardC) }
        }
        p.col.addView(g); cur = g
    }
    private fun footer(p: Page, t: String) = p.col.addView(TextView(this).apply { text = t; textSize = 13f; setTextColor(sub); typeface = font; setPadding(dp(16), dp(6), dp(16), 0) })
    private fun sep(indent: Int) { val g = cur ?: return; if (g.childCount > 0) g.addView(View(this).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)).apply { leftMargin = indent }) }
    private fun pressBg() = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply { setColor(if (isLight) Color.parseColor("#D1D1D6") else Color.parseColor("#3A3A3C")) })
    }

    private fun row(t: String, value: String = "", color: Int = ink, glyph: String? = null, gc: Int = 0, chevron: Boolean = false, act: () -> Unit) {
        sep(if (glyph != null) dp(59) else dp(16))
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(14), dp(10)); minimumHeight = dp(46); background = pressBg(); setOnClickListener { act() } }
        if (glyph != null) r.addView(GlyphBox(this, glyph, gc), LinearLayout.LayoutParams(dp(29), dp(29)).apply { rightMargin = dp(14) })
        r.addView(TextView(this).apply { text = t; textSize = 17f; setTextColor(color); typeface = font }, LinearLayout.LayoutParams(0, -2, 1f))
        if (value.isNotEmpty()) r.addView(TextView(this).apply { text = value; textSize = 17f; setTextColor(sub); typeface = font })
        if (chevron) r.addView(object : View(this) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
            override fun onDraw(c: Canvas) {
                p.color = if (isLight) Color.parseColor("#C4C4C7") else Color.parseColor("#5A5A5E"); p.strokeWidth = dpf(2f)
                val w = width.toFloat(); val h = height.toFloat()
                val path = Path(); path.moveTo(w * 0.35f, h * 0.25f); path.lineTo(w * 0.7f, h * 0.5f); path.lineTo(w * 0.35f, h * 0.75f)
                c.drawPath(path, p)
            }
        }, LinearLayout.LayoutParams(dp(14), dp(20)).apply { leftMargin = dp(8) })
        cur?.addView(r)
    }

    private fun switch(t: String, on: Boolean, glyph: String? = null, gc: Int = 0, act: (Boolean) -> Unit) {
        sep(if (glyph != null) dp(59) else dp(16))
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)); minimumHeight = dp(46); setOnClickListener { act(!on) } }
        if (glyph != null) r.addView(GlyphBox(this, glyph, gc), LinearLayout.LayoutParams(dp(29), dp(29)).apply { rightMargin = dp(14) })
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
        cur?.addView(r)
    }

    private fun segment(items: List<String>, sel: Int, act: (Int) -> Unit) {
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
        cur?.addView(t, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(10), dp(12), dp(10)) })
    }

    // 壁紙の見本（スマホの形の小さな絵）
    private fun thumb(bmp: Bitmap?, selected: Boolean, label: String, onTap: () -> Unit): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setOnClickListener { onTap() } }
        val w = dp(70); val h = (w * 2.1f).toInt()
        box.addView(object : View(this) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            override fun onDraw(c: Canvas) {
                val r = RectF(dpf(3f), dpf(3f), width - dpf(3f), height - dpf(3f))
                val rad = dpf(12f)
                c.save(); val path = Path(); path.addRoundRect(r, rad, rad, Path.Direction.CW); c.clipPath(path)
                if (bmp != null) c.drawBitmap(bmp, null, r, p) else { p.color = Color.GRAY; c.drawRect(r, p) }
                c.restore()
                p.style = Paint.Style.STROKE
                if (selected) { p.color = blue; p.strokeWidth = dpf(3f); c.drawRoundRect(dpf(1.5f), dpf(1.5f), width - dpf(1.5f), height - dpf(1.5f), rad + dpf(2f), rad + dpf(2f), p) }
                else { p.color = line; p.strokeWidth = dpf(1f); c.drawRoundRect(r, rad, rad, p) }
                p.style = Paint.Style.FILL
            }
        }, LinearLayout.LayoutParams(w, h))
        box.addView(TextView(this).apply { text = label; textSize = 12f; typeface = font; setTextColor(if (selected) blue else sub); setPadding(0, dp(6), 0, 0) })
        return box
    }

    // ========================================================
    // 一覧
    private fun buildTop(): View {
        val p = page("設定", null)
        // いちばん上のカード（Hut）
        cur = null
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply { cornerRadius = dpf(12f); setColor(cardC) }
        }
        card.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) }, LinearLayout.LayoutParams(dp(58), dp(58)))
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0)
            addView(TextView(this@SettingsActivity).apply { text = "Hut"; textSize = 21f; setTypeface(font, Typeface.BOLD); setTextColor(ink) })
            addView(TextView(this@SettingsActivity).apply { text = "ホーム画面・壁紙・ウィジェット"; textSize = 13f; typeface = font; setTextColor(sub) })
        })
        p.col.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        group(p)
        row("壁紙", glyph = "photo", gc = Color.parseColor("#32ADE6"), chevron = true) { push("壁紙", buildWallpaper()) }
        row("画面表示と明るさ", glyph = "sun", gc = blue, chevron = true) { push("画面表示と明るさ", buildAppearance()) }
        row("ホーム画面とApp ライブラリ", glyph = "grid", gc = Color.parseColor("#5856D6"), chevron = true) { push("ホーム画面とApp ライブラリ", buildHome()) }
        row("ウィジェット", glyph = "calendar", gc = Color.parseColor("#FF9500"), chevron = true) { push("ウィジェット", buildWidgets()) }
        row("ロック画面", value = if (prefs.getBoolean("lk_on", false)) "オン" else "オフ", glyph = "photo", gc = Color.parseColor("#5856D6"), chevron = true) { push("ロック画面", buildLock()) }
        row("ダイナミックアイランド", value = if (IslandService.running && prefs.getBoolean("island_on", true)) "オン" else "オフ", glyph = "sun", gc = Color.BLACK, chevron = true) { push("ダイナミックアイランド", buildIsland()) }
        row("通知", glyph = "bell", gc = red, chevron = true) { push("通知", buildNotify()) }

        group(p)
        row("一般", glyph = "gear", gc = Color.parseColor("#8E8E93"), chevron = true) { push("一般", buildGeneral()) }
        return p.scroll
    }

    private fun pageFor(t: String): View? = when (t) {
        "壁紙" -> buildWallpaper(); "画面表示と明るさ" -> buildAppearance(); "ホーム画面とApp ライブラリ" -> buildHome()
        "ウィジェット" -> buildWidgets(); "通知" -> buildNotify(); "ロック画面" -> buildLock(); "ダイナミックアイランド" -> buildIsland(); "一般" -> buildGeneral(); "情報" -> buildInfo(); else -> null
    }

    // ---------- 壁紙 ----------
    private fun buildWallpaper(): View {
        val p = page("壁紙", "設定")
        group(p, "プリセット")
        val photo = prefs.getString("wall_uri", null) != null
        val sel = prefs.getInt("wall_preset", 0)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(14), dp(8), dp(12)) }
        Glass.PRESET_NAMES.forEachIndexed { i, n ->
            val b = Glass.renderPreset(dp(70) / 2, (dp(70) * 2.1f).toInt() / 2, isLight, i)
            row.addView(thumb(b, !photo && sel == i, n) {
                prefs.edit().putInt("wall_preset", i).remove("wall_uri").apply(); bump(); refresh()
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        cur?.addView(row)
        group(p, "写真")
        if (photo) {
            val prev = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(12)) }
            val holder = FrameLayout(this)
            prev.addView(holder)
            cur?.addView(prev)
            thread {
                val bmp = try {
                    contentResolver.openInputStream(Uri.parse(prefs.getString("wall_uri", "")))?.use { s -> BitmapFactory.decodeStream(s, null, BitmapFactory.Options().apply { inSampleSize = 8 }) }
                } catch (e: Exception) { null }
                runOnUiThread { holder.addView(thumb(bmp, true, "写真") {}) }
            }
        }
        row("写真を選ぶ…", color = blue) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), 41)
        }
        if (photo) row("写真をやめる", color = red) { prefs.edit().remove("wall_uri").apply(); bump(); refresh() }
        footer(p, "プリセットの壁紙は、ライト・ダークで色が変わります。")
        return p.scroll
    }

    // ---------- 画面表示と明るさ ----------
    private fun buildAppearance(): View {
        val p = page("画面表示と明るさ", "設定")
        group(p, "外観モード")
        val mode = prefs.getInt("theme", 2)
        val auto = mode == 2
        val lightSel = if (auto) isLight else mode == 1
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dp(8), dp(16), dp(8), dp(4)) }
        for ((i, name) in listOf("ライト", "ダーク").withIndex()) {
            val b = Glass.renderPreset(dp(70) / 2, (dp(70) * 2.1f).toInt() / 2, i == 0, prefs.getInt("wall_preset", 0))
            val isSel = (i == 0) == lightSel
            val t = thumb(b, isSel, name) { prefs.edit().putInt("theme", if (i == 0) 1 else 0).apply(); bump(); refresh() }
            row.addView(t, LinearLayout.LayoutParams(dp(110), -2))
        }
        cur?.addView(row)
        switch("自動", auto) { prefs.edit().putInt("theme", if (it) 2 else (if (isLight) 1 else 0)).apply(); bump(); refresh() }
        footer(p, "自動にすると、日の出から日の入りまではライト、それ以外はダークになります。")
        group(p, "ガラス")
        segment(Glass.LEVEL_NAMES, prefs.getInt("glass", 1)) { prefs.edit().putInt("glass", it).apply(); bump(); refresh() }
        footer(p, "ドック・フォルダ・メニューなどの、すりガラスの透け具合です。")
        group(p, "ステータスバー")
        switch("iPhone風のステータスバー", prefs.getBoolean("ios_bar", true)) { prefs.edit().putBoolean("ios_bar", it).apply(); bump(); refresh() }
        switch("バッテリー残量（%）", prefs.getBoolean("bar_pct", false)) { prefs.edit().putBoolean("bar_pct", it).apply(); bump(); refresh() }
        footer(p, "オンにすると、Android のステータスバーの代わりに時刻・電波・Wi-Fi・電池を描きます。画面のいちばん上から下へなぞると通知（右寄りはクイック設定）が開きます。")
        return p.scroll
    }

    // ---------- ホーム画面とApp ライブラリ ----------
    private fun buildHome(): View {
        val p = page("ホーム画面とApp ライブラリ", "設定")
        group(p, "ホーム画面")
        switch("App の名前を表示", prefs.getBoolean("labels", true)) { prefs.edit().putBoolean("labels", it).apply(); bump(); refresh() }
        switch("アイコンのふちの光（iOS 27風）", prefs.getBoolean("icon_shine", true)) { prefs.edit().putBoolean("icon_shine", it).apply(); bump(); refresh() }
        val hiddenN = prefs.getString("hidden", "")!!.split("\n").count { it.isNotEmpty() }
        row("取り除いたAppをホームに戻す", value = if (hiddenN == 0) "なし" else "$hiddenN") {
            prefs.edit().putString("hidden", "").putBoolean("relayout", true).apply(); bump(); refresh()
            Toast.makeText(this, "ホームに戻しました", Toast.LENGTH_SHORT).show()
        }
        footer(p, "アイコンを長押しするとメニュー、そのまま動かすと並べ替えです。アイコンを別のアイコンに重ねるとフォルダになります。")
        group(p)
        // 控えから配置を戻す（1日1回とってある控え。今日の分と前回の分）
        for ((key, label) in listOf("bak1" to "今日", "bak2" to "前回")) {
            val day = prefs.getString("${key}_day", null) ?: continue
            val data = prefs.getString(key, null) ?: continue
            row("ホーム画面の配置を戻す（$label）", value = day.substring(5).replace("-", "/")) {
                android.app.AlertDialog.Builder(this, if (isLight) R.style.WaDialog_Light else R.style.WaDialog)
                    .setTitle("$day の配置に戻しますか？")
                    .setMessage("その日にはじめてホームを開いたときの並び・フォルダ・ドック・ウィジェットに戻ります。")
                    .setPositiveButton("戻す") { _, _ ->
                        try {
                            val o = org.json.JSONObject(data)
                            val e = prefs.edit()
                            for (k in prefs.all.keys) if (k.startsWith("fname_") || k.startsWith("fitems_") || k.startsWith("stk_") || k.startsWith("stksel_")) e.remove(k)
                            for (k in o.keys()) when (val v = o.get(k)) { is Int -> e.putInt(k, v); is Boolean -> e.putBoolean(k, v); else -> e.putString(k, v.toString()) }
                            e.remove("order").putBoolean("v3", true).putBoolean("relayout", true).apply(); bump()
                            Toast.makeText(this, "配置を戻しました", Toast.LENGTH_SHORT).show()
                        } catch (ex: Exception) { Toast.makeText(this, "戻せませんでした", Toast.LENGTH_SHORT).show() }
                    }
                    .setNegativeButton("キャンセル", null).show()
            }
        }
        row("ホーム画面のレイアウトをリセット", color = red) {
            android.app.AlertDialog.Builder(this, if (isLight) R.style.WaDialog_Light else R.style.WaDialog)
                .setTitle("ホーム画面のレイアウトをリセットしますか？")
                .setMessage("並び順・フォルダ・ドック・ウィジェットが最初の状態に戻ります。")
                .setPositiveButton("リセット") { _, _ ->
                    prefs.edit().remove("order").remove("pos").remove("dock").remove("hidden").remove("folders").remove("v3")
                        .putBoolean("home_widgets", true).putBoolean("relayout", true).apply(); bump()
                    Toast.makeText(this, "リセットしました", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("キャンセル", null).show()
        }
        return p.scroll
    }

    // ---------- ウィジェット ----------
    private fun buildWidgets(): View {
        val p = page("ウィジェット", "設定")
        group(p, "見た目")
        segment(listOf("標準", "ガラス"), if (prefs.getBoolean("widget_glass", false)) 1 else 0) { prefs.edit().putBoolean("widget_glass", it == 1).apply(); bump(); refresh() }
        footer(p, "標準は iPhone の初期状態と同じ色の板、ガラスはすりガラスの板になります。")
        group(p, "カレンダー")
        switch("今日の予定を表示", prefs.getBoolean("cal_events", false)) {
            prefs.edit().putBoolean("cal_events", it).apply(); bump()
            if (it && checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 7)
            refresh()
        }
        footer(p, "端末のカレンダーから、今日これからの予定を読みます（読むだけで、変更はしません）。")
        group(p, "天気")
        row("場所", value = "前橋市") {}
        footer(p, "天気は Open-Meteo の予報です。ウィジェットの追加は、ホーム画面の何もないところを長押し →「編集」→「ウィジェットを追加」。")
        return p.scroll
    }

    // ---------- ロック画面 ----------
    private fun buildLock(): View {
        val p = page("ロック画面", "設定")
        group(p)
        switch("iPhone風のロック画面", prefs.getBoolean("lk_on", false)) { prefs.edit().putBoolean("lk_on", it).apply(); refresh() }
        row("ロック画面を編集", color = blue) { startActivity(Intent(this, LockActivity::class.java).putExtra(LockActivity.EXTRA_EDIT, true)) }
        footer(p, "画面が点いたときに、Android のロック画面の上に iPhone 風のロック画面を重ねて出します。上にはらうと、いつもの指紋・PIN のロック解除に進みます（安全のしくみはそのまま）。指紋でロックを外したときは、そのまま閉じます。")
        footer(p, "使うには「ダイナミックアイランド」の「ユーザー補助で許可」がオンになっている必要があります（ロック画面を出すきっかけに使います）。")
        group(p, "ロック画面でできること")
        row("長押し", value = "カスタマイズ") {}
        row("上にはらう", value = "ロックを開ける") {}
        row("左下・右下を長押し", value = "ライト・カメラ") {}
        return p.scroll
    }

    // ---------- ダイナミックアイランド ----------
    private fun stepper(t: String, value: String, minus: () -> Unit, plus: () -> Unit) {
        sep(dp(16))
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(8), dp(12), dp(8)); minimumHeight = dp(46) }
        r.addView(TextView(this).apply { text = t; textSize = 17f; setTextColor(ink); typeface = font }, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(TextView(this).apply { text = value; textSize = 15f; setTextColor(sub); typeface = font; setPadding(0, 0, dp(10), 0) })
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = dpf(8f); setColor(if (isLight) Color.parseColor("#EEEEEF") else Color.parseColor("#2C2C2E")) }
        }
        fun b(label: String, act: () -> Unit) = TextView(this).apply {
            text = label; textSize = 20f; gravity = Gravity.CENTER; setTextColor(ink); background = pressBg(); setOnClickListener { act() }
        }
        box.addView(b("−", minus), LinearLayout.LayoutParams(dp(46), dp(32)))
        box.addView(View(this).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(maxOf(1, dp(1) / 2), dp(18)).apply { gravity = Gravity.CENTER_VERTICAL })
        box.addView(b("＋", plus), LinearLayout.LayoutParams(dp(46), dp(32)))
        r.addView(box)
        cur?.addView(r)
    }

    private fun buildIsland(): View {
        val p = page("ダイナミックアイランド", "設定")
        val running = IslandService.running
        group(p)
        row("ユーザー補助で許可", value = if (running) "オン" else "オフ", chevron = true) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        footer(p, if (running) "インカメラのまわりに表示しています。ほかのアプリの上にも出ます。"
            else "「ユーザー補助」→「インストール済みアプリ」→「Hut ダイナミックアイランド」をオンにしてください。オンにできないときは、設定の「アプリ」→「Hut」→ 右上の︙ →「制限付き設定を許可」を先に押してください。")
        group(p)
        switch("ダイナミックアイランドを使う", prefs.getBoolean("island_on", true)) { prefs.edit().putBoolean("island_on", it).apply(); refresh() }
        switch("何もないときも表示", prefs.getBoolean("island_idle", true)) { prefs.edit().putBoolean("island_idle", it).apply(); refresh() }
        footer(p, "オフにすると、音楽や通知があるときだけ出てきます。")
        group(p, "表示するもの")
        switch("再生中の音楽", prefs.getBoolean("island_music", true)) { prefs.edit().putBoolean("island_music", it).apply(); refresh() }
        switch("通話・タイマー・ナビ・進み具合", prefs.getBoolean("island_live", true)) { prefs.edit().putBoolean("island_live", it).apply(); refresh() }
        switch("通知も島に出す（iPhone にはない動き）", prefs.getBoolean("island_notif", false)) { prefs.edit().putBoolean("island_notif", it).apply(); refresh() }
        switch("充電の開始", prefs.getBoolean("island_charge", true)) { prefs.edit().putBoolean("island_charge", it).apply(); refresh() }
        switch("サイレントの切り替え", prefs.getBoolean("island_ringer", true)) { prefs.edit().putBoolean("island_ringer", it).apply(); refresh() }
        switch("おやすみモードの切り替え", prefs.getBoolean("island_focus", true)) { prefs.edit().putBoolean("island_focus", it).apply(); refresh() }
        footer(p, "iPhone と同じく、ふつうの通知は上から出る通知（Android のポップアップ）で届き、島には音楽・タイマー・通話・充電・サイレントのような「いま続いていること」だけが出ます。音楽・タイマーを出すには「通知へのアクセス」も必要です。")
        group(p, "さわり方")
        row("タップ", value = "そのアプリを開く") {}
        row("長押し", value = "広げて操作") {}
        row("左右にはらう", value = "切り替え") {}
        row("上にはらう", value = "隠す") {}
        footer(p, "2つ以上あるときは、もう1つが右側の小さな丸で出ます。")
        group(p, "位置と大きさ（カメラに合わせる）")
        val dx = prefs.getInt("island_dx", 0); val dy = prefs.getInt("island_dy", 0); val sc = prefs.getInt("island_scale", 100)
        stepper("左右", "${if (dx > 0) "+" else ""}$dx", { prefs.edit().putInt("island_dx", dx - 1).apply(); refresh() }, { prefs.edit().putInt("island_dx", dx + 1).apply(); refresh() })
        stepper("上下", "${if (dy > 0) "+" else ""}$dy", { prefs.edit().putInt("island_dy", dy - 1).apply(); refresh() }, { prefs.edit().putInt("island_dy", dy + 1).apply(); refresh() })
        stepper("大きさ", "$sc%", { prefs.edit().putInt("island_scale", (sc - 5).coerceAtLeast(70)).apply(); refresh() }, { prefs.edit().putInt("island_scale", (sc + 5).coerceAtMost(160)).apply(); refresh() })
        row("位置と大きさを元に戻す", color = blue) { prefs.edit().remove("island_dx").remove("island_dy").remove("island_scale").apply(); refresh() }
        footer(p, "カメラの穴の位置は自動で調べています。ずれて見えるときだけ調整してください。")
        return p.scroll
    }

    // ---------- 通知 ----------
    private fun buildNotify(): View {
        val p = page("通知", "設定")
        group(p)
        switch("バッジ（通知の数）", prefs.getBoolean("badges", true)) {
            prefs.edit().putBoolean("badges", it).apply(); bump()
            if (it && !hasListener()) startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
            refresh()
        }
        row("通知へのアクセス", value = if (hasListener()) "オン" else "オフ", chevron = true) {
            startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
        }
        footer(p, "バッジを出すには、Hut に「通知へのアクセス」を許可してください。")
        return p.scroll
    }

    private fun hasListener() = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty().contains(packageName)

    // ---------- 一般 ----------
    private fun buildGeneral(): View {
        val p = page("一般", "設定")
        group(p)
        row("情報", chevron = true) { push("情報", buildInfo()) }
        row("前回のエラー", value = if (prefs.getString("last_crash", null) == null) "なし" else "あり", chevron = true) { showCrash(true) }
        row("ソフトウェア・アップデート", chevron = true) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/shinichitakebuchi-netizen/kooky-hut/releases/latest")))
        }
        group(p)
        row("ホームアプリ", chevron = true) { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        row("Appの情報（Hut）", chevron = true) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        return p.scroll
    }

    private fun buildInfo(): View {
        val p = page("情報", "一般")
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
        group(p)
        row("名前", value = "Hut") {}
        row("バージョン", value = ver) {}
        row("機種", value = Build.MODEL) {}
        row("Android", value = Build.VERSION.RELEASE) {}
        group(p, "使っているもの")
        row("フォント", value = "Inter（OFL 1.1）") {}
        row("天気", value = "Open-Meteo") {}
        return p.scroll
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 41 && resultCode == RESULT_OK) {
            val u = data?.data ?: return
            try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) {}
            prefs.edit().putString("wall_uri", u.toString()).apply(); bump(); refresh()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        bump(); refresh()
    }

    // 前回落ちたときの内容を見せる（コピーして送ってもらえるように）
    private fun showCrash(force: Boolean) {
        val c = prefs.getString("last_crash", null) ?: run { if (force) Toast.makeText(this, "記録はありません", Toast.LENGTH_SHORT).show(); return }
        if (!force && prefs.getBoolean("crash_seen", true)) return
        prefs.edit().putBoolean("crash_seen", true).apply()
        val tv = TextView(this).apply { text = c; textSize = 11f; setTextIsSelectable(true); setPadding(dp(18), dp(8), dp(18), dp(8)); setTextColor(ink) }
        android.app.AlertDialog.Builder(this, if (isLight) R.style.WaDialog_Light else R.style.WaDialog)
            .setTitle("前回、Hut が止まりました")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("コピー") { _, _ ->
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Hut error", c))
                Toast.makeText(this, "コピーしました", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("閉じる", null).show()
    }

    override fun onResume() {
        super.onResume()
        showCrash(false)
        if (stack.isNotEmpty()) refresh()   // 通知へのアクセスなどから戻ったとき
    }
}
