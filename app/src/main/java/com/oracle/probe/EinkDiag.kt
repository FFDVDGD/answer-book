package com.oracle.probe

import android.app.Activity
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import com.oracle.answerbook.Refl
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * 华为手写路径的逐步诊断。
 *
 * 背景：HWSurfaceView.a() 会反射 SurfaceView 的 5 个私有字段，但整个反射块被
 * try/catch 包住且只 printStackTrace()，失败是静默的。之后无条件 new FBHandSurface()，
 * 所以 getFBSurface() 永远返回非 null —— 看不出到底哪一步断了。
 *
 * 这个诊断把每一步拆开单独执行并记录结果。
 */
object EinkDiag {

    private const val SV = "android.view.SurfaceView"

    fun run(activity: Activity, hwSurfaceView: Any?, inkView: View) {
        ProbeLog.section("D1 反射 SurfaceView 私有字段（HWSurfaceView 的核心依赖）")
        val fields = listOf("mSurfaceLock", "mSurfaceHolder", "mSurfaceControl", "mRequestedWidth", "mRequestedHeight")
        var okCount = 0
        for (n in fields) {
            val r = tryField(hwSurfaceView, n)
            if (r.startsWith("OK")) okCount++ else ProbeLog.d("  $n -> $r")
            if (r.startsWith("OK")) ProbeLog.d("  $n -> $r")
        }
        ProbeLog.d("REFLECT_SUMMARY ok=$okCount/${fields.size}")
        if (okCount < fields.size) {
            ProbeLog.d("  >>> 反射被拦。HWSurfaceView 内部同样会被拦，且是静默失败。")
        } else {
            ProbeLog.d("  >>> 反射全部通过。HWSurfaceView 内部不会因反射失败。")
        }

        ProbeLog.section("D2 HWSurfaceView 实际状态")
        if (hwSurfaceView == null) {
            ProbeLog.d("  HWSurfaceView 不存在，跳过")
        } else {
            ProbeLog.d("  class = ${hwSurfaceView.javaClass.name}")
            ProbeLog.d("  is SurfaceView = ${hwSurfaceView is SurfaceView}")
            if (hwSurfaceView is SurfaceView) {
                val surf: Surface? = try {
                    hwSurfaceView.holder.surface
                } catch (t: Throwable) {
                    ProbeLog.e("  getHolder().getSurface() 失败", t)
                    null
                }
                ProbeLog.d("  Surface = $surf")
                ProbeLog.d("  Surface.isValid = ${surf?.isValid}")
                ProbeLog.d("  Surface.toString = ${surf?.toString()}")
            }
            ProbeLog.d("  getActiveBuffer() = ${callForString(hwSurfaceView, "getActiveBuffer")}")
            ProbeLog.d("  getLayoutTitle() = ${callForString(hwSurfaceView, "getLayoutTitle")}")
            val lockResult = callForString(hwSurfaceView, "lockActiveBuffer")
            ProbeLog.d("  lockActiveBuffer() = $lockResult")
            // 立刻解锁，否则后续任何 lock 都会撞 "already locked"
            invoke(hwSurfaceView, "unlockActiveBuffer", arrayOf())
            ProbeLog.d("  unlockActiveBuffer() 已调用")
            ProbeLog.d("  getFBSurface() = ${callForString(hwSurfaceView, "getFBSurface")}")
            ProbeLog.d("  isAttachedToWindow = ${(hwSurfaceView as? View)?.isAttachedToWindow}")
            ProbeLog.d("  width x height = ${(hwSurfaceView as? View)?.width} x ${(hwSurfaceView as? View)?.height}")
            ProbeLog.d("  visibility = ${(hwSurfaceView as? View)?.visibility}")
        }

        ProbeLog.section("D3 直接调用 BLOCKED 标记的方法（验证隐藏API策略是否真的生效）")
        val surface: Surface? = (hwSurfaceView as? SurfaceView)?.let {
            try { it.holder.surface } catch (t: Throwable) { null }
        }
        // SurfaceAPI.prepareBindFBSurface(Surface) —— DEX 里标了 hiddenapi:BLOCKED
        tryStatic("android.eink.api.SurfaceAPI", "prepareBindFBSurface", arrayOf(surface))
        // SurfaceAPI.addEpdc(Surface, int[])
        tryStatic("android.eink.api.SurfaceAPI", "addEpdc", arrayOf(surface, intArrayOf()))
        // SurfaceAPI.lock(Surface)
        tryStatic("android.eink.api.SurfaceAPI", "lock", arrayOf(surface))
        // 对照组：ViewAPI.setUpdateMode(View, int) —— 无 hiddenapi 标记，已知可用
        tryStatic("android.eink.api.ViewAPI", "setUpdateMode", arrayOf(inkView, 2))

        ProbeLog.section("D4 动态代理实现 IAhwTouchListener")
        val listener = buildAhwListener()
        if (listener == null) {
            ProbeLog.d("  代理创建失败")
        } else {
            ProbeLog.d("  代理创建成功：${listener.javaClass.name}")
            ProbeLog.d("  接口方法：")
            for (m in listener.javaClass.interfaces.firstOrNull()?.declaredMethods ?: emptyArray()) {
                ProbeLog.d("    ${Refl.methodSignature(m)}")
            }
        }

        ProbeLog.section("D5 手动完成 HWSurfaceView 应该做的事")
        if (surface != null && listener != null) {
            val fbh = try { callForObject(hwSurfaceView, "getFBSurface") } catch (t: Throwable) { null }
            if (fbh == null) {
                ProbeLog.d("  拿不到 FBHandSurface")
            } else {
                invoke(fbh, "setAutoHandWrite", arrayOf(true))
                invoke(fbh, "setNeedAddDownEvent", arrayOf(true))
                invoke(fbh, "setAhwToolTypes", arrayOf(intArrayOf(2, 1)))
                invoke(fbh, "setAhwTouchListener", arrayOf(listener))
                invoke(fbh, "setAhwPen", arrayOf(0, 4.0f, 0))
                ProbeLog.d("  已尝试手动配置 FBHandSurface")
            }
        } else {
            ProbeLog.d("  Surface 或 listener 缺失，跳过")
        }
    }

