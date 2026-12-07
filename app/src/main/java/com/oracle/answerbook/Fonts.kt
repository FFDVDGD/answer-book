package com.oracle.answerbook

import android.content.Context
import android.graphics.Typeface
import android.util.Log

/**
 * 答案正文可选的字形。
 *
 * 这台设备**没有中文手写体** —— `/system/fonts` 里只有 ComingSoon 和 DancingScript 两款
 * 手写体，而且都是拉丁字形；中文只有 HarmonyOS Sans、Noto Sans CJK、Noto Serif CJK。
 * 所以随包带了一份霞鹜文楷（楷体骨架，SIL OFL 1.1，可自由分发），
 * 它是这几个选项里唯一能给中文带来手写感的。
 */
enum class FontChoice(val label: String) {
    KAI("楷体（手写感）"),
    SANS("黑体（系统默认）"),
    SERIF("宋体（书本感）"),
    SCRIPT("手写体（仅拉丁字母）"),
    MONO("等宽");

    companion object {
        fun from(name: String?): FontChoice =
            values().firstOrNull { it.name == name } ?: KAI
    }
}

object Fonts {

    private const val TAG = "Fonts"
    private const val ASSET = "fonts/LXGWWenKaiLite-Regular.ttf"

    private val cache = HashMap<FontChoice, Typeface>()
    private var bundled: Typeface? = null
    private var bundledTried = false

    @Synchronized
    fun of(context: Context, choice: FontChoice): Typeface {
        cache[choice]?.let { return it }
        val tf = when (choice) {
            FontChoice.KAI -> bundled(context) ?: Typeface.SANS_SERIF
            FontChoice.SANS -> Typeface.create("sans-serif", Typeface.NORMAL)
            FontChoice.SERIF -> Typeface.create("serif", Typeface.NORMAL)
            FontChoice.SCRIPT -> Typeface.create("casual", Typeface.NORMAL)
            FontChoice.MONO -> Typeface.MONOSPACE
        }
        cache[choice] = tf
        return tf
    }

    /** 13MB 的字体只解析一次，之后复用 */
    @Synchronized
    private fun bundled(context: Context): Typeface? {
        bundled?.let { return it }
        if (bundledTried) return null
        bundledTried = true
        return try {
            Typeface.createFromAsset(context.applicationContext.assets, ASSET)
                .also { bundled = it }
        } catch (t: Throwable) {
            Log.w(TAG, "随包字体加载失败，回退系统黑体", t)
            null
        }
    }
}
