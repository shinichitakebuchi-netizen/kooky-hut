package com.kooky.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.telephony.TelephonyManager
import android.view.View
import java.util.Calendar

// iPhone のステータスバー（左に時刻、右に 電波・Wi-Fi・電池）
// Android のステータスバーは隠して、これを自分で描く
class StatusBarView(context: Context) : View(context) {
    var dark = false            // true=黒い文字（明るい壁紙のとき）
        set(v) { field = v; invalidate() }
    var battery = 100
        set(v) { field = v; invalidate() }
    var charging = false
        set(v) { field = v; invalidate() }
    var font: Typeface = Typeface.DEFAULT_BOLD
    var showPct = false          // 電池の中に残量の数字（iOS の「バッテリー残量（%）」）
        set(v) { field = v; invalidate() }

    private var signal = -1     // 0〜4、-1=電波なし
    private var wifi = -1       // 0〜2（弧の数-1）、-1=Wi-Fiなし
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            val now = Calendar.getInstance()
            postDelayed(this, (60 - now.get(Calendar.SECOND)) * 1000L + 50)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); removeCallbacks(tick); post(tick) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(tick) }

    fun refresh() {
        signal = try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            if (tm.simState != TelephonyManager.SIM_STATE_READY) -1
            else if (Build.VERSION.SDK_INT >= 28) tm.signalStrength?.level ?: 0 else 3
        } catch (e: Exception) { -1 }
        wifi = try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val nc = cm.getNetworkCapabilities(cm.activeNetwork)
            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                val rssi = if (Build.VERSION.SDK_INT >= 29) nc.signalStrength else -60
                when { rssi == Int.MIN_VALUE -> 2; rssi >= -60 -> 2; rssi >= -72 -> 1; else -> 0 }
            } else -1
        } catch (e: Exception) { -1 }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val ink = if (dark) Color.BLACK else Color.WHITE
        val cy = h * 0.56f
        // 時刻（左の耳のまんなか）
        val now = Calendar.getInstance()
        val t = "${now.get(Calendar.HOUR_OF_DAY)}:${"%02d".format(now.get(Calendar.MINUTE))}"
        p.color = ink; p.textSize = 16f * d; p.typeface = Typeface.create(font, Typeface.BOLD); p.textAlign = Paint.Align.CENTER
        c.drawText(t, w * 0.17f, cy - (p.descent() + p.ascent()) / 2, p)

        // 右：電池
        var x = w - w * 0.075f
        if (showPct) {
            // 数字入り：電池全体を塗り、数字の形にくり抜く
            val bw = 27f * d; val bh = 13f * d
            val br = RectF(x - bw, cy - bh / 2, x - 2.2f * d, cy + bh / 2)
            val col = when { charging -> Color.parseColor("#34C759"); battery <= 20 -> Color.parseColor("#FF3B30"); else -> ink }
            val layer = c.saveLayer(br.left - d, br.top - d, x + d, br.bottom + d, null)
            p.style = Paint.Style.FILL
            p.color = ink; p.alpha = 90
            c.drawRoundRect(br, 4f * d, 4f * d, p)
            c.drawRoundRect(x - 1.6f * d, cy - 2.4f * d, x, cy + 2.4f * d, 1f * d, 1f * d, p)
            p.color = col; p.alpha = 255
            c.save(); c.clipRect(br.left, br.top, br.left + br.width() * battery / 100f, br.bottom)
            c.drawRoundRect(br, 4f * d, 4f * d, p); c.restore()
            p.textSize = 10.5f * d; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.create(font, Typeface.BOLD)
            p.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
            c.drawText("$battery", br.centerX(), cy - (p.descent() + p.ascent()) / 2, p)
            p.xfermode = null
            c.restoreToCount(layer)
            x = br.left - 6f * d
            drawLeft(c, x, cy, ink)
            return
        }
        val bw = 25f * d; val bh = 12f * d
        val br = RectF(x - bw, cy - bh / 2, x - 2.2f * d, cy + bh / 2)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * d; p.color = ink; p.alpha = 100
        c.drawRoundRect(br, 3.6f * d, 3.6f * d, p)
        p.style = Paint.Style.FILL
        c.drawRoundRect(x - 1.6f * d, cy - 2.2f * d, x, cy + 2.2f * d, 1f * d, 1f * d, p)
        p.alpha = 255
        val inner = RectF(br.left + 2f * d, br.top + 2f * d, br.right - 2f * d, br.bottom - 2f * d)
        p.color = when { charging -> Color.parseColor("#34C759"); battery <= 20 -> Color.parseColor("#FF3B30"); else -> ink }
        c.drawRoundRect(inner.left, inner.top, inner.left + inner.width() * battery / 100f, inner.bottom, 2f * d, 2f * d, p)
        if (charging) {
            p.color = ink
            val bc = br.centerX(); val path = Path()
            path.moveTo(bc + 1.2f * d, br.top - 1f * d); path.lineTo(bc - 3.4f * d, cy + 1f * d); path.lineTo(bc - 0.2f * d, cy + 1f * d)
            path.lineTo(bc - 1.2f * d, br.bottom + 1f * d); path.lineTo(bc + 3.4f * d, cy - 1f * d); path.lineTo(bc + 0.2f * d, cy - 1f * d); path.close()
            c.drawPath(path, p)
        }
        x = br.left - 6f * d
        drawLeft(c, x, cy, ink)
    }

    // 電池の左：Wi-Fi と電波
    private fun drawLeft(c: Canvas, x0: Float, cy: Float, ink: Int) {
        var x = x0

        // Wi-Fi（扇形が3つ）
        if (wifi >= 0) {
            val r0 = 10.5f * d; val cx = x - r0; val by = cy + 5.5f * d
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            for (i in 0..2) {
                val r = r0 * (1f - i * 0.34f)
                p.color = ink; p.alpha = if (2 - i <= wifi) 255 else 80
                p.strokeWidth = 2.3f * d
                if (i == 2) { p.style = Paint.Style.FILL; c.drawCircle(cx, by - 1.6f * d, 2.2f * d, p); p.style = Paint.Style.STROKE }
                else c.drawArc(RectF(cx - r + 1.2f * d, by - r + 1.2f * d, cx + r - 1.2f * d, by + r - 1.2f * d), -135f, 90f, false, p)
            }
            p.alpha = 255; p.style = Paint.Style.FILL
            x = cx - r0 - 6f * d
        }

        // 電波（棒が4本）
        if (signal >= 0) {
            val bwid = 3f * d; val gap = 1.6f * d
            for (i in 3 downTo 0) {
                val hh = (4.5f + i * 2.4f) * d
                val r = x - (3 - i) * (bwid + gap)
                p.color = ink; p.alpha = if (i < signal || (signal == 4)) 255 else 80
                c.drawRoundRect(r - bwid, cy + 5.5f * d - hh, r, cy + 5.5f * d, 1f * d, 1f * d, p)
            }
            p.alpha = 255
        }
    }
}
