package com.oracle.answerbook

import android.util.Log
import android.view.View
import com.oracle.probe.Refl
import java.lang.reflect.Method

/**
 * 答案、历史等普通界面的墨水屏刷新控制。原生直写不经过这里。
 *
 * 所有 ViewAPI 方法都是 static，不需要 receiver。类不存在时全部退化为空操作。
 */
object EinkRefresh {

    private const val TAG = "EinkRefresh"

    private var viewApi: Class<*>? = null
    private var setUpdateModeM: Method? = null
    private var invalidateM: Method? = null
    private var postInvalidateM: Method? = null

    /** 设备上是否真的有这套 API */
    var available = false
        private set

    /** DU 值用于设备诊断。 */
    var modeFast: Int? = null
    /** 普通页面使用的灰阶模式。 */
    var modeClean: Int? = null
    /** 整屏强制重刷 */
    var modeForce: Int? = null

    /** 当前写字模式的名字，供设置页展示 */
    var fastModeName: String = "UI_EINK_DU_PART_MODE"
        private set

    fun init() {
        val c = Refl.loadClass("android.eink.api.ViewAPI") ?: run {
            Log.i(TAG, "设备没有 android.eink.api.ViewAPI，刷新控制退化为空操作")
            return
        }
        viewApi = c
        setUpdateModeM = pick(c, "setUpdateMode", 2)
        invalidateM = pick(c, "invalidate", 2)
        postInvalidateM = pick(c, "postInvalidate", 2)
        modeFast = Refl.staticInt(c, "UI_EINK_DU_PART_MODE")
        modeClean = Refl.staticInt(c, "UI_EINK_GC16_PART_MODE")
        modeForce = Refl.staticInt(c, "EINK_FORCE_REFRESH")

        available = setUpdateModeM != null
        Log.i(
            TAG,
            "EinkRefresh 就绪 available=$available fast=$modeFast clean=$modeClean force=$modeForce"
        )
    }

    private fun pick(c: Class<*>, name: String, argCount: Int): Method? =
        c.declaredMethods.firstOrNull {
            it.name == name && it.parameterTypes.size == argCount &&
                View::class.java.isAssignableFrom(it.parameterTypes[0]) &&
                it.parameterTypes[1] == Integer.TYPE
        }?.also { it.isAccessible = true }

    /** 切到某个刷新模式。传 null 或设备不支持时什么都不做。 */
    fun setMode(target: View, mode: Int?) {
        if (mode == null) return
        val m = setUpdateModeM ?: return
        try {
            m.invoke(null, target, mode)
        } catch (t: Throwable) {
            Log.w(TAG, "setUpdateMode 失败 mode=$mode", t)
        }
    }

    /**
     * 强制整屏重刷，用来清残影。
     *
     * 注意：只设模式不会触发刷新 —— 帧缓冲内容没变的话墨水屏不会动。
     * 所以这里直接调 `invalidate(view, EINK_FORCE_REFRESH)`。
     */
    fun clearGhosting(target: View): Boolean {
        val force = modeForce ?: return false
        for (m in listOf(invalidateM, postInvalidateM)) {
            if (m == null) continue
            try {
                m.invoke(null, target, force)
                Log.i(TAG, "${m.name}(view, $force) 已调用")
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "${m.name} 失败", t)
            }
        }
        return false
    }

    /**
     * 用指定的模式重刷某个 View（局部刷新）。
     *
     * 显示渐显动画这种需要灰阶的场合，要用带灰阶的模式（GC16 系列），
     * DU 只有 1 位灰阶，画不出渐变。
     */
    fun refreshWith(target: View, mode: Int?) {
        val m = mode ?: return
        val f = invalidateM ?: postInvalidateM ?: return
        try {
            f.invoke(null, target, m)
        } catch (t: Throwable) {
            Log.w(TAG, "refreshWith 失败", t)
        }
    }

    /**
     * 页面进入静止状态：切回干净模式，并强制整屏重刷一次。
     *
     * 必须显式调用 —— 这台设备给第三方 App 的默认波形就是 DU（epdcMode=1），
     * 不动手切的话整个界面都会慢慢叠出残影。
     */
    fun settle(target: View) {
        setMode(target, modeClean)
        target.postDelayed({ clearGhosting(target) }, 120)
    }

    /** 供设置页遍历可选模式用 */
    fun allModes(): List<Pair<String, Int>> {
        val c = viewApi ?: return emptyList()
        return Refl.intConstants(c).filter { it.first.startsWith("UI_EINK_") }
    }
}
