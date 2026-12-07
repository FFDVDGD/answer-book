package com.oracle.probe

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 反射工具：所有调用都吞掉异常并把失败原因写进日志，探针不能因为一项失败就崩掉。 */
object Refl {

    fun loadClass(name: String): Class<*>? = try {
        Class.forName(name)
    } catch (t: Throwable) {
        null
    }

    fun reportClass(name: String): Class<*>? {
        val c = loadClass(name)
        if (c == null) {
            ProbeLog.d("  [缺失] $name")
        } else {
            ProbeLog.d("  [可用] $name")
        }
        return c
    }

    fun methodSignature(m: Method): String {
        val params = m.parameterTypes.joinToString(", ") { it.simpleName }
        return "${m.returnType.simpleName} ${m.name}($params)"
    }

    /** 沿继承链收集全部方法 —— declaredMethods 不含继承成员，而 HWEditView 继承自 HWEraserView */
    fun allMethods(c: Class<*>): List<Method> {
        val out = ArrayList<Method>()
        var k: Class<*>? = c
        while (k != null && k != Any::class.java) {
            out.addAll(k.declaredMethods)
            k = k.superclass
        }
        return out
    }

    /** 沿继承链收集全部字段 */
    fun allFields(c: Class<*>): List<Field> {
        val out = ArrayList<Field>()
        var k: Class<*>? = c
        while (k != null && k != Any::class.java) {
            out.addAll(k.declaredFields)
            k = k.superclass
        }
        return out
    }

    fun dumpMethods(c: Class<*>, nameFilter: (String) -> Boolean = { true }) {
        val ms = c.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && nameFilter(it.name) }
            .sortedBy { it.name }
        ProbeLog.d("  ${c.name} 共 ${ms.size} 个 public 方法：")
        for (m in ms) ProbeLog.d("    ${methodSignature(m)}")
    }

    fun dumpConstructors(c: Class<*>) {
        val cs = c.declaredConstructors.filter { Modifier.isPublic(it.modifiers) }
        ProbeLog.d("  ${c.name} 共 ${cs.size} 个 public 构造器：")
        for (k in cs) {
            val params = k.parameterTypes.joinToString(", ") { it.simpleName }
            ProbeLog.d("    <init>($params)")
        }
    }

    fun intConstants(c: Class<*>): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        for (f in allFields(c)) {
            if (!Modifier.isStatic(f.modifiers)) continue
            if (f.type != Int::class.javaPrimitiveType) continue
            try {
                f.isAccessible = true
                out.add(f.name to f.getInt(null))
            } catch (_: Throwable) {
            }
        }
        return out.sortedBy { it.second }
    }

    fun staticField(c: Class<*>, name: String): Field? = try {
        allFields(c).first { it.name == name }.also { it.isAccessible = true }
    } catch (t: Throwable) {
        null
    }

    fun staticInt(c: Class<*>, name: String): Int? = try {
        staticField(c, name)?.getInt(null)
    } catch (t: Throwable) {
        null
    }

    /**
     * 尝试打开隐藏 API 豁免。Android 10 上这个方法通常还能用。
     * 成功的话后面所有 android.eink.* 调用都不再受 hiddenapi 策略限制。
     */
    fun tryBypassHiddenApi(): Boolean {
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
}