    // ------------------------------------------------------------------

    private fun tryField(target: Any?, name: String): String {
        if (target == null) return "SKIP (target null)"
        return try {
            val c = Class.forName(SV)
            val f: Field = c.getDeclaredField(name)
            f.isAccessible = true
            val v = try { f.get(target) } catch (t: Throwable) { "<get失败:${t.javaClass.simpleName}>" }
            val s = v?.toString() ?: "null"
            "OK type=${f.type.simpleName} value=${if (s.length > 60) s.substring(0, 60) else s}"
        } catch (t: Throwable) {
            "FAIL ${t.javaClass.name}: ${t.message}"
        }
    }

    private fun tryStatic(className: String, method: String, args: Array<out Any?>) {
        val c = Refl.loadClass(className)
        if (c == null) { ProbeLog.d("  $className.$method -> 类不存在"); return }
        val cands = c.declaredMethods.filter { it.name == method && it.parameterTypes.size == args.size }
        if (cands.isEmpty()) {
            ProbeLog.d("  $className.$method(${args.size} args) -> 方法不存在")
            return
        }
        for (m in cands) {
            try {
                m.isAccessible = true
                val r = m.invoke(null, *args)
                ProbeLog.d("  $className.$method -> OK 返回 $r")
                ProbeLog.d("CALL_RESULT $className.$method status=OK")
                return
            } catch (t: Throwable) {
                val cause = t.cause ?: t
                ProbeLog.d("  $className.$method -> FAIL ${cause.javaClass.name}: ${cause.message}")
                ProbeLog.d("CALL_RESULT $className.$method status=FAIL ${cause.javaClass.simpleName}")
                return
            }
        }
    }

