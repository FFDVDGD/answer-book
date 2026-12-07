package com.oracle.answerbook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * 手写画布。
 *
 * 普通输入走标准 `MotionEvent`；也能接管同一写区内已经完成的华为原生笔画。
 *
 * 渲染分两层：已完成的笔画合成到常驻 Bitmap，每帧只重画正在写的那一笔。
 * 配合脏矩形 invalidate，墨水屏每次只刷新笔尖附近的一小块。
 */
class InkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs), InkCanvas {

    // ---------------- 外观 ----------------

    override var inkColor: Int = Color.BLACK
        set(v) { field = v; invalidateCommitted(); invalidate() }

    override var paperColor: Int = Color.WHITE
        set(v) { field = v; invalidate() }

    /**
     * 笔尖预测外推系数，0 = 关闭。
     *
     * 从笔尖落到玻璃到像素出现在墨水屏上，中间有「数字化 → 输入分发 → 绘制 → 面板刷新」
     * 几段延迟，加起来人眼能看出来。沿最后一段方向把笔尖往前推一点能明显更跟手。
     * 推太猛在转折处会甩出去 —— 实测 0.6 最舒服。
     */
    override var prediction: Float = 0.6f

    /**
     * 只认笔，忽略手指和手掌。
     *
     * 手写应用的基本要求：手托在屏幕上、或随手用指头划一下，都不该在纸上留墨。
     * 关掉的话手指也能写（没带笔时用），代价是失去掌拒。
     */
    override var stylusOnly: Boolean = true

    /** 笔是否正按在屏幕上。笔在用的时候，一切手指事件都按手掌丢掉。 */
    private var stylusDown = false
    internal var acceptInput = true
        set(value) {
            if (field == value) return
            field = value
            if (!value && current != null) {
                stylusDown = false
                endStroke()
            }
        }

    // ---------------- 回调 ----------------

    /** 落笔 / 抬手。用来切墨水屏刷新模式（写时快，抬手刷干净）。 */
    override var onPenStateChanged: ((Boolean) -> Unit)? = null

    /** 内容变化（写完一笔、撤销、清空）。 */
    override var onContentChanged: (() -> Unit)? = null

    // ---------------- 数据 ----------------

    private sealed interface Stroke {
        class Touch(val samples: FloatArray) : Stroke
        class Native(val ink: InkStroke) : Stroke
    }

    private val strokes = ArrayList<Stroke>()
    private var current: FloatArray? = null
    private var currentCount = 0
    private var strokeMaxPressure = 0f

    private var predX = 0f
    private var predY = 0f
    private var hasPred = false

