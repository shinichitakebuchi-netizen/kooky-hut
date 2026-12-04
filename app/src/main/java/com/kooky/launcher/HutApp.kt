package com.kooky.launcher

import android.app.Application
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 落ちたときに、原因（エラーの内容）を記録しておく。次にホーム設定を開くと表示される
// ロック画面で落ちたときは、閉じ込められないように iPhone 風ロック画面を自動でオフにする
class HutApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val def = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { record(this, e) } catch (x: Throwable) {}
            def?.uncaughtException(t, e)
        }
    }

    companion object {
        fun record(app: android.content.Context, e: Throwable) {
            val sw = StringWriter(); e.printStackTrace(PrintWriter(sw))
            val text = sw.toString()
            val ed = app.getSharedPreferences("hut", MODE_PRIVATE).edit()
                .putString("last_crash", SimpleDateFormat("M/d HH:mm:ss", Locale.JAPAN).format(Date()) + "\n" + text.take(6000))
                .putBoolean("crash_seen", false)
            if (text.contains("LockActivity")) ed.putBoolean("lk_on", false)
            ed.commit()
        }
    }
}