    private fun invoke(target: Any, name: String, args: Array<out Any?>) {
        val ms = target.javaClass.declaredMethods.filter { it.name == name && it.parameterTypes.size == args.size }
        for (m in ms) {
            try {
                m.isAccessible = true
                m.invoke(target, *args)
                ProbeLog.d("    $name -> OK")
                return
            } catch (t: Throwable) {
                val cause = t.cause ?: t
                ProbeLog.d("    $name -> FAIL ${cause.javaClass.name}: ${cause.message}")
            }
        }
    }

    private fun callForString(target: Any?, name: String): String {
        if (target == null) return "<null target>"
        return try {
            val m = target.javaClass.declaredMethods.first { it.name == name }
            m.isAccessible = true
            m.invoke(target).toString()
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            "<${cause.javaClass.simpleName}: ${cause.message}>"
        }
    }

    private fun callForObject(target: Any?, name: String): Any? {
        if (target == null) return null
        return try {
            val m = target.javaClass.declaredMethods.first { it.name == name }
            m.isAccessible = true
            m.invoke(target)
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * 用动态代理实现 IAhwTouchListener。
     * 接口在 boot classpath 上，所以必须用 bootstrap classloader（传 null）。
     * 回调里把点喂给 InkCollector。
     */
    fun buildAhwListener(): Any? {
        return try {
            val iface = Class.forName("android.eink.view.IAhwTouchListener")
            Proxy.newProxyInstance(
                null,
                arrayOf(iface)
            ) { _, method, args ->
                when (method.name) {
                    "onAhwAddPoint" -> {
                        pointCount++
                        // (toolType, x, y, time, pressure) -> 喂给采集器
                        val tt = (args?.getOrNull(0) as? Int) ?: 0
                        val x = (args?.getOrNull(1) as? Float) ?: 0f
                        val y = (args?.getOrNull(2) as? Float) ?: 0f
                        val tm = (args?.getOrNull(3) as? Long) ?: 0L
                        val pr = (args?.getOrNull(4) as? Float) ?: 0f
                        // 量一下华为 native 侧把点交给我们时，已经晚了多少
                        if (tm > 0L) {
                            val d = android.os.SystemClock.uptimeMillis() - tm
                            ahwDeltaMs = d
                            if (d > ahwMaxDeltaMs) ahwMaxDeltaMs = d
                        }
                        InkCollector.addPoint(tt, x, y, tm, pr)
                        if (pointCount % 20 == 1) {
                            ProbeLog.d(
                                "AHW_POINT count=$pointCount tool=$tt x=$x y=$y pressure=$pr" +
                                    " tm=$tm now=${android.os.SystemClock.uptimeMillis()}" +
                                    " delta=${ahwDeltaMs}ms"
                            )
                        }
                    }
                    "onAhwAddTrack" -> {
                        trackCount++
                        InkCollector.endTrack()
                        ProbeLog.d("AHW_TRACK count=$trackCount args=${args?.joinToString()}")
                    }
                    "onAhwSetPen" -> {
                        ProbeLog.d("AHW_SETPEN args=${args?.joinToString()}")
                    }
                }
                when (method.returnType) {
                    Void.TYPE -> null
                    Integer.TYPE -> 0
                    java.lang.Boolean.TYPE -> false
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    else -> null
                }
            }
        } catch (t: Throwable) {
            ProbeLog.e("  动态代理创建失败", t)
            null
        }
    }

    @Volatile var pointCount = 0
    @Volatile var trackCount = 0

    /** 华为 native 把点交给我们时已经晚了多少（ms），-1 = 还没收到点 */
    @Volatile var ahwDeltaMs = -1L
    @Volatile var ahwMaxDeltaMs = 0L
}
