package com.oracle.probe

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * 兜底手写视图：普通 View + MotionEvent，全量打点。
 * 用来回答"第三方 App 到底能拿到什么"以及"延迟大概多少"。
 *
 * 关键：每加一个点只重绘该段包围盒，绝不整屏重绘——这是墨水屏上手写不卡的前提。
 */
class InkTestView(context: Context) : View(context) {

    /** 延迟标尺：在笔尖处画实心圆 + 横线，方便用高速相机量"笔尖到像素"的延迟 */
    var rulerMode = false
        set(v) { field = v; invalidate() }

    /** 落笔 / 抬手回调，用来切换墨水屏刷新模式（写时 DU，抬手 GC16 清残影） */
    var onPenStateChanged: ((Boolean) -> Unit)? = null

    /**
     * 笔尖预测外推系数，0 = 关闭。
     *
     * 从笔尖落到玻璃，到像素出现在墨水屏上，中间有「数字化 → 输入分发 → 绘制 → 面板刷新」
     * 好几段延迟，加起来人眼能看出来。沿最后一段的方向把笔尖往前推一点，能明显感觉更跟手。
     * 推太多会在转折处甩出去，0.6 左右比较稳。
     */
    var prediction = 0.6f

    private var predX = 0f
    private var predY = 0f
    private var hasPred = false

    /** 本笔的最大压感，用来做自适应归一化（不同笔/不同力度压感范围差很多） */
    private var strokeMaxPressure = 0f

    private val strokes = ArrayList<FloatArray>()
    private var current: FloatArray? = null
    private var currentCount = 0

    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint().apply { style = Paint.Style.FILL }

    // ---- 统计 ----
    var downCount = 0; private set
    var moveCount = 0; private set
    var upCount = 0; private set
    var historicalCount = 0; private set
    var maxHistoricalPerEvent = 0; private set
    var minPressure = Float.MAX_VALUE; private set
    var maxPressure = 0f; private set
    var lastToolType = -1; private set
    var lastPointerCount = 0; private set
    var lastEventToDrawMs = -1L; private set
    var maxEventToDrawMs = -1L; private set
    var lastX = -1f; private set
    var lastY = -1f; private set

    private var pendingEventTime = -1L

    fun resetStats() {
        downCount = 0; moveCount = 0; upCount = 0
        historicalCount = 0; maxHistoricalPerEvent = 0
        minPressure = Float.MAX_VALUE; maxPressure = 0f
        lastToolType = -1; lastPointerCount = 0
        lastEventToDrawMs = -1L; maxEventToDrawMs = -1L
        invalidate()
    }

    fun clearStrokes() {
        strokes.clear()
        current = null
        currentCount = 0
        invalidate()
    }

    fun strokeCount(): Int = strokes.size

    // ---------------- 触摸 ----------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        lastToolType = event.getToolType(0)
        lastPointerCount = event.pointerCount

        val p = event.pressure
        if (p > 0f) {
            if (p < minPressure) minPressure = p
            if (p > maxPressure) maxPressure = p
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downCount++
                pendingEventTime = event.eventTime
                current = FloatArray(3 * 8192)
                currentCount = 0
                strokeMaxPressure = 0f
                addPoint(event.x, event.y, p)
                onPenStateChanged?.invoke(true)
            }
            MotionEvent.ACTION_MOVE -> {
                moveCount++
                pendingEventTime = event.eventTime
                val h = event.historySize
                if (h > 0) {
                    historicalCount += h
                    if (h > maxHistoricalPerEvent) maxHistoricalPerEvent = h
                    for (i in 0 until h) {
                        addPoint(
                            event.getHistoricalX(0, i),
                            event.getHistoricalY(0, i),
                            event.getHistoricalPressure(0, i)
                        )
                    }
                }
                addPoint(event.x, event.y, p)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                upCount++
                pendingEventTime = event.eventTime
                addPoint(event.x, event.y, p)
                endStroke()
                onPenStateChanged?.invoke(false)
            }
        }
        return true
    }

    private fun addPoint(x: Float, y: Float, pressure: Float) {
        val arr = current ?: return
        if (currentCount + 3 > arr.size) return

        val px = if (currentCount >= 3) arr[currentCount - 3] else x
        val py = if (currentCount >= 3) arr[currentCount - 2] else y

        arr[currentCount++] = x
        arr[currentCount++] = y
        arr[currentCount++] = pressure
        lastX = x
        lastY = y
        if (pressure > strokeMaxPressure) strokeMaxPressure = pressure

        // 沿最后一段的方向外推，补偿整条链路的延迟
        if (prediction > 0f && currentCount >= 6) {
            predX = x + (x - px) * prediction
            predY = y + (y - py) * prediction
            hasPred = true
        } else {
            hasPred = false
        }

        if (rulerMode) {
            invalidate()
        } else {
            val pad = 16f
            val l = minOf(px, x, if (hasPred) predX else x)
            val t = minOf(py, y, if (hasPred) predY else y)
            val r = maxOf(px, x, if (hasPred) predX else x)
            val b = maxOf(py, y, if (hasPred) predY else y)
            invalidate(
                (l - pad).toInt(),
                (t - pad).toInt(),
                (r + pad).toInt(),
                (b + pad).toInt()
            )
        }
    }

    private fun endStroke() {
        val arr = current ?: return
        if (currentCount >= 6) strokes.add(arr.copyOf(currentCount))
        current = null
        currentCount = 0
    }

    // ---------------- 绘制 ----------------

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // 标尺模式下每次整屏重绘（要擦掉上一帧的横线）；平时只依赖脏矩形合成。
        if (rulerMode) canvas.drawColor(Color.WHITE)

        for (s in strokes) drawStroke(canvas, s, s.size)
        current?.let {
            drawStroke(canvas, it, currentCount)
            // 预测段：把笔尖往前推一点，视觉上更跟手
            if (hasPred && currentCount >= 3) {
                ink.strokeWidth = widthFor(it[currentCount - 1])
                canvas.drawLine(
                    it[currentCount - 3], it[currentCount - 2], predX, predY, ink
                )
            }
        }

        if (rulerMode && lastX >= 0f) {
            fill.color = Color.BLACK
            canvas.drawRect(0f, lastY - 1f, width.toFloat(), lastY + 1f, fill)
            canvas.drawCircle(lastX, lastY, 9f, fill)
        }

        val t = pendingEventTime
        if (t > 0) {
            val d = SystemClock.uptimeMillis() - t
            lastEventToDrawMs = d
            if (d > maxEventToDrawMs) maxEventToDrawMs = d
            pendingEventTime = -1L
        }
    }

    /** 压感范围因笔/力度而异（实测 0.15~11 都出现过），按本笔最大值自适应归一化 */
    private fun widthFor(pressure: Float): Float {
        val scale = maxOf(MIN_PRESSURE_RANGE, strokeMaxPressure)
        return 1.4f + (pressure / scale).coerceIn(0f, 1f) * 4.2f
    }

    private fun drawStroke(canvas: Canvas, arr: FloatArray, count: Int) {
        var i = 0
        while (i + 5 < count) {
            ink.strokeWidth = widthFor(arr[i + 2])
            canvas.drawLine(arr[i], arr[i + 1], arr[i + 3], arr[i + 4], ink)
            i += 3
        }
    }

    private companion object {
        const val MIN_PRESSURE_RANGE = 3f
    }
}
