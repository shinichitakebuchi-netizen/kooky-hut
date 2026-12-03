package com.kooky.launcher

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast

// YouTube アプリの「共有」→「庵」で呼ばれる画面（見えない）
// 動画の ID と、今の再生位置を受け取って、YouTube アプリを一時停止し、ホームに戻る
class YtShareActivity : Activity() {

    companion object {
        const val PREFS = "usage"

        // youtu.be/ID ・ watch?v=ID ・ /shorts/ID ・ /live/ID ・ /embed/ID から ID を取り出す
        fun videoId(text: String): String? {
            val pats = listOf(
                Regex("youtu\\.be/([A-Za-z0-9_-]{11})"),
                Regex("[?&]v=([A-Za-z0-9_-]{11})"),
                Regex("/(?:shorts|live|embed)/([A-Za-z0-9_-]{11})"))
            for (p in pats) p.find(text)?.let { return it.groupValues[1] }
            return null
        }

        // URL に t=（秒）があれば使う
        fun startFromUrl(text: String): Int? =
            Regex("[?&]t=(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = (intent?.getStringExtra(Intent.EXTRA_TEXT) ?: intent?.dataString ?: "")
        val id = videoId(text)
        if (id == null) {
            Toast.makeText(this, "YouTube の動画のリンクが見つかりませんでした", Toast.LENGTH_SHORT).show()
            finish(); return
        }
        val title = intent?.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()

        // YouTube アプリを止めて、今の位置を読む（通知の読み取りの許可が必要）
        var pos = startFromUrl(text) ?: 0
        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val list = msm.getActiveSessions(ComponentName(this, NotificationService::class.java))
            val yt = list.firstOrNull { it.packageName == "com.google.android.youtube" }
            val st = yt?.playbackState
            if (st != null && st.position >= 0) {
                var p = st.position
                if (st.state == PlaybackState.STATE_PLAYING) {
                    p += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
                }
                pos = (p / 1000).toInt()
            }
            yt?.transportControls?.pause()
        } catch (e: Exception) { }

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("yt_on", true)
            .putString("yt_id", id)
            .putString("yt_title", title)
            .putInt("yt_pos", pos)
            .putLong("yt_rev", System.currentTimeMillis())   // 新しく受け取った印
            .apply()

        // ホーム（庵）へ
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
