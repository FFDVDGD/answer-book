package com.oracle.probe

import com.oracle.answerbook.Refl
import java.lang.reflect.Modifier

/**
 * 探针专用的反射报告：结果写进 ProbeLog（屏幕 + logcat）。
 * 纯反射工具本体在 com.oracle.answerbook.Refl，核心代码不依赖探针。
 */

fun Refl.reportClass(name: String): Class<*>? {
    val c = loadClass(name)
    if (c == null) {
        ProbeLog.d("  [缺失] $name")
    } else {
        ProbeLog.d("  [可用] $name")
    }
    return c
}

fun Refl.dumpConstructors(c: Class<*>) {
    val cs = c.declaredConstructors.filter { Modifier.isPublic(it.modifiers) }
    ProbeLog.d("  ${c.name} 共 ${cs.size} 个 public 构造器：")
    for (k in cs) {
        val params = k.parameterTypes.joinToString(", ") { it.simpleName }
        ProbeLog.d("    <init>($params)")
    }
}

/**
 * 尝试打开隐藏 API 豁免。Android 10 上这个方法通常还能用。
 * 成功的话后面所有 android.eink.* 调用都不再受 hiddenapi 策略限制。
 */
fun Refl.tryBypassHiddenApi(): Boolean {
    return try {
        val vmRuntime = Class.forName("dalvik.system.VMRuntime")
        val getRuntime = vmRuntime.getDeclaredMethod("getRuntime")
        getRuntime.isAccessible = true
        val runtime = getRuntime.invoke(null)
        val setExemptions = vmRuntime.getDeclaredMethod(
            "setHiddenApiExemptions", Array<String>::class.java
        )
        setExemptions.isAccessible = true
        setExemptions.invoke(runtime, arrayOf("L"))
        true
    } catch (t: Throwable) {
        ProbeLog.e("hidden API 豁免失败", t)
        false
    }
}
