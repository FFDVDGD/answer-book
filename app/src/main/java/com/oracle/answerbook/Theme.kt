package com.oracle.answerbook

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.WindowManager

/**
 * 深浅两套配色。
 *
 * 墨水屏没有背光，"深色"就是把纸和墨反过来 —— 黑底白字。这样在暗处不刺眼，
 * 而且黑底本身不耗刷新（像素保持不动），比白底更不容易留残影。
 */
object Theme {

    fun paper(t: AppTheme): Int = if (t == AppTheme.DARK) Color.BLACK else Color.WHITE

    fun ink(t: AppTheme): Int = if (t == AppTheme.DARK) Color.WHITE else Color.BLACK

    /** 次要文字 / 分隔线 */
    fun subtle(t: AppTheme): Int =
        if (t == AppTheme.DARK) Color.rgb(0x88, 0x88, 0x88) else Color.rgb(0x77, 0x77, 0x77)

    /** 按钮背景 */
    fun buttonBg(t: AppTheme): Int =
        if (t == AppTheme.DARK) Color.rgb(0x2A, 0x2A, 0x2A) else Color.rgb(0xEC, 0xEC, 0xEC)

    /** 按钮边框 */
    fun buttonStroke(t: AppTheme): Int =
        if (t == AppTheme.DARK) Color.rgb(0x55, 0x55, 0x55) else Color.rgb(0xCC, 0xCC, 0xCC)

    /** 主按钮（提问） */
    fun primaryBg(t: AppTheme): Int =
        if (t == AppTheme.DARK) Color.rgb(0xE8, 0xE8, 0xE8) else Color.rgb(0x1A, 0x1A, 0x1A)

    fun primaryText(t: AppTheme): Int =
        if (t == AppTheme.DARK) Color.BLACK else Color.WHITE

    /** 应用到窗口：状态栏也跟着反色，否则深色主题下顶栏还是亮的 */
    fun applyTo(activity: Activity, t: AppTheme) {
        val window = activity.window
        window.decorView.setBackgroundColor(paper(t))
        if (t == AppTheme.DARK) {
            window.statusBarColor = Color.BLACK
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = 0
        } else {
            window.statusBarColor = Color.WHITE
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
    }

    fun setKeepScreenOn(activity: Activity, on: Boolean) {
        if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}
