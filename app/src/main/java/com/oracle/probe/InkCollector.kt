package com.oracle.probe

import android.graphics.RectF
import kotlin.math.sin

/**
 * 笔迹采集器。
 *
 * 数据来自 IAhwTouchListener —— 华为 AHW 通道直接把每个采样点交给我们，
 * 带压感、带 toolType，实测 1051 点/32 笔全部正常。
 *
 * 关键点：
 * 1. 每个点到达时立刻通过 [onChanged] 通知渲染层刷新（不能等定时器，否则不实时）
 * 2. 同时累积一个脏矩形，让渲染层能做局部刷新 —— 墨水屏上整屏刷新又慢又有残影
 */
object InkCollector {

    private const val CAPACITY = 3 * 8192

    private val strokes = ArrayList<FloatArray>()
    private var cur = FloatArray(CAPACITY)
    private var n = 0

    @Volatile var pointCount = 0; private set
    @Volatile var trackCount = 0; private set
    @Volatile var lastPressure = 0f; private set
    @Volatile var lastToolType = -1; private set
    @Volatile var lastX = -1f; private set
    @Volatile var lastY = -1f; private set
    @Volatile var version = 0; private set

    // 采集到的坐标范围 —— 用来判断坐标系是否对得上
    @Volatile var minX = Float.MAX_VALUE; private set
    @Volatile var maxX = -Float.MAX_VALUE; private set
    @Volatile var minY = Float.MAX_VALUE; private set
    @Volatile var maxY = -Float.MAX_VALUE; private set

    /** 最后一个点到达的时刻（uptimeMillis），用来量"点到达→实际绘制"的延迟 */
    @Volatile var lastPointAtMs = 0L; private set

    /** 数据变化时的回调（在 AHW 回调线程上触发，实现方需自己 post 到 UI 线程） */
    @Volatile var onChanged: (() -> Unit)? = null

    // ---- 脏矩形 ----
    private var dL = Float.MAX_VALUE
    private var dT = Float.MAX_VALUE
    private var dR = -Float.MAX_VALUE
    private var dB = -Float.MAX_VALUE

    private fun markDirty(x: Float, y: Float) {
        val pad = 28f
        if (x - pad < dL) dL = x - pad
        if (y - pad < dT) dT = y - pad
        if (x + pad > dR) dR = x + pad
        if (y + pad > dB) dB = y + pad
    }

    /** 取出并清空脏矩形；返回 false 表示没有待刷新区域 */
    @Synchronized
    fun consumeDirtyRect(out: RectF): Boolean {
        if (dR < dL) return false
        out.set(dL, dT, dR, dB)
        dL = Float.MAX_VALUE
        dT = Float.MAX_VALUE
        dR = -Float.MAX_VALUE
        dB = -Float.MAX_VALUE
        return true
    }

    @Synchronized
    fun addPoint(toolType: Int, x: Float, y: Float, time: Long, pressure: Float) {
        if (n + 3 > cur.size) return
        cur[n++] = x
        cur[n++] = y
        cur[n++] = pressure
        pointCount++
        lastPressure = pressure
        lastToolType = toolType
        lastX = x
        lastY = y
        if (x < minX) minX = x
        if (x > maxX) maxX = x
        if (y < minY) minY = y
        if (y > maxY) maxY = y
        markDirty(x, y)
        lastPointAtMs = android.os.SystemClock.uptimeMillis()
        version++
        onChanged?.invoke()
    }

    /** onAhwAddTrack 表示"新的一笔开始了"，把上一笔收尾 */
    @Synchronized
    fun endTrack() {
        if (n >= 6) {
            strokes.add(cur.copyOf(n))
            trackCount++
        }
        n = 0
        version++
        onChanged?.invoke()
    }

    /** 给渲染层用的快照：已完成的笔 + 当前正在写的笔 */
    @Synchronized
    fun snapshot(): Pair<List<FloatArray>, FloatArray?> {
        val done = ArrayList<FloatArray>(strokes.size + 1)
        done.addAll(strokes)
        val ongoing = if (n >= 3) cur.copyOf(n) else null
        return done to ongoing
    }

    @Synchronized
    fun clear() {
        strokes.clear()
        n = 0
        pointCount = 0
        trackCount = 0
        version++
        onChanged?.invoke()
    }

    @Synchronized
    fun strokeCount(): Int = strokes.size

    /** 注入一条测试笔迹，用来在没有笔的情况下自测渲染链路 */
    @Synchronized
    fun injectTestStroke(width: Float, height: Float) {
        val pts = ArrayList<Float>(3 * 200)
        val steps = 160
        for (i in 0 until steps) {
            val t = i.toFloat() / (steps - 1)
            val x = 80f + t * (width - 160f)
            val y = height * 0.45f + (sin(t * 12.0) * height * 0.22).toFloat()
            val p = 0.3f + 0.6f * t
            pts.add(x); pts.add(y); pts.add(p)
        }
        strokes.add(pts.toFloatArray())
        trackCount++
        pointCount += steps
        version++
        onChanged?.invoke()
    }
}
