package com.kooky.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.cos
import kotlin.math.sin

// ===== iPhone 風のウィジェット =====
// 標準：ウィジェットごとの色の板（iPhone の初期状態）。ガラス：板は Glass.Panel、文字は白
abstract class WidgetView(context: Context) : View(context) {
    var light = true
        set(v) { field = v; invalidate() }
    var glass = false
        set(v) { field = v; invalidate() }
    var font: Typeface = Typeface.DEFAULT
    protected val d = resources.displayMetrics.density
    protected val tp = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val pp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bgp = Paint(Paint.ANTI_ALIAS_FLAG)
    val radius get() = minOf(width, height) * 0.155f

    protected open fun bgColors(): IntArray =
        if (light) intArrayOf(Color.WHITE, Color.WHITE) else intArrayOf(Color.parseColor("#1C1C1E"), Color.parseColor("#1C1C1E"))
    protected open val darkBg: Boolean get() = !light
    protected val onDark get() = glass || darkBg
    protected val ink get() = if (onDark) Color.WHITE else Color.BLACK
    protected val sub get() = if (glass) Color.parseColor("#C8FFFFFF") else if (darkBg) Color.parseColor("#A0A0A6") else Color.parseColor("#8A8A8E")

    override fun draw(c: Canvas) {
        if (!glass && width > 0) {
            val cols = bgColors()
            bgp.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), cols[0], cols[1], Shader.TileMode.CLAMP)
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, bgp)
        }
        super.draw(c)
    }

    protected fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false,
                       align: Paint.Align = Paint.Align.LEFT, maxW: Float = 0f) {
        tp.textSize = size * d; tp.color = color; tp.textAlign = align
        tp.typeface = Typeface.create(font, if (bold) Typeface.BOLD else Typeface.NORMAL)
        var t = s
        if (maxW > 0 && tp.measureText(t) > maxW) {
            while (t.isNotEmpty() && tp.measureText("$t…") > maxW) t = t.dropLast(1)
            t = "$t…"
        }
        c.drawText(t, x, y, tp)
    }
    protected val pad get() = minOf(width, height) * 0.1f
}

// ---------- カレンダー（小）：赤い曜日、大きな日付、今日の予定 ----------
class CalendarWidget(context: Context, private val medium: Boolean = false) : WidgetView(context) {
    data class Ev(val title: String, val time: String, val color: Int)
    var events: List<Ev>? = null     // null=予定を読めない（許可なし）
        set(v) { field = v; invalidate() }

    override fun onDraw(c: Canvas) {
        val cal = Calendar.getInstance()
        val wd = SimpleDateFormat("EEEE", Locale.JAPANESE).format(cal.time)
        val p = pad
        val red = if (onDark) Color.parseColor("#FF453A") else Color.parseColor("#FF3B30")
        text(c, wd, p, p + 12f * d, 12.5f, red, bold = true)
        val ev = events.orEmpty()
        if (medium) {
            // 左に曜日と日付、右に予定
            text(c, cal.get(Calendar.DAY_OF_MONTH).toString(), p - 1.5f * d, p + 12f * d + 46f * d, 46f, ink)
            val x = width * 0.42f
            if (ev.isEmpty()) {
                text(c, "今日の予定は", x, height / 2f - 2f * d, 13f, sub, bold = true)
                text(c, "ありません", x, height / 2f + 16f * d, 13f, sub, bold = true)
            } else {
                var y = p
                for (e in ev.take(3)) {
                    if (y + 32f * d > height - p / 2) break
                    pp.color = e.color
                    c.drawRoundRect(x, y, x + 3.5f * d, y + 32f * d, 2f * d, 2f * d, pp)
                    text(c, e.title, x + 9f * d, y + 13f * d, 12.5f, ink, bold = true, maxW = width - x - p - 9f * d)
                    text(c, e.time, x + 9f * d, y + 28f * d, 11.5f, sub, maxW = width - x - p - 9f * d)
                    y += 40f * d
                }
            }
            return
        }
        if (ev.isEmpty()) {
            text(c, cal.get(Calendar.DAY_OF_MONTH).toString(), p - 1.5f * d, p + 12f * d + 46f * d, 46f, ink)
            text(c, "今日の予定は", p, height - p - 17f * d, 12f, sub, bold = true)
            text(c, "ありません", p, height - p - 2f * d, 12f, sub, bold = true)
        } else {
            text(c, cal.get(Calendar.DAY_OF_MONTH).toString(), p - 1f * d, p + 12f * d + 30f * d, 28f, ink)
            var y = p + 12f * d + 44f * d
            for (e in ev.take(2)) {
                if (y + 30f * d > height - p / 2) break
                pp.color = e.color
                c.drawRoundRect(p, y, p + 3.5f * d, y + 30f * d, 2f * d, 2f * d, pp)
                text(c, e.title, p + 9f * d, y + 12f * d, 12f, ink, bold = true, maxW = width - p * 2 - 9f * d)
                text(c, e.time, p + 9f * d, y + 27f * d, 11.5f, sub, maxW = width - p * 2 - 9f * d)
                y += 36f * d
            }
        }
    }
}

