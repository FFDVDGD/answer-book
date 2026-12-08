package com.oracle.probe

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.oracle.answerbook.Refl
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * M0 探针：验证 android.eink.* 在第三方 App 里的可访问性。
 * 结果同时打到 logcat（tag=ORACLE_PROBE）与屏幕。
 */
class ProbeActivity : Activity() {

    private lateinit var inkContainer: FrameLayout
    private lateinit var inkView: InkTestView
    private lateinit var rampView: RampView
    private lateinit var modeLabel: TextView
    private lateinit var statusLabel: TextView

    private var einkModeClass: Class<*>? = null
    private var viewApiClass: Class<*>? = null
    private var viewApiInstance: Any? = null
    private var uiModes: List<Pair<String, Int>> = emptyList()
    private var modeIndex = -1

    private var fbhSurface: Any? = null
    private var hwEditView: Any? = null
    private var hwSurfaceView: Any? = null
    private var fbhView: View? = null
    private var surfaceMode = 0          // 0=InkTestView  1=HWEditView  2=FBHandSurface
    private var activeSurface: View? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            // 落笔期间不刷新日志/状态：此时整窗是 DU 模式，文字更新会留残影
            if (!writingNow) updateStatus()
            handler.postDelayed(this, 1000)
        }
    }

    /** 笔是否正按在屏幕上（按着时整窗是 DU_PART，不能更新文字） */
    @Volatile private var writingNow = false

    // =====================================================================
    //  生命周期
    // =====================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()

        ProbeLog.section("设备")
        ProbeLog.d("model=${Build.MODEL}  device=${Build.DEVICE}  brand=${Build.BRAND}")
        ProbeLog.d("sdk=${Build.VERSION.SDK_INT}  release=${Build.VERSION.RELEASE}")
        ProbeLog.d("display=${Build.DISPLAY}")

        probeHiddenApi()
        probeClasses()
        probeEinkMode()
        probeViewApi()
        probeHandSurface()
        probeEditView()
        probeStylusFeature()
        // autoVerifyModes() 会把所有刷新模式在启动时轮一遍，屏幕留一堆残影，平时不跑
        mountMotionEventLayer()

        handler.postDelayed(ticker, 1000)
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }

    // =====================================================================
    //  探针
    // =====================================================================

    private fun probeHiddenApi() {
        ProbeLog.section("P0 隐藏 API 豁免")
        val ok = Refl.tryBypassHiddenApi()
        ProbeLog.d(if (ok) "  豁免成功：后续调用不受 hiddenapi 策略限制" else "  豁免失败：走正常策略")
    }

    private fun probeClasses() {
        ProbeLog.section("P1 类可访问性")
        for (n in CANDIDATE_CLASSES) Refl.reportClass(n)
    }

    private fun probeEinkMode() {
        ProbeLog.section("P2 EinkMode 常量表")
        val c = Refl.loadClass("android.eink.api.EinkMode")
        einkModeClass = c
        if (c == null) {
            ProbeLog.d("  类不存在，跳过")
            return
        }
        val all = Refl.intConstants(c)
        ProbeLog.d("  共 ${all.size} 个 int 常量")

        val ui = all.filter { it.first.startsWith("UI_EINK_") || it.first == "UI_DEFAULT_MODE" }
        val app = all.filter { it.first.startsWith("EINK_") }
        ProbeLog.d("  --- UI 层模式 (${ui.size}) ---")
        for ((n, v) in ui) ProbeLog.d("    $n = $v")
        ProbeLog.d("  --- 应用级模式 (${app.size}) ---")
        for ((n, v) in app) ProbeLog.d("    $n = $v")

        uiModes = ui
        if (uiModes.isNotEmpty()) {
            modeIndex = 0
            modeLabel.text = "当前模式：${uiModes[0].first} = ${uiModes[0].second}（未应用）"
        } else {
            modeLabel.text = "当前模式：EinkMode 里没有 UI_EINK_* 常量"
        }
    }

    private fun probeViewApi() {
        ProbeLog.section("P3 ViewAPI")
        val c = Refl.loadClass("android.eink.api.ViewAPI") ?: run {
            ProbeLog.d("  类不存在，跳过")
            return
        }
        viewApiClass = c
        Refl.dumpConstructors(c)

        val methods = c.declaredMethods.filter { Modifier.isPublic(it.modifiers) }
        ProbeLog.d("  共 ${methods.size} 个 public 方法：")
        for (m in methods.sortedBy { it.name }) ProbeLog.d("    ${Refl.methodSignature(m)}")

        val setMode = methods.filter { it.name == "setUpdateMode" }
        for (m in setMode) {
            ProbeLog.d("  setUpdateMode 修饰符: ${Modifier.toString(m.modifiers)}  静态=${Modifier.isStatic(m.modifiers)}")
        }

        if (setMode.any { !Modifier.isStatic(it.modifiers) }) {
            viewApiInstance = resolveReceiver(c)
            ProbeLog.d("  实例方法需要 receiver，解析结果 = ${viewApiInstance ?: "失败"}")
        }

        ProbeLog.d("  只读测试 getUpdateMode(inkContainer) = ${readUpdateMode(inkContainer)}")
    }

    private fun probeHandSurface() {
        ProbeLog.section("P4 FBHandSurface")
        val c = Refl.loadClass("android.eink.view.FBHandSurface") ?: run {
            ProbeLog.d("  类不存在，跳过")
            return
        }
        Refl.dumpConstructors(c)

        // 没有 public 构造器，找静态入口（工厂方法 / 单例字段）
        ProbeLog.d("  --- 静态方法 ---")
        for (m in c.declaredMethods.filter { Modifier.isStatic(it.modifiers) && Modifier.isPublic(it.modifiers) }
            .sortedBy { it.name }) {
            ProbeLog.d("    ${Refl.methodSignature(m)}")
        }
        ProbeLog.d("  --- 静态字段 ---")
        for (f in c.declaredFields.filter { Modifier.isStatic(it.modifiers) }) {
            ProbeLog.d("    ${Modifier.toString(f.modifiers)} ${f.type.simpleName} ${f.name}")
        }

        // 看 HWSurfaceView 能不能拿到一个 FBHandSurface
        ProbeLog.d("  --- HWSurfaceView ---")
        val sv = Refl.loadClass("android.eink.view.HWSurfaceView")
        if (sv != null) {
            Refl.dumpConstructors(sv)
            for (m in sv.declaredMethods.filter { Modifier.isPublic(it.modifiers) }
                .filter { it.name.contains("FBHand", true) || it.name.contains("Surface", true) }
                .sortedBy { it.name }) {
                ProbeLog.d("    ${Refl.methodSignature(m)}")
            }
            val svInst = tryConstruct(sv, this)
            if (svInst != null) {
                ProbeLog.d("  HWSurfaceView 构造成功：${svInst.javaClass.name}")
                if (svInst is View) {
                    hwSurfaceView = svInst
                    ProbeLog.d("  可挂载，用「切换手写层」按钮试")
                }
                for (m in sv.declaredMethods.filter {
                    it.parameterTypes.isEmpty() && it.returnType.name.contains("FBHand", true)
                }) {
                    try {
                        m.isAccessible = true
                        val r = m.invoke(svInst)
                        ProbeLog.d("    ${m.name}() -> $r")
                        if (r != null) fbhSurface = r
                    } catch (t: Throwable) {
                        ProbeLog.e("    ${m.name}() -> 失败", t)
                    }
                }
            } else {
                ProbeLog.d("  HWSurfaceView 构造失败")
            }
        } else {
            ProbeLog.d("  HWSurfaceView 类不存在")
        }

        if (fbhSurface == null) {
            ProbeLog.d("  暂时拿不到 FBHandSurface 实例，先挂 HWEditView 与自绘视图")
            return
        }
        val instance = fbhSurface!!
        ProbeLog.d("  已取得 FBHandSurface 实例：${instance.javaClass.name}")
        if (instance is View) {
            fbhView = instance
            ProbeLog.d("  是 View，可用「切换手写层」按钮挂载")
        }
    }

    private fun probeEditView() {
        ProbeLog.section("P5 HWEditView")
        val c = Refl.loadClass("android.eink.view.edit.HWEditView") ?: run {
            ProbeLog.d("  类不存在，跳过")
            return
        }
        Refl.dumpConstructors(c)
        val v = tryConstruct(c, this)
        if (v == null) {
            ProbeLog.d("  构造失败（已尝试 Context 构造器）")
            return
        }
        hwEditView = v
        ProbeLog.d("  构造成功：${v.javaClass.name}")
        if (v !is View) {
            ProbeLog.d("  注意：它不是 View")
            return
        }
        ProbeLog.d("  是 View，可用「切换手写层」按钮挂载")

        ProbeLog.d("  --- 关键方法 ---")
        for (m in v.javaClass.declaredMethods.filter { Modifier.isPublic(it.modifiers) }
            .filter {
                it.name in setOf(
                    "getTrackList", "setTrackList", "undo", "redo", "canUndo", "canRedo",
                    "clear", "setState", "getState", "setEraserRadius", "setEraseToolTypes",
                    "setHWTrackCreator", "getHWTrackCreator", "onTouchEvent"
                )
            }.sortedBy { it.name }) {
            ProbeLog.d("    ${Refl.methodSignature(m)}")
        }
        ProbeLog.d("  getTrackList() = ${callForString(v, "getTrackList")}")
    }

    /** 在三种手写层之间切换：自绘 / HWEditView / HWSurfaceView(内含 FBHandSurface) */
    private fun switchSurface() {
        // 只在「华为 AHW 层」和「纯 MotionEvent 层」之间来回切；
        // 裸 FBHandSurface 层已证明画不出墨迹，不再放进循环
        val order = mutableListOf<Int>()
        order.add(0)
        if (hwEditView is View) order.add(1)

        val cur = order.indexOf(surfaceMode)
        val prev = surfaceMode
        surfaceMode = order[(if (cur < 0) 0 else cur + 1) % order.size]
        // 离开 HWEditView 层就关掉 AHW，避免两条输入通道互相干扰
        if (prev == 1) setAhwEnabled(hwEditView as? View, false)

        inkContainer.removeAllViews()
        val v: View = when (surfaceMode) {
            1 -> hwEditView as View
            2 -> hwSurfaceView as View
            else -> inkView
        }
        activeSurface = v
        inkContainer.addView(v, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        // 切回 HWEditView 层：覆盖层重新挂上、AHW 重新打开；其他层彻底断开两条通道
        if (surfaceMode == 1) {
            val ov = inkOverlay ?: InkOverlayView(this).also { inkOverlay = it }
            ov.resetCommitted()
            inkContainer.addView(ov, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            setAhwEnabled(hwEditView as? View, true)
            InkCollector.onChanged = { ov.requestRefresh() }
        } else {
            InkCollector.onChanged = null
        }
        ProbeLog.d("LAYER layer=$surfaceMode name=${SURFACE_NAMES[surfaceMode]}")
        Toast.makeText(this, "已切到：${LAYER_NAMES[surfaceMode]}", Toast.LENGTH_LONG).show()
        ProbeLog.d("手写层切换到：${SURFACE_NAMES[surfaceMode]}（${v.javaClass.simpleName}）")
        when (surfaceMode) {
            1 -> ProbeLog.d("  在中间写字，然后点「读笔迹数」看 HWEditView 有没有收到")
            2 -> {
                ProbeLog.d("  这是华为原生低延迟手写层（内部 isAutoWrite=true）。重点看：")
                ProbeLog.d("   1) 笔迹跟不跟手  2) 有没有压感粗细  3) 松手后笔迹是否保留")
                callIfPresent(hwSurfaceView!!, "getFBSurface")
            }
            else -> ProbeLog.d("  自绘视图：右侧状态栏会显示压感/历史点/事件→绘制耗时")
        }
    }

    /**
     * 自动挂载 HWEditView（华为笔记同款）并配置好，然后周期性地报笔迹数。
     *
     * 为什么不用裸的 HWSurfaceView：
     * 实测笔事件全部收到了（1051 点 / 32 笔 / 压感正常），但屏幕上没有墨迹。
     * 华为笔记用的是 HWEditView —— 它内部会创建 track、画线、维护撤销栈。
     * 而且它需要 setHWTrackCreator(HWDefaultTrackCreator)，否则不知道怎么建笔迹。
     */
    private fun autoMountAndDiag() {
        val ev = hwEditView as? View
        if (ev == null) {
            ProbeLog.d("HWEditView 不可用，退回 HWSurfaceView 自动诊断")
            autoMountSurfaceView()
            return
        }
        ProbeLog.section("D0 HWEditView(输入) + InkOverlayView(自绘渲染)")
        setupHwEditView(ev)
        attachAhwListener(ev)

        inkContainer.removeAllViews()
        inkContainer.addView(ev, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        val ov = InkOverlayView(this)
        inkOverlay = ov
        inkContainer.addView(ov, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        activeSurface = ev
        surfaceMode = 1

        // ★ 实时刷新的关键：每个点到达就立刻请求重绘（postInvalidate 会合并同帧调用）
        //   之前挂在 300ms 定时器上，所以"有字迹但不实时"。
        InkCollector.onChanged = { ov.requestRefresh() }

        // 刷新模式：手写必须用最快的波形。
        // GC16_PART（=2）是 16 级灰度局部刷新，一次要 100~200ms，撑不住手写节奏 ——
        // 实测表现是"写的时候不出、停笔后才出现"。
        // DU 是最快的波形（纯黑白），手写只需要黑白，够用。
        // 用「模式 ▶」按钮可以逐个对比。
        val du = uiModes.toMap()["UI_EINK_DU_PART_MODE"]
        if (du != null) {
            applyModeTo(inkContainer, "UI_EINK_DU_PART_MODE", du)
            ProbeLog.d("写字区刷新模式 = DU_PART（最快波形，纯黑白）")
        }

        // 自测：先注入一条测试笔迹，验证渲染链路（不需要手写笔）
        handler.postDelayed({
            InkCollector.injectTestStroke(inkContainer.width.toFloat(), inkContainer.height.toFloat())
            ProbeLog.d("SELFTEST 已注入测试笔迹，inkContainer=${inkContainer.width}x${inkContainer.height}")
        }, 800)

        ProbeLog.d("请用手写笔在中间区域写字。渲染由自绘层完成，逐点实时刷新。")
        handler.postDelayed(trackTicker, 1000)
    }

    private var inkOverlay: InkOverlayView? = null

    /** 把 AHW 通道接上：FBHandSurface.setAutoHandWrite + setAhwTouchListener */
    private fun attachAhwListener(v: View) {
        val fbh = callForObjectOf(v, "getFBSurface")
        if (fbh == null) {
            ProbeLog.d("  拿不到 FBSurface，AHW 通道接不上")
            return
        }
        val listener = EinkDiag.buildAhwListener()
        if (listener == null) {
            ProbeLog.d("  IAhwTouchListener 代理创建失败")
            return
        }
        invokeOn(fbh, "setAutoHandWrite", arrayOf(true))
        // 注意：华为不接受 toolType=0（UNKNOWN），只认 1=FINGER / 2=STYLUS / 3=MOUSE / 4=ERASER
        invokeOn(fbh, "setAhwToolTypes", arrayOf(intArrayOf(2, 1)))
        invokeOn(fbh, "setNeedAddDownEvent", arrayOf(true))
        invokeOn(fbh, "setAhwTouchListener", arrayOf(listener))
        ProbeLog.d("  AHW 通道已接上（setAutoHandWrite + setAhwTouchListener）")
    }

    /** 定时器只用来打日志，不再承担刷新职责 */
    private val trackTicker = object : Runnable {
        override fun run() {
            // 同上：落笔期间整窗是 DU 模式，不往日志里写东西
            if (!writingNow) logTrackCount()
            handler.postDelayed(this, 500)
        }
    }

    private var lastLoggedPoints = -1
    private var lastLoggedStrokes = -1

    private fun logTrackCount() {
        val pts = InkCollector.pointCount
        val st = InkCollector.strokeCount()
        if (pts != lastLoggedPoints || st != lastLoggedStrokes) {
            lastLoggedPoints = pts
            lastLoggedStrokes = st
            ProbeLog.d(
                "INK points=$pts strokes=$st tool=${InkCollector.lastToolType}" +
                    " pressure=${InkCollector.lastPressure}" +
                    " overlayDrawn=${inkOverlay?.lastDrawnStrokes}" +
                    " X=[${InkCollector.minX}, ${InkCollector.maxX}]" +
                    " Y=[${InkCollector.minY}, ${InkCollector.maxY}]" +
                    " view=${inkOverlay?.width}x${inkOverlay?.height}" +
                    " throttle=${inkOverlay?.minIntervalMs}ms refreshes=${inkOverlay?.refreshCount}" +
                    " draws=${inkOverlay?.drawCount} lag=${inkOverlay?.drawLagMs}ms" +
                    " ahwLag=${EinkDiag.ahwDeltaMs}ms/peak${EinkDiag.ahwMaxDeltaMs}ms"
            )
        }
    }

    /** 配置 HWEditView：设置 track creator、只接受手写笔、进入手写状态 */
    private fun setupHwEditView(v: View) {
        // 1) track creator —— 不设置的话它不知道怎么创建笔迹
        val creatorCls = Refl.loadClass("android.eink.view.edit.HWDefaultTrackCreator")
        if (creatorCls == null) {
            ProbeLog.d("  HWDefaultTrackCreator 类不存在")
        } else {
            val creator = tryConstruct(creatorCls)
            if (creator == null) {
                ProbeLog.d("  HWDefaultTrackCreator 构造失败")
            } else {
                invokeOn(v, "setHWTrackCreator", arrayOf(creator))
                ProbeLog.d("  setHWTrackCreator(HWDefaultTrackCreator) 已调用，当前 = ${callForString(v, "getHWTrackCreator")}")
            }
        }

        // 2) 允许手写笔、手指、以及 UNKNOWN（2=STYLUS, 1=FINGER, 0=UNKNOWN）
        //    探针里放开 0/1 是为了能用 adb shell input swipe 自测渲染链路
        //    （合成触摸的 toolType 是 0）；正式产品里应该只留 2。
        invokeOn(v, "setSelectToolTypes", arrayOf(intArrayOf(2, 1, 0)))
        invokeOn(v, "setEraseToolTypes", arrayOf(intArrayOf(2, 1, 0)))

        // 3) 进入手写状态
        val st = Refl.staticInt(v.javaClass, "STATE_HADNWRITE")
        if (st != null) {
            invokeOn(v, "setState", arrayOf(st))
            ProbeLog.d("  setState(STATE_HADNWRITE=$st)，当前 = ${callForString(v, "getState")}")
        } else {
            ProbeLog.d("  STATE_HADNWRITE 常量取不到")
        }

        // 4) 笔参数
        val fbh = callForObjectOf(v, "getFBSurface")
        if (fbh != null) {
            invokeOn(fbh, "setAhwPen", arrayOf(0, 4.0f, 0))
            ProbeLog.d("  FBSurface.setAhwPen(0, 4.0f, 0) 已调用")
        }

        // 5) ★ 关键：设置纸张背景为白色
        //    FB 缓冲区的默认背景是黑的，而墨迹也是黑的 —— 黑画在黑上等于看不见。
        //    实测 HWEditView 能录到笔迹（TRACKCOUNT tracks=20）但屏幕纯黑，就是这个问题。
        val white = 0xFFFFFFFF.toInt()
        invokeOn(v, "setFBBGColor", arrayOf(white))
        invokeOn(v, "setSurfaceBGColor", arrayOf(white))

        // 备用路径：直接塞一张纯白位图当背景
        try {
            val w = if (v.width > 0) v.width else 1872
            val h = if (v.height > 0) v.height else 536
            val bg = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            bg.eraseColor(android.graphics.Color.WHITE)
            invokeOn(v, "setFBBGBitmap", arrayOf(bg))
            invokeOn(v, "setSurfaceBGBitmap", arrayOf(bg))
            ProbeLog.d("  已设置 ${w}x${h} 纯白背景位图")
        } catch (t: Throwable) {
            ProbeLog.d("  背景位图设置失败：${t.javaClass.simpleName}")
        }

        // 6) 强制重绘一次，让背景生效
        try {
            val m = Refl.allMethods(v.javaClass).firstOrNull { it.name == "drawSurface" }
            if (m != null) {
                m.isAccessible = true
                m.invoke(v)
                ProbeLog.d("  drawSurface() 已调用")
            }
        } catch (t: Throwable) {
            ProbeLog.d("  drawSurface() 失败：${t.javaClass.simpleName}")
        }
    }

    /** 开关华为 AHW 手写通道。关掉后 InkCollector 不再收到点，只剩标准 MotionEvent。 */
    private fun setAhwEnabled(v: View?, on: Boolean) {
        if (v == null) return
        val fbh = callForObjectOf(v, "getFBSurface") ?: return
        if (on) {
            val listener = EinkDiag.buildAhwListener() ?: return
            invokeOn(fbh, "setAhwToolTypes", arrayOf(intArrayOf(2, 1)))
            invokeOn(fbh, "setNeedAddDownEvent", arrayOf(true))
            invokeOn(fbh, "setAhwTouchListener", arrayOf(listener))
            invokeOn(fbh, "setAutoHandWrite", arrayOf(true))
            ProbeLog.d("  AHW 通道 = 开")
        } else {
            invokeOn(fbh, "setAutoHandWrite", arrayOf(false))
            invokeOn(fbh, "setAhwTouchListener", arrayOf(null))
            ProbeLog.d("  AHW 通道 = 关（只走 MotionEvent）")
        }
    }

    /**
     * 默认手写层：标准 MotionEvent。
     *
     * 实测华为 AHW 通道（setAhwTouchListener）会把点压 1.3~2.8 秒才回调给我们，
     * 而标准 MotionEvent 通道的「事件→绘制」只要 2~49ms。所以默认关掉 AHW。
     */
    private fun mountMotionEventLayer() {
        ProbeLog.section("D0 默认手写层：标准 MotionEvent（实时）")
        setAhwEnabled(hwEditView as? View, false)
        surfaceMode = 0
        inkContainer.removeAllViews()
        inkContainer.addView(inkView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        activeSurface = inkView
        InkCollector.onChanged = null
        inkView.onPenStateChanged = { down ->
            writingNow = down
            setWriteMode(down)
        }
        // 启动时强制整屏重刷一次，把上一次运行留下的残影清掉
        handler.postDelayed({ clearGhosting() }, 600)
        setWriteMode(false)
        ProbeLog.d("LAYER layer=0 name=${SURFACE_NAMES[0]}")
        ProbeLog.d("  笔走标准输入；落笔切 DU_PART（快），抬手切 GC16_PART（清残影）")
    }

    /** 笔尖预测强度档位，0 = 关闭。推太猛在转折处会甩出去 */
    private val predictionSteps = listOf(0f, 0.4f, 0.6f, 0.9f, 1.2f)
    private var predictionIndex = 2

    private fun nextPrediction() {
        predictionIndex = (predictionIndex + 1) % predictionSteps.size
        val v = predictionSteps[predictionIndex]
        inkView.prediction = v
        ProbeLog.d("PREDICTION $v")
        Toast.makeText(this, "笔尖预测强度：$v", Toast.LENGTH_SHORT).show()
    }

    /**
     * 写字时用的刷新模式候选，可以逐个试手感。
     *
     * DU 最快但只有 1 位灰阶；A2 系列更激进（原本是给翻页动画用的）；
     * DU4 是 4 位灰阶的 DU，速度介于两者之间。抬手一律回 GC16_PART 清残影。
     */
    private val writeModeCandidates = listOf(
        "UI_EINK_DU_PART_MODE",
        "UI_EINK_A2_DITHER_PART_MODE_4BIT",
        "UI_EINK_DU4_PART_MODE_5BIT",
        "UI_EINK_A2_DITHER_PART_MODE_5BIT"
    )
    private var writeModeIndex = 0

    private fun nextWriteMode() {
        writeModeIndex = (writeModeIndex + 1) % writeModeCandidates.size
        val name = writeModeCandidates[writeModeIndex]
        ProbeLog.d("WRITEMODE_SEL index=$writeModeIndex name=$name")
        Toast.makeText(this, "写字模式：$name", Toast.LENGTH_SHORT).show()
    }

    /**
     * 落笔/抬手切换墨水屏刷新模式。
     *
     * 写的时候用 [writeModeCandidates] 里当前选中的快速模式；抬手立刻回 GC16_PART，
     * 把刚写过的那块区域刷干净 —— 快速模式不清屏，一直用会在整屏留残影。
     */
    private fun setWriteMode(writing: Boolean) {
        val byName = uiModes.toMap()
        val name = if (writing) writeModeCandidates[writeModeIndex] else "UI_EINK_GC16_PART_MODE"
        val value = byName[name] ?: return
        val m = findSetUpdateMode() ?: return
        val recv = if (Modifier.isStatic(m.modifiers)) null
        else (viewApiInstance ?: resolveReceiver(m.declaringClass))
        if (!Modifier.isStatic(m.modifiers) && recv == null) return
        try {
            m.isAccessible = true
            m.invoke(recv, inkContainer, value)
            ProbeLog.d("WRITEMODE $name=$value")
        } catch (t: Throwable) {
            ProbeLog.e("WRITEMODE $name 失败", t)
        }
    }

    private fun invokeOn(target: Any, name: String, args: Array<out Any?>) {
        val ms = Refl.allMethods(target.javaClass).filter { it.name == name && it.parameterTypes.size == args.size }
        if (ms.isEmpty()) { ProbeLog.d("    $name -> 方法不存在"); return }
        for (m in ms) {
            try {
                m.isAccessible = true
                val r = m.invoke(target, *args)
                ProbeLog.d("    $name -> OK $r")
                return
            } catch (t: Throwable) {
                val c = t.cause ?: t
                ProbeLog.d("    $name -> FAIL ${c.javaClass.name}: ${c.message}")
            }
        }
    }

    private fun callForObjectOf(target: Any, name: String): Any? = try {
        val m = Refl.allMethods(target.javaClass).first { it.name == name }
        m.isAccessible = true
        m.invoke(target)
    } catch (t: Throwable) {
        null
    }

    private fun listSize(target: Any, name: String): Int = try {
        val m = Refl.allMethods(target.javaClass).first { it.name == name }
        m.isAccessible = true
        (m.invoke(target) as? List<*>)?.size ?: -1
    } catch (t: Throwable) {
        -1
    }

    /** 备用：自动挂载裸 HWSurfaceView 并跑华为路径诊断 */
    private fun autoMountSurfaceView() {
        val sv = hwSurfaceView as? View ?: run {
            ProbeLog.d("HWSurfaceView 也不可用，跳过自动诊断")
            return
        }
        ProbeLog.section("D0b 自动挂载 HWSurfaceView 并诊断")
        inkContainer.removeAllViews()
        inkContainer.addView(sv, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        activeSurface = sv
        surfaceMode = 2
        ProbeLog.d("已挂载 HWSurfaceView，等 3 秒让 surface 创建…")

        handler.postDelayed({
            EinkDiag.run(this, sv, inkView)
            manualDrawTest(sv)
            ProbeLog.d("HWSurfaceView 保持挂载，方便截图确认。点「切换手写层」可切回自绘层。")
        }, 3000)
    }

    /** 直接往 HWSurfaceView 的画布上画一个黑色方块 + 文字，验证 surface 绑定是否生效 */
    private fun manualDrawTest(sv: View) {
        ProbeLog.section("D6 手动绘制测试（验证 FBHandSurface 是否真的绑到了 Surface）")
        try {
            val lockCanvas = sv.javaClass.getMethod("lockActiveCanvas")
            val unlockCanvas = sv.javaClass.getMethod("unlockActiveCanvas")
            lockCanvas.isAccessible = true
            unlockCanvas.isAccessible = true
            val canvas = lockCanvas.invoke(sv) as? android.graphics.Canvas
            if (canvas == null) {
                ProbeLog.d("  lockActiveCanvas() 返回 null —— surface 未绑定")
                ProbeLog.d("DRAW_TEST result=NO_CANVAS")
                return
            }
            val p = android.graphics.Paint().apply { color = android.graphics.Color.BLACK }
            canvas.drawColor(android.graphics.Color.WHITE)
            canvas.drawRect(60f, 60f, 460f, 260f, p)
            val tp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.BLACK
                textSize = 56f
            }
            canvas.drawText("SURFACE BIND OK", 80f, 400f, tp)
            canvas.drawText("如果看到这行字，说明绑定生效", 80f, 480f, tp)
            unlockCanvas.invoke(sv)
            ProbeLog.d("  已画入 canvas 并 unlock —— 请看平板上是否有黑方块")
            ProbeLog.d("DRAW_TEST result=DRAWN")
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            ProbeLog.e("  手动绘制失败", t)
            ProbeLog.d("DRAW_TEST result=FAIL ${cause.javaClass.simpleName}")
        }
    }

    /** 读 HWEditView 的 getTrackList() 大小，确认它真的在收笔迹 */
    private fun readTracks() {
        val v = hwEditView ?: return
        val s = callForString(v, "getTrackList")
        ProbeLog.d("HWEditView.getTrackList() = $s")
        if (s.startsWith("[")) {
            val n = s.count { it == ',' } + if (s.length > 2) 1 else 0
            ProbeLog.d("  约 $n 笔")
        }
    }

    /**
     * 华为手写路径逐步诊断。
     * 先把 HWSurfaceView 挂上并等 surface 创建，再跑诊断。
     */
    private fun runEinkDiag() {
        val sv = hwSurfaceView
        if (sv == null) {
            ProbeLog.e("HWSurfaceView 不可用，无法诊断")
            return
        }
        if (activeSurface !== sv) {
            ProbeLog.d("先把手写层切到 HWSurfaceView，等 1.5 秒让 surface 创建…")
            surfaceMode = 2
            inkContainer.removeAllViews()
            inkContainer.addView(sv as View, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            activeSurface = sv as View
            handler.postDelayed({ EinkDiag.run(this, sv, inkView) }, 1500)
        } else {
            EinkDiag.run(this, sv, inkView)
        }
    }

    private fun probeStylusFeature() {
        ProbeLog.section("P6 输入设备特性")
        val pm = packageManager
        for (f in listOf(
            "huawei.android.hardware.stylus",
            "android.hardware.touchscreen",
            "android.hardware.touchscreen.multitouch"
        )) {
            ProbeLog.d("  $f = ${pm.hasSystemFeature(f)}")
        }
        ProbeLog.d("  用手写笔在下方书写，状态栏会实时统计")
    }

    /**
     * 自动逐个试关键刷新模式，每次设置后回读，确认 setUpdateMode 真的生效。
     * 最后恢复到一个可读的模式。
     */
    private fun autoVerifyModes() {
        ProbeLog.section("P7 刷新模式自动验证")
        if (viewApiClass == null || uiModes.isEmpty()) {
            ProbeLog.d("  ViewAPI 或 EinkMode 不可用，跳过")
            return
        }
        val probe = inkContainer
        val targets = listOf(
            "UI_EINK_GC16_PART_MODE",
            "UI_EINK_GC16_PART_WAIT_MODE",
            "UI_EINK_A2_DITHER_PART_MODE_5BIT",
            "UI_EINK_A2_DITHER_PART_MODE_4BIT",
            "UI_EINK_DU_PART_MODE",
            "UI_EINK_DU4_PART_MODE_5BIT",
            "UI_EINK_GC16_FULL_MODE",
            "UI_EINK_GLR16_FULL_MODE",
            "UI_EINK_GLD16_FULL_MODE"
        )
        val byName = uiModes.toMap()
        for (n in targets) {
            val v = byName[n] ?: run {
                ProbeLog.d("  $n -> 常量不存在")
                continue
            }
            applyModeTo(probe, n, v)
        }
        // 恢复可读模式
        val restore = byName["UI_EINK_GC16_PART_MODE"]
        if (restore != null) {
            applyModeTo(probe, "UI_EINK_GC16_PART_MODE", restore)
            ProbeLog.d("  已恢复到 GC16_PART_MODE")
        }
        ProbeLog.d("  自动验证结束。下面请用手写笔在中间区域写字，")
        ProbeLog.d("  并点「切换手写层」逐个试 自绘 / HWEditView / HWSurfaceView 三种手写层。")
    }

    // =====================================================================
    //  刷新模式
    // =====================================================================

    private fun findSetUpdateMode(): Method? {
        val c = viewApiClass ?: return null
        return c.declaredMethods.firstOrNull {
            it.name == "setUpdateMode" && it.parameterTypes.size == 2 &&
                View::class.java.isAssignableFrom(it.parameterTypes[0])
        }
    }

    private fun applyModeTo(target: View?, name: String, value: Int) {
        val m = findSetUpdateMode() ?: run {
            ProbeLog.e("找不到 setUpdateMode(View, int)")
            return
        }
        val recv = if (Modifier.isStatic(m.modifiers)) null else (viewApiInstance ?: resolveReceiver(m.declaringClass))
        if (!Modifier.isStatic(m.modifiers) && recv == null) {
            ProbeLog.e("setUpdateMode 是实例方法但拿不到 receiver")
            return
        }
        try {
            m.isAccessible = true
            m.invoke(recv, target ?: inkView, value)
            val readBack = readUpdateMode(target ?: inkView)
            modeLabel.text = "当前模式：$name = $value（回读 $readBack）"
            ProbeLog.d("setUpdateMode($name=$value) -> 成功，回读 getUpdateMode = $readBack")
            ProbeLog.d("MODE_RESULT name=$name set=$value readback=$readBack status=OK")
        } catch (t: Throwable) {
            ProbeLog.e("setUpdateMode($name=$value) -> 失败", t)
            ProbeLog.d("MODE_RESULT name=$name set=$value readback=- status=FAIL ${t.javaClass.simpleName}")
        }
    }

    private fun readUpdateMode(v: View): String {
        val c = viewApiClass ?: return "?"
        val m = c.declaredMethods.firstOrNull { it.name == "getUpdateMode" && it.parameterTypes.size == 1 }
            ?: return "无此方法"
        return try {
            m.isAccessible = true
            m.invoke(null, v).toString()
        } catch (t: Throwable) {
            "失败(${t.javaClass.simpleName})"
        }
    }

    private fun nextMode(step: Int) {
        if (uiModes.isEmpty()) {
            ProbeLog.e("没有可用的 UI 模式")
            return
        }
        modeIndex = (modeIndex + step + uiModes.size) % uiModes.size
        val (n, v) = uiModes[modeIndex]
        applyModeTo(inkContainer, n, v)
    }

    /**
     * 强制整屏重刷，用来清残影。
     *
     * 残影只存在于物理面板上，帧缓冲里的内容其实一直是对的 —— 内容没变化，
     * 墨水屏就不会去刷那块区域，残影于是永远留着。必须显式走 EINK_FORCE_REFRESH。
     */
    private fun clearGhosting(): Boolean {
        val c = viewApiClass ?: run {
            ProbeLog.d("CLEAR 跳过：ViewAPI 不可用")
            return false
        }
        val force = Refl.staticInt(c, "EINK_FORCE_REFRESH")
        if (force == null) {
            ProbeLog.d("CLEAR 跳过：读不到 ViewAPI.EINK_FORCE_REFRESH")
            return false
        }
        ProbeLog.d("CLEAR EINK_FORCE_REFRESH = $force")
        val target: View = window.decorView
        for (name in listOf("invalidate", "postInvalidate")) {
            val m = c.declaredMethods.firstOrNull {
                it.name == name && it.parameterTypes.size == 2 &&
                    View::class.java.isAssignableFrom(it.parameterTypes[0]) &&
                    it.parameterTypes[1] == Integer.TYPE
            } ?: continue
            try {
                m.isAccessible = true
                m.invoke(null, target, force)
                ProbeLog.d("CLEAR $name(decorView, $force) 已调用")
                return true
            } catch (t: Throwable) {
                ProbeLog.e("CLEAR $name(decorView, $force) 失败", t)
            }
        }
        ProbeLog.d("CLEAR 没有可用的 invalidate(View, int)")
        return false
    }

    private fun fullRefresh() {
        if (clearGhosting()) return
        val c = viewApiClass ?: return
        // 兜底：强制刷新没走通时，退回到「标脏 + ViewAPI.invalidate」
        window.decorView.invalidate()
        for (mname in listOf("invalidate", "postInvalidate")) {
            for (m in c.declaredMethods.filter { it.name == mname && it.parameterTypes.size == 1 }) {
                val recv = if (Modifier.isStatic(m.modifiers)) null else viewApiInstance
                if (!Modifier.isStatic(m.modifiers) && recv == null) continue
                try {
                    m.isAccessible = true
                    m.invoke(recv, inkContainer)
                    ProbeLog.d("$mname(${m.parameterTypes[0].simpleName}) -> 成功")
                    return
                } catch (t: Throwable) {
                    ProbeLog.e("$mname -> 失败", t)
                }
            }
        }
        ProbeLog.d("未找到可用的 invalidate(View)")
    }

    // =====================================================================
    //  反射小工具
    // =====================================================================

    /** 找一个类的可用实例：静态工厂 > 静态字段 > 无参构造 */
    private fun resolveReceiver(c: Class<*>): Any? {
        for (n in listOf("getInstance", "getDefault", "create")) {
            try {
                val m = c.getDeclaredMethod(n)
                m.isAccessible = true
                val r = if (Modifier.isStatic(m.modifiers)) m.invoke(null) else null
                if (r != null) return r
            } catch (_: Throwable) {
            }
        }
        for (f in c.declaredFields) {
            if (!Modifier.isStatic(f.modifiers)) continue
            if (!c.isAssignableFrom(f.type)) continue
            try {
                f.isAccessible = true
                val r = f.get(null)
                if (r != null) return r
            } catch (_: Throwable) {
            }
        }
        return try {
            val k = c.getDeclaredConstructor()
            k.isAccessible = true
            k.newInstance()
        } catch (_: Throwable) {
            null
        }
    }

    private fun tryConstruct(c: Class<*>, vararg preferred: Any): Any? {
        val cs = c.declaredConstructors.filter { Modifier.isPublic(it.modifiers) }
        for (k in cs) {
            if (preferred.isEmpty() || k.parameterTypes.size != preferred.size) continue
            val ok = k.parameterTypes.indices.all {
                preferred[it] != null && k.parameterTypes[it].isAssignableFrom(preferred[it]!!.javaClass)
            }
            if (!ok) continue
            try {
                k.isAccessible = true
                return k.newInstance(*preferred)
            } catch (_: Throwable) {
            }
        }
        for (k in cs) {
            val args = arrayOfNulls<Any?>(k.parameterTypes.size)
            var usable = true
            for (i in k.parameterTypes.indices) {
                val p = k.parameterTypes[i]
                when {
                    p == android.content.Context::class.java -> args[i] = this
                    !p.isPrimitive -> args[i] = null
                    else -> { usable = false }
                }
                if (!usable) break
            }
            if (!usable) continue
            try {
                k.isAccessible = true
                return k.newInstance(*args)
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun callIfPresent(target: Any, name: String, args: Array<out Any?>? = null) {
        val ms = target.javaClass.declaredMethods.filter { it.name == name }
        if (ms.isEmpty()) {
            ProbeLog.d("  $name -> 方法不存在")
            return
        }
        for (m in ms) {
            if (args != null && m.parameterTypes.size != args.size) continue
            try {
                m.isAccessible = true
                val r = if (m.parameterTypes.isEmpty()) m.invoke(target) else m.invoke(target, *args!!)
                ProbeLog.d("  $name(${m.parameterTypes.joinToString { it.simpleName }}) -> 成功，返回 $r")
                return
            } catch (t: Throwable) {
                ProbeLog.e("  $name(${m.parameterTypes.joinToString { it.simpleName }}) -> 失败", t)
            }
        }
    }

    private fun callForString(target: Any, name: String): String = try {
        val m = Refl.allMethods(target.javaClass).first { it.name == name }
        m.isAccessible = true
        m.invoke(target).toString()
    } catch (t: Throwable) {
        "不可用(${t.javaClass.simpleName})"
    }

    // =====================================================================
    //  界面
    // =====================================================================

    private var lastLoggedDown = -1
    private var lastLoggedMove = -1

    private fun updateStatus() {
        statusLabel.text = buildString {
            append("按下${inkView.downCount} 移动${inkView.moveCount} 抬起${inkView.upCount} 笔画${inkView.strokeCount()}")
            append("  toolType=${inkView.lastToolType}")
            append(if (inkView.maxPressure > 0f)
                "  压力=%.3f~%.3f".format(inkView.minPressure, inkView.maxPressure) else "  压力=无")
            append("  历史点=${inkView.historicalCount}(单次最多${inkView.maxHistoricalPerEvent})")
            append("  事件→绘制=${inkView.lastEventToDrawMs}ms(峰值${inkView.maxEventToDrawMs}ms)")
        }
        // 只在有变化时写日志，方便用 adb 读到手写测试结果
        if (inkView.downCount != lastLoggedDown || inkView.moveCount != lastLoggedMove) {
            lastLoggedDown = inkView.downCount
            lastLoggedMove = inkView.moveCount
            ProbeLog.d(
                "TOUCHSTAT down=${inkView.downCount} move=${inkView.moveCount} up=${inkView.upCount}" +
                    " strokes=${inkView.strokeCount()} toolType=${inkView.lastToolType}" +
                    " pressure=${inkView.minPressure}..${inkView.maxPressure}" +
                    " hist=${inkView.historicalCount} maxHistPerEvent=${inkView.maxHistoricalPerEvent}" +
                    " lastEventToDrawMs=${inkView.lastEventToDrawMs} peak=${inkView.maxEventToDrawMs}" +
                    " surface=${SURFACE_NAMES[surfaceMode]}"
            )
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }

        // ---- 灰度标尺（固定高度，切换 FBHandSurface 时也保留）----
        rampView = RampView(this)
        root.addView(rampView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 230
        ))

        // ---- 手写测试区 ----
        inkContainer = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        inkView = InkTestView(this)
        inkContainer.addView(inkView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.addView(inkContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // ---- 控制面板 ----
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(238, 238, 238))
            setPadding(16, 10, 16, 10)
        }

        modeLabel = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.BLACK)
            text = "当前模式：(未设置)"
        }
        panel.addView(modeLabel)

        statusLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(40, 40, 40))
            text = "等待手写输入…"
        }
        panel.addView(statusLabel)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        panel.addView(HorizontalScrollView(this).apply { addView(row) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        fun btn(label: String, action: () -> Unit) {
            row.addView(Button(this).apply {
                text = label
                textSize = 13f
                setOnClickListener { action() }
            })
        }

        btn("模式 ▶") { nextMode(1) }
        btn("◀ 模式") { nextMode(-1) }
        btn("全屏刷新") { fullRefresh() }
        btn("切换手写层") { switchSurface() }
        btn("读笔迹数") { readTracks() }
        btn("华为诊断") { runEinkDiag() }
        btn("写字模式") { nextWriteMode() }
        btn("预测强度") { nextPrediction() }
        btn("灰度条") {
            rampView.visibility = if (rampView.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        btn("延迟标尺") {
            inkView.rulerMode = !inkView.rulerMode
            ProbeLog.d("延迟标尺 = ${inkView.rulerMode}（笔尖处画实心圆，用高速相机量笔尖到圆心的距离）")
        }
        btn("重置统计") { inkView.resetStats() }
        btn("清空笔迹") { inkView.clearStrokes() }
        btn("清空日志") { ProbeLog.clear() }

        val logView = TextView(this).apply {
            textSize = 10f
            setTextColor(Color.rgb(20, 20, 20))
            typeface = Typeface.MONOSPACE
        }
        ProbeLog.attach(logView)
        panel.addView(ScrollView(this).apply { addView(logView) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(panel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.1f
        ))

        setContentView(root)
    }

    companion object {
        private val SURFACE_NAMES = arrayOf("自绘 InkTestView", "华为 HWEditView", "华为 FBHandSurface")

        /** 给用户看的层名（Toast 用） */
        private val LAYER_NAMES = arrayOf("纯 MotionEvent 自绘", "华为 AHW 通道", "裸 FBHandSurface")

        private val CANDIDATE_CLASSES = listOf(
            "android.eink.api.EinkMode",
            "android.eink.api.ViewAPI",
            "android.eink.api.SurfaceAPI",
            "android.eink.api.SurfaceControlAPI",
            "android.eink.api.PaintAPI",
            "android.eink.EPDDevice",
            "android.eink.Version",
            "android.eink.view.FBHandSurface",
            "android.eink.view.IFBHandSurface",
            "android.eink.view.IAhwTouchListener",
            "android.eink.view.HWSurfaceView",
            "android.eink.view.HandPen",
            "android.eink.view.HandEraser",
            "android.eink.view.HandPenConfig",
            "android.eink.view.BufferPen",
            "android.eink.view.FBPaint",
            "android.eink.view.GraphicBuffer",
            "android.eink.view.HWEraser",
            "android.eink.view.HWEraserView",
            "android.eink.view.PointPenTrack",
            "android.eink.view.NativePenTrack",
            "android.eink.view.edit.HWEditView",
            "android.eink.view.edit.HWPoint",
            "android.eink.view.edit.HWTrackList",
            "android.eink.view.edit.HWTrackHelper",
            "android.eink.view.edit.HWDefaultTrack",
            "android.eink.view.edit.HWDefaultTrackCreator",
            "android.eink.view.edit.HWEditParam",
            "android.eink.view.edit.IHWTrack",
            "android.eink.view.edit.IHWTrackCreator"
        )
    }
}
