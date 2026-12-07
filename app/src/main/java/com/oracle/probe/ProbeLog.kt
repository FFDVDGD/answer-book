package com.oracle.probe

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.TextView

/**
 * 日志同时走 logcat（tag=ORACLE_PROBE）和屏幕。
 * 屏幕刷新被节流到 300ms，避免在手写路径上触发重绘。
 */
object ProbeLog {

    const val TAG = "ORACLE_PROBE"

    private val sb = StringBuilder()
    private var view: TextView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var pending = false

    fun attach(tv: TextView) {
        view = tv
        tv.text = sb.toString()
    }

    fun clear() {
        synchronized(sb) { sb.setLength(0) }
        schedule()
    }

    fun d(msg: String) {
        Log.i(TAG, msg)
        synchronized(sb) { sb.append(msg).append('\n') }
        schedule()
    }

    fun e(msg: String, t: Throwable? = null) {
        Log.e(TAG, msg, t)
        synchronized(sb) {
            sb.append("!! ").append(msg)
            if (t != null) {
                sb.append("  ->  ").append(t.javaClass.name).append(": ").append(t.message)
            }
            sb.append('\n')
        }
        schedule()
    }

    fun section(title: String) {
        d("")
        d("==== $title ====")
    }

    private fun schedule() {
        if (pending) return
        pending = true
        handler.postDelayed({
            pending = false
            val v = view ?: return@postDelayed
            val snapshot = synchronized(sb) { sb.toString() }
            v.text = snapshot
        }, 300)
    }
}
