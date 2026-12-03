package com.kooky.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView

// ホームの上半分（時計などの場所）に固定で置く YouTube の埋め込みプレーヤー
// 置き方：0=余白をとる（細い枠）/ 1=横幅いっぱい / 2=上半分いっぱい（上下は黒帯）
@SuppressLint("SetJavaScriptEnabled")
class YtPanel(context: Context, private val onClose: () -> Unit) : FrameLayout(context) {

    companion object {
        val LAYOUT_NAMES = listOf("余白をとる", "横幅いっぱい", "上半分いっぱい")
        val LAYOUT_DESC = listOf("左右に余白を残して、細い枠で囲む", "画面の端から端まで", "時計の場所いっぱいまで（上下は黒帯）")
    }

    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private val main = Handler(Looper.getMainLooper())

    private val frame = FrameLayout(context)          // 動画の枠
    private val web = WebView(context)
    private val close = TextView(context)
    private var videoId = ""
    var lastPos = 0                                    // プレーヤーから届く今の位置（秒）
        private set
    var onPos: ((Int) -> Unit)? = null

    init {
        web.setBackgroundColor(Color.BLACK)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false   // 開いたらそのまま流す
        web.webViewClient = WebViewClient()
        web.webChromeClient = WebChromeClient()
        web.addJavascriptInterface(object {
            @JavascriptInterface fun pos(s: Int) { lastPos = s; main.post { onPos?.invoke(s) } }
        }, "Iori")
        frame.addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(frame)

        close.apply {
            text = "×"; textSize = 16f; gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { onClose() }
        }
        addView(close, LayoutParams(dp(32), dp(28)))
    }

    // 色合い（墨／白練）に合わせて、枠と×の色を変える
    fun setColors(ink: Int, line: Int) {
        close.setTextColor(ink)
        frame.tag = line
    }

    // 置き方に合わせて、動画の枠の位置と大きさを決める（w,h は時計の場所の大きさ）
    fun arrange(layout: Int, w: Int, h: Int) {
        val side = if (layout == 0) dp(22) else 0
        val fw = w - side * 2
        val fh = if (layout == 2) h - dp(36) else minOf((fw * 9f / 16f).toInt(), h - dp(36))
        val top = maxOf(0, (h - fh - dp(30)) / 2)
        frame.layoutParams = LayoutParams(fw, fh).apply { leftMargin = side; topMargin = top }
        frame.background = if (layout == 0) GradientDrawable().apply {
            setColor(Color.BLACK); cornerRadius = dp(2).toFloat()
            setStroke(dp(1), (frame.tag as? Int) ?: Wa.RIKYU)
        } else null
        frame.setPadding(if (layout == 0) dp(1) else 0, if (layout == 0) dp(1) else 0,
            if (layout == 0) dp(1) else 0, if (layout == 0) dp(1) else 0)
        frame.clipToOutline = true
        // ×は動画の右下の外
        close.layoutParams = LayoutParams(dp(32), dp(28)).apply {
            leftMargin = side + fw - dp(32); topMargin = top + fh + dp(2)
        }
        requestLayout()
    }

    // 動画を読み込む（start 秒から）
    fun load(id: String, start: Int) {
        videoId = id
        val html = """
<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{width:100%;height:100%}</style></head>
<body><div id="p"></div>
<script src="https://www.youtube.com/iframe_api"></script>
<script>
var player;
function onYouTubeIframeAPIReady(){
  player=new YT.Player('p',{width:'100%',height:'100%',videoId:'$id',
    playerVars:{autoplay:1,playsinline:1,start:$start,rel:0,modestbranding:1},
    events:{onReady:function(e){e.target.playVideo();},
            onStateChange:function(e){ if(e.data===0){ e.target.seekTo(0); e.target.playVideo(); } }}});
  setInterval(function(){ try{ Iori.pos(Math.floor(player.getCurrentTime())); }catch(x){} },2000);
}
function pauseV(){ try{player.pauseVideo();}catch(x){} }
function playV(){ try{player.playVideo();}catch(x){} }
</script></body></html>"""
        // https の元（リファラー）がないと埋め込みが断られることがあるので、元のURLを付けて読む
        web.loadDataWithBaseURL("https://shinichitakebuchi-netizen.github.io/", html, "text/html", "utf-8", null)
    }

    fun pause() { web.evaluateJavascript("pauseV()", null); web.onPause() }
    fun resume() { web.onResume(); web.evaluateJavascript("playV()", null) }

    fun destroy() {
        try {
            web.stopLoading(); web.loadUrl("about:blank")
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        } catch (e: Exception) {}
    }
}