    // ---------------- 渲染 ----------------

    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        isDither = false
    }

    private var committed: Bitmap? = null
    private var committedCanvas: Canvas? = null
    private var committedStrokes = 0

    val strokeCount: Int get() = strokes.size

    override fun isEmpty(): Boolean = strokes.isEmpty() && currentCount == 0

    // ---------------- 触摸 ----------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!acceptInput) return false
        val tool = event.getToolType(0)
        val isStylus = tool == MotionEvent.TOOL_TYPE_STYLUS
        // 笔正按着的时候，一切非笔事件都当手掌丢掉
        if (!isStylus && stylusDown) return false
        // 「只认笔」模式下，手指、手掌、以及 adb 注入的 UNKNOWN 事件一律不接。
        // 关掉之后非笔输入也能写 —— 没带笔时能用，也方便自动化测试。
        if (!isStylus && stylusOnly) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (isStylus) stylusDown = true
                current = FloatArray(CAPACITY)
                currentCount = 0
                strokeMaxPressure = 0f
                addPoint(event.x, event.y, event.pressure)
                onPenStateChanged?.invoke(true)
            }
            MotionEvent.ACTION_MOVE -> {
                // 历史采样点：一次事件里可能夹着几十个中间点，全收下来笔迹才细腻
                val h = event.historySize
                for (i in 0 until h) {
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
                if (isStylus) stylusDown = false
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

        // 沿最后一段的方向外推，补偿整条链路的延迟
        if (prediction > 0f && currentCount >= 6) {
            predX = x + (x - px) * prediction
            predY = y + (y - py) * prediction
            hasPred = true
        } else {
            hasPred = false
        }

        // 脏矩形只覆盖「上一段 + 这一笔的预测端点」，墨水屏就只刷这一小块
        val pad = 20f
        val ex = if (hasPred) predX else x
        val ey = if (hasPred) predY else y
        invalidate(
            (minOf(px, x, ex) - pad).toInt(),
            (minOf(py, y, ey) - pad).toInt(),
            (maxOf(px, x, ex) + pad).toInt(),
            (maxOf(py, y, ey) + pad).toInt()
        )
    }

    private fun endStroke() {
        val arr = current ?: return
        current = null
        val n = currentCount
        currentCount = 0
        hasPred = false
        if (n >= 6) {
            strokes.add(Stroke.Touch(arr.copyOf(n)))
            onContentChanged?.invoke()
        }
        invalidate()
    }

    // ---------------- 编辑 ----------------

    internal fun appendNative(completed: List<InkStroke>) {
        completed.filter { it.points.isNotEmpty() }.forEach { strokes.add(Stroke.Native(it)) }
        invalidate()
    }

    override fun undo() {
        if (strokes.isNotEmpty()) {
            strokes.removeAt(strokes.size - 1)
            invalidateCommitted()
            invalidate()
            onContentChanged?.invoke()
        }
    }

    override fun clear() {
        strokes.clear()
        current = null
        currentCount = 0
        hasPred = false
        invalidateCommitted()
        invalidate()
        onContentChanged?.invoke()
    }

    // ---------------- 导出 ----------------

    /**
     * 把当前内容画成一张位图，交给多模态模型识别。
     *
     * 黑字白底：模型对白底黑字的手写识别最稳，深色主题下也要导出成白底。
     * [scale] 用来把长边缩到模型友好的尺寸。
     */
    override fun exportBitmap(scale: Float, padding: Int): Bitmap? {
        if (isEmpty() || width <= 0 || height <= 0) return null
        val w = (width * scale).toInt().coerceAtLeast(1)
        val h = (height * scale).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        c.scale(scale, scale)
        c.translate(padding.toFloat(), padding.toFloat())
        c.clipRect(0, 0, width, height)

        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.BLACK
        }
        for (s in strokes) drawCommitted(c, s, p, scale)
        current?.let { drawStroke(c, it, currentCount, p, scale) }
        return bmp
    }

    /** 内容的外接矩形，用来裁掉大片空白再送给模型 */
    override fun contentBounds(): RectF? {
        if (isEmpty()) return null
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        fun scan(a: FloatArray, n: Int) {
            var i = 0
            while (i + 2 < n) {
                if (a[i] < l) l = a[i]
                if (a[i] > r) r = a[i]
                if (a[i + 1] < t) t = a[i + 1]
                if (a[i + 1] > b) b = a[i + 1]
                i += 3
            }
        }
        for (s in strokes) when (s) {
            is Stroke.Touch -> scan(s.samples, s.samples.size)
            is Stroke.Native -> {
                val radius = s.ink.widthPx / 2f
                // Preserve raw coordinates. Constrain only the bounds used to crop the rendered bitmap.
                val bounds = RectF(s.ink.bounds).apply { inset(-radius, -radius) }
                if (bounds.intersect(0f, 0f, width.toFloat(), height.toFloat())) {
                    l = minOf(l, bounds.left)
                    t = minOf(t, bounds.top)
                    r = maxOf(r, bounds.right)
                    b = maxOf(b, bounds.bottom)
                }
            }
        }
        current?.let { scan(it, currentCount) }
        if (r < l) return null
        return RectF(l, t, r, b)
    }

    // ---------------- 绘制 ----------------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        committed = null
        committedCanvas = null
        committedStrokes = 0
    }

    private fun ensureCommitted(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val b = committed
        if (b == null || b.width != w || b.height != h) {
            committed = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            committedCanvas = Canvas(committed!!)
            committedStrokes = 0
        }
    }

    private fun invalidateCommitted() {
        committedStrokes = 0
        committed?.eraseColor(Color.TRANSPARENT)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(paperColor)

        ensureCommitted(width, height)
        val cb = committedCanvas
        if (cb != null) {
            // 撤销/清空之后已完成的笔画变少了，缓存作废重来
            if (committedStrokes > strokes.size) invalidateCommitted()
            if (committedStrokes < strokes.size) {
                ink.color = inkColor
                for (i in committedStrokes until strokes.size) {
                    drawCommitted(cb, strokes[i], ink, 1f)
                }
                committedStrokes = strokes.size
            }
            committed?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        }

        // 正在写的那一笔
        ink.color = inkColor
        current?.let { arr ->
            drawStroke(canvas, arr, currentCount, ink, 1f)
            if (hasPred && currentCount >= 3) {
                ink.strokeWidth = widthFor(arr[currentCount - 1])
                canvas.drawLine(
                    arr[currentCount - 3], arr[currentCount - 2], predX, predY, ink
                )
            }
        }
    }

    /**
     * 压感范围因笔和力度而异（实测同一台设备上出现过 0.15~2.7 和 0.2~11 两种区间），
     * 所以按**本笔**的最大值自适应归一化，避免轻写时线条细得看不见。
     */
    private fun widthFor(pressure: Float): Float {
        val scale = maxOf(MIN_PRESSURE_RANGE, strokeMaxPressure)
        return MIN_WIDTH + (pressure / scale).coerceIn(0f, 1f) * (MAX_WIDTH - MIN_WIDTH)
    }

    private fun drawCommitted(canvas: Canvas, stroke: Stroke, paint: Paint, scale: Float) {
        when (stroke) {
            is Stroke.Touch -> drawStroke(canvas, stroke.samples, stroke.samples.size, paint, scale)
            is Stroke.Native -> {
                val points = stroke.ink.points
                paint.strokeWidth = stroke.ink.widthPx
                var last = points.first()
                canvas.drawPoint(last.x, last.y, paint)
                for (i in 1 until points.size) {
                    val next = points[i]
                    canvas.drawLine(last.x, last.y, next.x, next.y, paint)
                    last = next
                }
            }
        }
    }

    private fun drawStroke(
        canvas: Canvas,
        arr: FloatArray,
        count: Int,
        paint: Paint,
        scale: Float
    ) {
        var i = 0
        while (i + 5 < count) {
            paint.strokeWidth = widthFor(arr[i + 2]) * scale
            canvas.drawLine(arr[i], arr[i + 1], arr[i + 3], arr[i + 4], paint)
            i += 3
        }
    }

    private companion object {
        /** 一笔最多 8192 个点，够写很长的一划了 */
        const val CAPACITY = 3 * 8192

        /** 自适应归一化的下限，防止轻轻一点就按最小压力归一化导致线条爆粗 */
        const val MIN_PRESSURE_RANGE = 3f
        const val MIN_WIDTH = 1.6f
        const val MAX_WIDTH = 5.4f
    }
}