// ---------- バッテリー（小）：緑の輪の中にスマホ、下に % ----------
class BatteryWidget(context: Context, private val medium: Boolean = false) : WidgetView(context) {
    var level = 100
        set(v) { field = v; invalidate() }
    var charging = false
        set(v) { field = v; invalidate() }

    override fun onDraw(c: Canvas) {
        val side = minOf(width, height).toFloat()
        val cx = if (medium) side / 2f else width / 2f; val cy = height * 0.42f
        val r = side * 0.27f
        if (medium) {
            text(c, "このスマホ", side, height * 0.42f - 6f * d, 15f, ink, bold = true)
            text(c, if (charging) "充電中" else "バッテリー", side, height * 0.42f + 14f * d, 13f, sub, bold = true)
            text(c, "$level%", width - pad, height * 0.42f + 8f * d, 30f, ink, bold = true, align = Paint.Align.RIGHT)
        }
        pp.style = Paint.Style.STROKE; pp.strokeWidth = width * 0.055f; pp.strokeCap = Paint.Cap.ROUND
        pp.color = if (onDark) Color.parseColor("#33FFFFFF") else Color.parseColor("#1F000000")
        c.drawCircle(cx, cy, r, pp)
        pp.color = if (level <= 20 && !charging) Color.parseColor("#FF3B30") else Color.parseColor("#34C759")
        c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * level / 100f, false, pp)
        // スマホ
        pp.style = Paint.Style.STROKE; pp.strokeWidth = 1.6f * d; pp.color = ink
        val pw = r * 0.5f; val ph = r * 0.92f
        c.drawRoundRect(cx - pw / 2, cy - ph / 2, cx + pw / 2, cy + ph / 2, pw * 0.22f, pw * 0.22f, pp)
        pp.style = Paint.Style.FILL
        if (charging) {
            pp.color = Color.parseColor("#34C759")
            val path = Path()
            path.moveTo(cx + r * 0.08f, cy - r * 0.32f); path.lineTo(cx - r * 0.14f, cy + r * 0.04f); path.lineTo(cx, cy + r * 0.04f)
            path.lineTo(cx - r * 0.08f, cy + r * 0.32f); path.lineTo(cx + r * 0.14f, cy - r * 0.04f); path.lineTo(cx, cy - r * 0.04f); path.close()
            c.drawPath(path, pp)
        }
        if (!medium) text(c, "$level%", cx, height - pad - 2f * d, 22f, ink, bold = true, align = Paint.Align.CENTER)
        else {
            // 下に細いバー
            val by = height - pad - 6f * d
            pp.style = Paint.Style.FILL
            pp.color = if (onDark) Color.parseColor("#33FFFFFF") else Color.parseColor("#1F000000")
            c.drawRoundRect(pad, by, width - pad, by + 6f * d, 3f * d, 3f * d, pp)
            pp.color = if (level <= 20 && !charging) Color.parseColor("#FF3B30") else Color.parseColor("#34C759")
            c.drawRoundRect(pad, by, pad + (width - pad * 2) * level / 100f, by + 6f * d, 3f * d, 3f * d, pp)
        }
    }
}

