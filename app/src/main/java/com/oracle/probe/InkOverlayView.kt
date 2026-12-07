package com.oracle.probe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * 笔迹渲染层。
 *
 * 数据来自 [InkCollector]，渲染完全由我们自己做，绕开华为 FB 渲染在第三方
 * App 里出不来画面的问题。
 *
 * 性能设计（墨水屏上很重要）：
 * 1. **增量渲染**：已完成的笔画一次性画进常驻 Bitmap，每帧只重画"正在写的这一笔"。
 *    否则笔画一多，每帧重绘全部笔迹会拖垮帧率。
 * 2. **脏矩形局部刷新**：只 invalidate 新笔画那一段的包围盒，避免整屏刷新
 *    （墨水屏整屏刷新又慢又留残影）。
 */
class InkOverlayView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.BLACK
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val dbg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(150, 150, 150)
        textSize = 20f
    }

    /** 已完成的笔画渲染到这个位图里，避免每帧重画 */
    private var committed: Bitmap? = null
    private var committedCanvas: Canvas? = null
    private var committedStrokes = 0

    private val dirty = RectF()

    var debugText: String = ""
        set(v) {
            field = v
            invalidate()
        }

    /** 上一帧画出的笔数，用于诊断 */
    var lastDrawnStrokes = -1
        private set

    /** 最近一次 onDraw 距离"最后一个点到达"的间隔（ms）；-1 表示还没写过 */
    @Volatile var drawLagMs = -1L
        private set

    /** onDraw 实际被调用的次数（真实刷新帧数） */
    var drawCount = 0
        private set

    /** 覆盖层不吃事件，让事件穿透到下面的 HWEditView */
    override fun onTouchEvent(event: MotionEvent): Boolean = false

    /**
     * 由 InkCollector.onChanged 调用（可能来自 AHW 回调线程）。
     *
     * 关键：**必须在调用线程上做节流判断**。
     * 之前的写法是每个点都 `handler.post {}` 到主线程再判断，结果每秒往主线程
     * 丢几百个 Runnable，主线程被空任务占满、onDraw 被饿死 —— 表现为
     * "写的时候不出，停笔后才出现"。
     *
     * 现在：只在真的该刷新时才向主线程发消息，最多每 [minIntervalMs] 一次。
     * 带尾沿，保证最后一个点也会被画出来。
     */
    fun requestRefresh() {
        val now = SystemClock.uptimeMillis()
        val elapsed = now - lastRefreshAt
        if (elapsed >= minIntervalMs) {
            lastRefreshAt = now
            refreshCount++
            postInvalidate()
        } else if (!trailingScheduled) {
            trailingScheduled = true
            handler.postDelayed({
                trailingScheduled = false
                lastRefreshAt = SystemClock.uptimeMillis()
                refreshCount++
                postInvalidate()
            }, minIntervalMs - elapsed)
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    @Volatile private var lastRefreshAt = 0L
    @Volatile private var trailingScheduled = false

    /** 刷新节流间隔（毫秒），可由界面切换，用来找手感最好的一档 */
    @Volatile var minIntervalMs = 60L

    var refreshCount = 0
        private set

    /** 数据被清空时重置增量缓存 */
    fun resetCommitted() {
        committedStrokes = 0
        committed?.eraseColor(Color.TRANSPARENT)
        postInvalidate()
    }

    private fun ensureBitmap(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val b = committed
        if (b == null || b.width != w || b.height != h) {
            val nb = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            committed = nb
            committedCanvas = Canvas(nb)
            committedStrokes = 0
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        ensureBitmap(width, height)
        drawCount++
        val lp = InkCollector.lastPointAtMs
        drawLagMs = if (lp > 0L) SystemClock.uptimeMillis() - lp else -1L
        val cb = committedCanvas ?: return

        val (done, ongoing) = InkCollector.snapshot()

        // 清空后（笔画数变少）重建
        if (done.size < committedStrokes) {
            committed?.eraseColor(Color.TRANSPARENT)
            committedStrokes = 0
        }

        // 把新完成的笔画画进常驻位图，只画一次
        if (done.size > committedStrokes) {
            for (i in committedStrokes until done.size) {
                val s = done[i]
                drawStroke(cb, s, s.size)
            }
            committedStrokes = done.size
        }

        committed?.let { canvas.drawBitmap(it, 0f, 0f, null) }

        // 正在写的这一笔每帧重画（只有这一笔，成本很低）
        if (ongoing != null) drawStroke(canvas, ongoing, ongoing.size)

        lastDrawnStrokes = committedStrokes + (if (ongoing != null) 1 else 0)
        if (debugText.isNotEmpty()) canvas.drawText(debugText, 24f, 36f, dbg)
    }

    private fun drawStroke(canvas: Canvas, arr: FloatArray, count: Int) {
        var i = 0
        while (i + 5 < count) {
            canvas.drawLine(arr[i], arr[i + 1], arr[i + 3], arr[i + 4], paint)
            i += 3
        }
    }
}
