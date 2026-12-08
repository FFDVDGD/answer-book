package com.oracle.answerbook.ui

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.oracle.answerbook.AppTheme
import com.oracle.answerbook.EinkRefresh
import com.oracle.answerbook.Store

/**
 * 所有书页的底座：壁纸 + 编织边框 + 莎草纸页面，内容摆在版框里。
 *
 * 墨屏规矩：页面静止时 [EinkRefresh.settle] 清残影；
 * 主题在设置里改过之后，回到任何一页都重建一次。
 */
abstract class BookActivity : Activity() {

    protected lateinit var root: FrameLayout
    protected lateinit var page: FrameLayout
    private var appliedTheme: AppTheme = AppTheme.LIGHT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedTheme = Store.settings.theme
        Ui.dark = appliedTheme == AppTheme.DARK
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Ui.paper))

        root = FrameLayout(this)
        root.addView(Ui.FrameView(this), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        page = FrameLayout(this)
        val inset = Ui.dpi(this, 45f)   // 壁纸 16 + 编织带 13 + 版框内留白 16
        page.setPadding(inset, inset, inset, inset)
        root.addView(page, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        setContentView(root)
        immersive()
    }

    /** 沉浸式：藏状态栏和导航栏，整屏都是书页；边缘 swipe 临时唤出后自动再藏 */
    private fun immersive() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    override fun onResume() {
        super.onResume()
        if (Store.settings.theme != appliedTheme) {
            recreate()
            return
        }
        Ui.dark = appliedTheme == AppTheme.DARK
        root.postDelayed({ EinkRefresh.settle(root) }, 200)
    }

    /** 状态切换后把整页刷干净 */
    protected fun settle() {
        root.post { EinkRefresh.settle(root) }
    }
}