// ---------- 時計（小）：アナログの文字盤、オレンジの秒針 ----------
class ClockWidget(context: Context) : WidgetView(context) {
    override fun bgColors(): IntArray = if (light) intArrayOf(Color.WHITE, Color.WHITE) else intArrayOf(Color.BLACK, Color.BLACK)

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = minOf(width, height) * 0.44f
        val now = Calendar.getInstance()
        // 目盛り
        pp.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 60) {
            val a = Math.PI * 2 * i / 60
            val five = i % 5 == 0
            pp.color = if (five) ink else sub
            pp.strokeWidth = (if (five) 1.4f else 0.8f) * d
            val r1 = r * 0.96f; val r2 = r * (if (five) 0.88f else 0.91f)
            c.drawLine(cx + (r1 * sin(a)).toFloat(), cy - (r1 * cos(a)).toFloat(), cx + (r2 * sin(a)).toFloat(), cy - (r2 * cos(a)).toFloat(), pp)
        }
        // 数字
        for (i in 1..12) {
            val a = Math.PI * 2 * i / 12
            tp.textSize = r * 0.2f
            val y = cy - (r * 0.72f * cos(a)).toFloat() - (tp.descent() + tp.ascent()) / 2
            text(c, "$i", cx + (r * 0.72f * sin(a)).toFloat(), y, r * 0.2f / d, ink, align = Paint.Align.CENTER)
        }
        text(c, "東京", cx, cy - r * 0.36f, r * 0.13f / d, sub, bold = true, align = Paint.Align.CENTER)
        val h = now.get(Calendar.HOUR) + now.get(Calendar.MINUTE) / 60f
        val m = now.get(Calendar.MINUTE) + now.get(Calendar.SECOND) / 60f
        val s = now.get(Calendar.SECOND)
        fun hand(angle: Double, len: Float, tail: Float, wid: Float, col: Int) {
            pp.color = col; pp.strokeWidth = wid
            c.drawLine(cx - (tail * sin(angle)).toFloat(), cy + (tail * cos(angle)).toFloat(),
                cx + (len * sin(angle)).toFloat(), cy - (len * cos(angle)).toFloat(), pp)
        }
        hand(Math.PI * 2 * h / 12, r * 0.5f, 0f, r * 0.075f, ink)
        hand(Math.PI * 2 * m / 60, r * 0.8f, 0f, r * 0.055f, ink)
        pp.style = Paint.Style.FILL; pp.color = ink; c.drawCircle(cx, cy, r * 0.06f, pp)
        val orange = Color.parseColor("#FF9500")
        hand(Math.PI * 2 * s / 60, r * 0.86f, r * 0.16f, r * 0.022f, orange)
        pp.color = orange; c.drawCircle(cx, cy, r * 0.04f, pp)
        if (isAttachedToWindow) postInvalidateDelayed(1000L - System.currentTimeMillis() % 1000)
    }
}

