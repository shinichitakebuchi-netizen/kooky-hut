package com.kooky.launcher

import android.content.Context
import android.graphics.Typeface

// Hut の文字：Inter（英数字。SIL Open Font License 1.1）。日本語は端末の標準の文字で表示される
// （Apple の SF Pro はアプリへの同梱が許可されていないので、近い形の Inter を使う）
object AppFonts {
    val names = listOf("Inter")
    val order = listOf(0)
    private val cache = HashMap<Int, Typeface>()

    fun typeface(ctx: Context, i: Int): Typeface = cache.getOrPut(0) {
        try { ctx.resources.getFont(R.font.inter) } catch (e: Exception) { null } ?: Typeface.DEFAULT
    }
}
