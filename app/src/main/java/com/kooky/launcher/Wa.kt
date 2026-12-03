package com.kooky.launcher

import android.graphics.Color

// Hut の色：Apple のシステムカラー（iOS のライト／ダーク）
// 名前は庵のコードと共通にしてあるので、中身だけ Apple の色に置き換えている
object Wa {
    val SUMI = Color.parseColor("#000000")        // ダークの背景（iOS ダーク）
    val SHIRONERI = Color.parseColor("#F2F2F7")   // ライトの背景（iOS systemGroupedBackground）
    val AI = Color.parseColor("#000000")          // ライトの文字（label）
    val TORINOKO = Color.parseColor("#FFFFFF")    // ダークの文字（label）
    val KAMENOZOKI = Color.parseColor("#AEAEB2")  // systemGray2
    val KAMENOZOKI70 = Color.parseColor("#99EBEBF5") // ダークの補足（secondaryLabel）
    val RIKYU = Color.parseColor("#8E8E93")       // systemGray
    val BENIHI = Color.parseColor("#007AFF")      // systemBlue（初期のアクセント）
    val WAKATAKE = Color.parseColor("#34C759")    // systemGreen：充電中
    val KARAKURENAI = Color.parseColor("#FF3B30") // systemRed：残りわずか
    val UKON = Color.parseColor("#FF9500")        // systemOrange：雷

    // カード（グループの白い板）の色
    fun card(light: Boolean) = if (light) Color.WHITE else Color.parseColor("#1C1C1E")

    // アクセントカラー。設定の「アクセントカラー」で10色から選べる。初期値はブルー
    const val KEY_ACCENT = "hut_accent"     // 保存値：Wa.PICK の番号 0〜9
    const val DEFAULT_ACCENT = 0
    var accent: Int = BENIHI
        private set
    var accentIndex: Int = DEFAULT_ACCENT
        private set

    fun setAccent(i: Int) {
        accentIndex = i.coerceIn(0, PICK.size - 1)
        accent = PICK[accentIndex]
    }

    fun loadAccent(ctx: android.content.Context) {
        setAccent(ctx.getSharedPreferences("usage", android.content.Context.MODE_PRIVATE)
            .getInt(KEY_ACCENT, DEFAULT_ACCENT))
    }

    fun bg(light: Boolean) = if (light) SHIRONERI else SUMI
    fun ink(light: Boolean) = if (light) AI else TORINOKO
    fun sub(light: Boolean) = if (light) Color.parseColor("#8A8A8E") else KAMENOZOKI70
    fun line(light: Boolean) = if (light) Color.parseColor("#C6C6C8") else Color.parseColor("#38383A")

    // Apple の標準色 10色（5色×2行）
    val PICK_NAMES = arrayOf("ブルー", "インディゴ", "パープル", "ピンク", "レッド",
        "オレンジ", "イエロー", "グリーン", "ティール", "グラファイト")
    val PICK = intArrayOf(
        Color.parseColor("#007AFF"), Color.parseColor("#5856D6"), Color.parseColor("#AF52DE"),
        Color.parseColor("#FF2D55"), Color.parseColor("#FF3B30"), Color.parseColor("#FF9500"),
        Color.parseColor("#FFCC00"), Color.parseColor("#34C759"), Color.parseColor("#30B0C7"),
        Color.parseColor("#8E8E93"))
}