// ---------- 世界時計（中）：4つの都市。昼は白い文字盤、夜は黒 ----------
class WorldClockWidget(context: Context) : WidgetView(context) {
    private val cities = listOf("東京" to "Asia/Tokyo", "ニューヨーク" to "America/New_York", "ロンドン" to "Europe/London", "シドニー" to "Australia/Sydney")
    override fun onDraw(c: Canvas) {
        val n = cities.size
        val cw = width / n.toFloat()
        val r = minOf(cw * 0.36f, height * 0.26f)
        val cy = pad + r
        val here = java.util.TimeZone.getDefault()
        val nowMs = System.currentTimeMillis()
        val today = Calendar.getInstance()
        cities.forEachIndexed { i, (name, tzId) ->
            val tz = java.util.TimeZone.getTimeZone(tzId)
            val cal = Calendar.getInstance(tz)
            val cx = cw * i + cw / 2
            val h = cal.get(Calendar.HOUR_OF_DAY)
            val day = h in 6..17
            pp.style = Paint.Style.FILL
            pp.color = if (day) Color.WHITE else Color.parseColor("#1C1C1E")
            c.drawCircle(cx, cy, r, pp)
            if (day && !onDark) { pp.style = Paint.Style.STROKE; pp.strokeWidth = 0.8f * d; pp.color = Color.parseColor("#22000000"); c.drawCircle(cx, cy, r, pp); pp.style = Paint.Style.FILL }
            val faceInk = if (day) Color.BLACK else Color.WHITE
            pp.strokeCap = Paint.Cap.ROUND
            for (k in 0 until 12) {
                val a = Math.PI * 2 * k / 12
                pp.color = faceInk; pp.strokeWidth = 1f * d
                c.drawLine(cx + (r * 0.84f * sin(a)).toFloat(), cy - (r * 0.84f * cos(a)).toFloat(), cx + (r * 0.94f * sin(a)).toFloat(), cy - (r * 0.94f * cos(a)).toFloat(), pp)
            }
            val hh = (h % 12) + cal.get(Calendar.MINUTE) / 60f
            val mm = cal.get(Calendar.MINUTE).toFloat()
            fun hand(ang: Double, len: Float, wid: Float, col: Int) {
                pp.color = col; pp.strokeWidth = wid
                c.drawLine(cx, cy, cx + (len * sin(ang)).toFloat(), cy - (len * cos(ang)).toFloat(), pp)
            }
            hand(Math.PI * 2 * hh / 12, r * 0.5f, r * 0.11f, faceInk)
            hand(Math.PI * 2 * mm / 60, r * 0.78f, r * 0.08f, faceInk)
            pp.color = Color.parseColor("#FF9500"); c.drawCircle(cx, cy, r * 0.07f, pp)
            text(c, name, cx, cy + r + 18f * d, 11.5f, ink, bold = true, align = Paint.Align.CENTER, maxW = cw - 4f * d)
            val diffH = (tz.getOffset(nowMs) - here.getOffset(nowMs)) / 3_600_000
            val dayDiff = cal.get(Calendar.DAY_OF_YEAR) - today.get(Calendar.DAY_OF_YEAR)
            val dayWord = when { dayDiff == 0 -> "今日"; dayDiff == 1 || dayDiff < -300 -> "明日"; else -> "昨日" }
            text(c, if (diffH == 0) dayWord else "$dayWord ${if (diffH > 0) "+" else ""}${diffH}時間", cx, cy + r + 33f * d, 10.5f, sub, align = Paint.Align.CENTER, maxW = cw - 2f * d)
        }
        if (isAttachedToWindow) postInvalidateDelayed(30_000)
    }
}

// ---------- 天気（小・中）：空の色の板、気温、天気、最高・最低、（中は）1時間ごと ----------
class WeatherWidget(context: Context, private val medium: Boolean) : WidgetView(context) {
    var data: Weather.Data? = null
        set(v) { field = v; invalidate() }

    override val darkBg: Boolean get() = true
    override fun bgColors(): IntArray {
        val w = data ?: return intArrayOf(Color.parseColor("#4A8FE0"), Color.parseColor("#2C68C8"))
        val g = Weather.group(w.code)
        return when {
            !w.isDay -> intArrayOf(Color.parseColor("#0E1A3A"), Color.parseColor("#26365E"))
            g >= 3 -> intArrayOf(Color.parseColor("#5B6B80"), Color.parseColor("#3C4A5E"))
            g == 2 -> intArrayOf(Color.parseColor("#6E86A6"), Color.parseColor("#4D6687"))
            else -> intArrayOf(Color.parseColor("#3C8BE8"), Color.parseColor("#7DB6F2"))
        }
    }

    override fun onDraw(c: Canvas) {
        val p = pad
        val w = data
        // 地名と位置の矢印
        text(c, w?.city ?: "前橋市", p, p + 13f * d, 14.5f, Color.WHITE, bold = true, maxW = width * 0.5f)
        tp.textSize = 14.5f * d
        val nameW = minOf(tp.measureText(w?.city ?: "前橋市"), width * 0.5f)
        Ios.glyph(c, "arrow", p + nameW + 4f * d, p + 3f * d, 10f * d, Color.WHITE)
        if (w == null) { text(c, "天気を取得中…", p, height - p, 12f, Color.WHITE, bold = true); return }
        text(c, "${w.temp}°", p - 2f * d, p + 13f * d + 46f * d, 44f, Color.WHITE)
        if (!medium) {
            Weather.icon(c, w.code, w.isDay, p, height - p - 40f * d, 15f * d)
            text(c, Weather.name(w.code), p, height - p - 16f * d, 12f, Color.WHITE, bold = true, maxW = width - p * 2)
            text(c, "最高:${w.hi}° 最低:${w.lo}°", p, height - p, 12f, Color.WHITE, bold = true, maxW = width - p * 2)
        } else {
            val rx = width - p
            Weather.icon(c, w.code, w.isDay, rx - 16f * d, p, 16f * d)
            text(c, Weather.name(w.code), rx, p + 36f * d, 12f, Color.WHITE, bold = true, align = Paint.Align.RIGHT)
            text(c, "最高:${w.hi}° 最低:${w.lo}°", rx, p + 52f * d, 12f, Color.WHITE, bold = true, align = Paint.Align.RIGHT)
            val hrs = w.hours.take(6)
            if (hrs.isNotEmpty()) {
                val cw = (width - p * 2) / hrs.size
                hrs.forEachIndexed { i, h ->
                    val x = p + cw * i + cw / 2
                    text(c, if (i == 0) "今" else "${h.hour}時", x, height - p - 42f * d, 11.5f, Color.parseColor("#D9FFFFFF"), bold = true, align = Paint.Align.CENTER)
                    Weather.icon(c, h.code, h.day, x - 9f * d, height - p - 36f * d, 18f * d)
                    text(c, "${h.temp}°", x, height - p, 13f, Color.WHITE, bold = true, align = Paint.Align.CENTER)
                }
            }
        }
    }
}

