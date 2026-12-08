package com.oracle.answerbook

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 反射工具：所有调用都吞掉异常并返回 null / 空结果 ——
 * 厂商 API 不存在时优雅退化，不能因为一项失败就崩掉。
 *
 * 只放纯反射，不做任何输出；探针用的报告函数（写屏幕 + logcat）
 * 在 com.oracle.probe.ProbeRefl 里以扩展函数提供。
 */
object Refl {

    fun loadClass(name: String): Class<*>? = try {
        Class.forName(name)
    } catch (t: Throwable) {
        null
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
    private fun allFields(c: Class<*>): List<Field> {
        val out = ArrayList<Field>()
        var k: Class<*>? = c
        while (k != null && k != Any::class.java) {
            out.addAll(k.declaredFields)
            k = k.superclass
        }
        return out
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

    private fun staticField(c: Class<*>, name: String): Field? = try {
        allFields(c).first { it.name == name }.also { it.isAccessible = true }
    } catch (t: Throwable) {
        null
    }

    fun staticInt(c: Class<*>, name: String): Int? = try {
        staticField(c, name)?.getInt(null)
    } catch (t: Throwable) {
        null
    }
}
