package com.oracle.answerbook.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * 手写画布。走标准 MotionEvent 通道 —— 诊断页实测这条通道「事件→绘制」2~49ms，
 * 华为 AHW 回调通道反而会把点压 1.3~2.8 秒，所以产品里不用它。
 *
 * 墨水屏上的几条规矩（见 docs/功能说明.md）：
 * - 已完成笔画合成常驻位图，每帧只画正在写的一笔，配合脏矩形局部刷新；
 * - 压感按本笔最大值自适应归一化，设下限，轻写不爆粗、重写不糊死；
 * - 掌拒：笔按住时一切非笔事件当手掌丢掉；只认笔模式连手指也不接；
 * - 一次 MotionEvent 的历史采样点全收；
 * - 笔尖沿最后一段方向外推一点补偿链路延迟，强度由设置给。
 *
 * 导出给模型的图永远白底黑字，夜间主题也一样。
 */
class InkView(c: Context) : View(c) {

    /** 落笔 / 抬手：界面据此切 DU / GC16 波形 */
    var onPenStateChanged: ((Boolean) -> Unit)? = null

    /** 有无笔迹的状态变化（只在空↔非空切换时回调，避免每笔刷控件） */
    var onInkPresenceChanged: ((Boolean) -> Unit)? = null

    var prediction = 0.6f
    var stylusOnly = true

    private val strokes = ArrayList<FloatArray>()
    // 每笔自己的压感上限：重画旧笔时不能套用新笔的归一化
    private val scales = ArrayList<Float>()
    private var current: FloatArray? = null
    private var currentCount = 0
    private var strokeMaxPressure = 0f
    private var penDown = false

    private var predX = 0f
    private var predY = 0f
    private var hasPred = false

    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.ink
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private var committed: Bitmap? = null
    private var committedCanvas: Canvas? = null
    private var committedStrokes = 0

    private val bounds = RectF()
    private var hasBounds = false

    fun hasInk(): Boolean = strokes.isNotEmpty() || currentCount >= 6

    fun clear() {
        strokes.clear()
        scales.clear()
        current = null
        currentCount = 0
        committedStrokes = 0
        committed?.eraseColor(Color.TRANSPARENT)
        hasBounds = false
        onInkPresenceChanged?.invoke(false)
        invalidate()
    }

    /** 送模型的全图 + 笔迹包围盒。白底黑字，与主题无关。 */
    fun export(): Pair<Bitmap, RectF?> {
        val b = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        cv.drawColor(Color.WHITE)
        val ex = Paint(ink).apply { color = Color.BLACK }
        for (i in strokes.indices) drawStroke(cv, strokes[i], strokes[i].size, scales[i], ex)
        current?.let { drawStroke(cv, it, currentCount, strokeMaxPressure, ex) }
        return b to if (hasBounds) RectF(bounds) else null
    }

    // ---------------- 触摸 ----------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        val tool = event.getToolType(0)
        // 笔按住期间，任何非笔事件都当手掌丢掉
        if (penDown && tool != MotionEvent.TOOL_TYPE_STYLUS) return true
        if (stylusOnly && tool != MotionEvent.TOOL_TYPE_STYLUS) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                penDown = true
                current = FloatArray(3 * 8192)
                currentCount = 0
                strokeMaxPressure = 0f
                addPoint(event.x, event.y, event.pressure)
                onPenStateChanged?.invoke(true)
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.historySize) {
                    addPoint(
                        event.getHistoricalX(0, i),
                        event.getHistoricalY(0, i),
                        event.getHistoricalPressure(0, i)
                    )
                }
                addPoint(event.x, event.y, event.pressure)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                addPoint(event.x, event.y, event.pressure)
                endStroke()
                penDown = false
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
        if (pressure > strokeMaxPressure) strokeMaxPressure = pressure

        if (prediction > 0f && currentCount >= 6) {
            predX = x + (x - px) * prediction
            predY = y + (y - py) * prediction
            hasPred = true
        } else {
            hasPred = false
        }

        if (!hasBounds) {
            bounds.set(x, y, x, y)
            hasBounds = true
        } else {
            bounds.union(x, y)
        }
        if (strokes.isEmpty() && currentCount == 3) onInkPresenceChanged?.invoke(true)

        val pad = 18f
        val l = minOf(px, x, if (hasPred) predX else x)
        val t = minOf(py, y, if (hasPred) predY else y)
        val r = maxOf(px, x, if (hasPred) predX else x)
        val b = maxOf(py, y, if (hasPred) predY else y)
        invalidate((l - pad).toInt(), (t - pad).toInt(), (r + pad).toInt(), (b + pad).toInt())
    }

    private fun endStroke() {
        val arr = current ?: return
        if (currentCount >= 6) {
            strokes.add(arr.copyOf(currentCount))
            scales.add(maxOf(MIN_PRESSURE_RANGE, strokeMaxPressure))
        }
        current = null
        currentCount = 0
        hasPred = false
        invalidate()
    }

    // ---------------- 绘制 ----------------

    override fun onDraw(canvas: Canvas) {
        val b = committed
        if (b == null || b.width != width || b.height != height) {
            committed = Bitmap.createBitmap(
                width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888
            ).also {
                committedCanvas = Canvas(it)
                committedStrokes = 0
            }
        }
        val cb = committedCanvas ?: return
        if (strokes.size < committedStrokes) {
            committed?.eraseColor(Color.TRANSPARENT)
            committedStrokes = 0
        }
        for (i in committedStrokes until strokes.size) {
            drawStroke(cb, strokes[i], strokes[i].size, scales[i])
        }
        committedStrokes = strokes.size
        committed?.let { canvas.drawBitmap(it, 0f, 0f, null) }

        current?.let {
            drawStroke(canvas, it, currentCount, strokeMaxPressure)
            if (hasPred && currentCount >= 3) {
                ink.strokeWidth = widthFor(it[currentCount - 1], strokeMaxPressure)
                canvas.drawLine(it[currentCount - 3], it[currentCount - 2], predX, predY, ink)
            }
        }
    }

    /** 压感区间因笔而异，按本笔最大值归一化，下限防轻写爆粗 */
    private fun widthFor(pressure: Float, scale: Float): Float =
        1.6f + (pressure / maxOf(MIN_PRESSURE_RANGE, scale)).coerceIn(0f, 1f) * 4.6f

    private fun drawStroke(canvas: Canvas, arr: FloatArray, count: Int, scale: Float, p: Paint = ink) {
        var i = 0
        while (i + 5 < count) {
            p.strokeWidth = widthFor(arr[i + 2], scale)
            canvas.drawLine(arr[i], arr[i + 1], arr[i + 3], arr[i + 4], p)
            i += 3
        }
    }

    private companion object {
        const val MIN_PRESSURE_RANGE = 3f
    }
}