// ---------- 天気のデータ（Open-Meteo、キー不要）----------
object Weather {
    data class Hour(val hour: Int, val code: Int, val temp: Int, val day: Boolean)
    data class Data(val temp: Int, val code: Int, val isDay: Boolean, val hi: Int, val lo: Int, val hours: List<Hour>, val city: String)
    @Volatile var cur: Data? = null
    private var loading = false

    // 30分以内に取ったものがあればそれを使う
    fun load(ctx: Context, done: () -> Unit) {
        val prefs = ctx.getSharedPreferences("hut", Context.MODE_PRIVATE)
        val cached = prefs.getString("wx_json", null)
        if (cur == null && cached != null) try { cur = parse(cached) } catch (e: Exception) {}
        if (cur != null) done()
        if (System.currentTimeMillis() - prefs.getLong("wx_time", 0) < 30 * 60_000L || loading) return
        loading = true
        val u = ctx.getSharedPreferences("usage", Context.MODE_PRIVATE)
        val lat = u.getFloat("sun_lat", 36.389f); val lon = u.getFloat("sun_lon", 139.063f)
        thread {
            try {
                val url = URL("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                    "&current=temperature_2m,weather_code,is_day&hourly=temperature_2m,weather_code,is_day" +
                    "&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=2")
                val con = url.openConnection() as HttpURLConnection
                con.connectTimeout = 8000; con.readTimeout = 8000
                val body = con.inputStream.bufferedReader().readText()
                con.disconnect()
                cur = parse(body)
                prefs.edit().putString("wx_json", body).putLong("wx_time", System.currentTimeMillis()).apply()
                android.os.Handler(android.os.Looper.getMainLooper()).post { done() }
            } catch (e: Exception) {
            } finally { loading = false }
        }
    }

    private fun parse(s: String): Data {
        val j = JSONObject(s)
        val c = j.getJSONObject("current")
        val daily = j.getJSONObject("daily")
        val h = j.getJSONObject("hourly")
        val times = h.getJSONArray("time")
        val nowKey = SimpleDateFormat("yyyy-MM-dd'T'HH", Locale.US).format(Calendar.getInstance().time)
        var start = 0
        for (i in 0 until times.length()) if (times.getString(i).startsWith(nowKey)) { start = i; break }
        val hours = mutableListOf<Hour>()
        for (i in start until minOf(start + 6, times.length())) {
            hours.add(Hour(times.getString(i).substring(11, 13).toInt(), h.getJSONArray("weather_code").getInt(i),
                Math.round(h.getJSONArray("temperature_2m").getDouble(i)).toInt(), h.getJSONArray("is_day").getInt(i) == 1))
        }
        return Data(Math.round(c.getDouble("temperature_2m")).toInt(), c.getInt("weather_code"), c.optInt("is_day", 1) == 1,
            Math.round(daily.getJSONArray("temperature_2m_max").getDouble(0)).toInt(),
            Math.round(daily.getJSONArray("temperature_2m_min").getDouble(0)).toInt(), hours, "前橋市")
    }

    // 0=晴れ 1=晴れ時々曇り 2=曇り・霧 3=雨 4=雪 5=雷
    fun group(code: Int) = when (code) {
        0, 1 -> 0; 2 -> 1; 3, 45, 48 -> 2
        in 51..67, in 80..82 -> 3; in 71..77, 85, 86 -> 4; in 95..99 -> 5; else -> 2
    }

