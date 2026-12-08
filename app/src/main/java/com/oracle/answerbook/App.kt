package com.oracle.answerbook

import android.app.Application
import android.util.Log

/**
 * 进程级初始化：设置和墨屏刷新控制在这里就绪，各页面不再各自 init。
 */
class App : Application() {

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        EinkRefresh.init()
        // 只打长度，绝不打 Key 本身
        Log.i(
            "AnswerBook",
            "settings baseUrl=${Store.settings.baseUrl}" +
                " unified=${Store.settings.unifiedModel}" +
                " model=${Store.settings.transcribeModel}" +
                " keyLen=${Store.settings.apiKey.length}" +
                " configured=${Store.settings.configured}"
        )
    }
}