    fun name(code: Int) = when (code) {
        0 -> "快晴"; 1 -> "晴れ"; 2 -> "晴れ時々曇り"; 3 -> "曇り"; 45, 48 -> "霧"
        in 51..57 -> "霧雨"; 61, 63 -> "雨"; 65, 67 -> "大雨"; 66 -> "雨"; in 71..77 -> "雪"
        in 80..82 -> "にわか雨"; 85, 86 -> "にわか雪"; in 95..99 -> "雷雨"; else -> "曇り"
    }

    // 天気の小さな絵（色付き）
    fun icon(c: Canvas, code: Int, day: Boolean, l: Float, t: Float, s: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val g = group(code)
        val yellow = Color.parseColor("#FFD60A")
        fun sun(cx: Float, cy: Float, r: Float) {
            p.color = yellow; p.style = Paint.Style.FILL; c.drawCircle(cx, cy, r, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = r * 0.28f; p.strokeCap = Paint.Cap.ROUND
            for (i in 0 until 8) { val a = Math.PI * i / 4
                c.drawLine(cx + (r * 1.45f * cos(a)).toFloat(), cy + (r * 1.45f * sin(a)).toFloat(), cx + (r * 1.85f * cos(a)).toFloat(), cy + (r * 1.85f * sin(a)).toFloat(), p) }
            p.style = Paint.Style.FILL
        }
        fun moon(cx: Float, cy: Float, r: Float) {
            val path = Path(); path.addCircle(cx, cy, r, Path.Direction.CW)
            val cut = Path(); cut.addCircle(cx + r * 0.55f, cy - r * 0.4f, r * 0.85f, Path.Direction.CW)
            path.op(cut, Path.Op.DIFFERENCE); p.color = Color.WHITE; c.drawPath(path, p)
        }
        fun cloud(x: Float, y: Float, w: Float, col: Int) {
            p.color = col; p.style = Paint.Style.FILL
            val h = w * 0.36f
            c.drawRoundRect(x, y + h * 0.35f, x + w, y + h * 1.1f, h * 0.38f, h * 0.38f, p)
            c.drawCircle(x + w * 0.35f, y + h * 0.4f, h * 0.42f, p)
            c.drawCircle(x + w * 0.62f, y + h * 0.3f, h * 0.55f, p)
        }
        when (g) {
            0 -> if (day) sun(l + s / 2, t + s / 2, s * 0.26f) else moon(l + s / 2, t + s / 2, s * 0.36f)
            1 -> { if (day) sun(l + s * 0.62f, t + s * 0.36f, s * 0.18f) else moon(l + s * 0.62f, t + s * 0.34f, s * 0.24f)
                cloud(l, t + s * 0.36f, s * 0.82f, Color.WHITE) }
            2 -> cloud(l, t + s * 0.2f, s, Color.WHITE)
            3 -> { cloud(l, t + s * 0.05f, s, Color.WHITE)
                p.color = Color.parseColor("#5AC8FA"); p.style = Paint.Style.STROKE; p.strokeWidth = s * 0.08f; p.strokeCap = Paint.Cap.ROUND
                for (i in 0..2) { val x = l + s * (0.25f + i * 0.25f); c.drawLine(x, t + s * 0.62f, x - s * 0.08f, t + s * 0.9f, p) } }
            4 -> { cloud(l, t + s * 0.05f, s, Color.WHITE)
                p.color = Color.WHITE; for (i in 0..2) c.drawCircle(l + s * (0.25f + i * 0.25f), t + s * (0.74f + (i % 2) * 0.12f), s * 0.06f, p) }
            5 -> { cloud(l, t + s * 0.05f, s, Color.WHITE)
                p.color = yellow; val path = Path()
                path.moveTo(l + s * 0.55f, t + s * 0.5f); path.lineTo(l + s * 0.38f, t + s * 0.76f); path.lineTo(l + s * 0.52f, t + s * 0.76f)
                path.lineTo(l + s * 0.44f, t + s); path.lineTo(l + s * 0.66f, t + s * 0.68f); path.lineTo(l + s * 0.52f, t + s * 0.68f); path.close()
                c.drawPath(path, p) }
        }
    }
}
