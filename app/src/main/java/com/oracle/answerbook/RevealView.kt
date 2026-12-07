package com.oracle.answerbook

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import java.util.Calendar
import kotlin.math.max

/**
 * 答案的「魔法显现」效果：从左到右一个字一个字出现，每个字由浅灰渐深到墨色。
 *
 * 为什么是灰度渐显而不是透明度渐显：
 * 墨水屏只能用刷新模式给的灰阶。透明度混合出的是中间灰，但只有带灰阶的模式
 * （GC16 系列，16 级）画得出来，纯 DU 只有黑白两位。所以显现期间必须保持在
 * GC16 系模式上，不能切 DU —— 这也是为什么显现比手写慢：手写要快，显现要好看。
 *
 * 步进节奏跟着**真实绘制**走，而不是定时器：墨水屏一次局部刷新要 100~200ms，
 * 如果按固定 60ms 定时推进，invalidate 会被合并，字就会一跳一跳地出现。
 * 这里改成在 onDraw 之后才安排下一步，动画速度自动贴合面板的真实刷新速度。
 */
class RevealView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class Glyph(val ch: String, val x: Float, val y: Float, val w: Float)

    var inkColor: Int = Color.BLACK
        set(v) { field = v; invalidate() }

    var paperColor: Int = Color.WHITE
        set(v) { field = v; invalidate() }

    /** 每个字的渐变步数。步数越多越柔和，但也越慢。 */
    var fadeSteps: Int = 4

    /** 每一步之间的间隔（ms）。墨水屏刷新本身就要 100ms 左右，设太小只会被合并。 */
    var stepMs: Long = 90L

    /**
     * 落款浮现的步进间隔。比正文慢得多 —— 它是收尾，要"缓缓"落下来，
     * 跟着正文的节奏走会显得很赶。
     */
    var colophonStepMs: Long = 200L

    var textSizeSp: Float = 64f
        set(v) { field = v; paint.textSize = v; layoutDirty = true; invalidate() }

    /** 显现结束后的回调（自然结束或被打断都会调一次） */
    var onFinished: (() -> Unit)? = null

    /**
     * 落款：答案显完后，**右下角**缓缓浮现的一方小印，像画上的压角章。
     *
     * 印面按传统排成 2×2 —— 上行「9月」，下行「26日」。留空则不画落款。
     * 正文全部显完之后才开始浮现，免得和正在显现的字抢注意力。
     */
    var colophonLines: List<String> = emptyList()
        set(v) { field = v; layoutDirty = true; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = textSizeSp
        typeface = Typeface.SANS_SERIF
    }

    /** 答案正文字体。换字体要重新排版 —— 字宽变了，换行位置也变。 */
    var typeface: Typeface = Typeface.SANS_SERIF
        set(v) {
            field = v
            paint.typeface = v
            layoutDirty = true
            invalidate()
        }

    private val handler = Handler(Looper.getMainLooper())

    private var fullText: String = ""
    private val glyphs = ArrayList<Glyph>()
    private var layoutDirty = true

    /** 已经完全显现的字数 */
    private var revealed = 0
    /** 正在渐显的那个字的进度 0..1 */
    private var progress = 0f
    private var animating = false
    private var stepScheduled = false

    private val tmpBounds = Rect()

    /** 落款专用画笔，避免和正文的 paint 互相污染 */
    private val sealPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var colophonProgress = 0f
    private var colophonLeft = 0f
    private var colophonTop = 0f
    private var colophonSize = 0f

    // ---------------- 对外接口 ----------------

    /** 开始显现一段文字。会打断上一次。 */
    fun reveal(text: String) {
        handler.removeCallbacksAndMessages(null)
        fullText = text.trim()
        layoutDirty = true
        revealed = 0
        progress = 0f
        colophonProgress = 0f
        animating = fullText.isNotEmpty()
        stepScheduled = false
        invalidate()
        if (!animating) onFinished?.invoke()
    }

    /** 立刻显示完整文字和落款（用户点击跳过） */
    fun completeNow() {
        handler.removeCallbacksAndMessages(null)
        stepScheduled = false
        if (animating) {
            revealed = glyphs.size
            progress = 1f
            colophonProgress = 1f
            animating = false
            invalidate()
            onFinished?.invoke()
        }
    }

    val isAnimating: Boolean get() = animating

    // ---------------- 排版 ----------------

    private fun doLayout() {
        layoutDirty = false
        glyphs.clear()
        if (fullText.isEmpty() || width <= 0) return

        val padH = paddingLeft + paddingRight + 48
        val avail = width - padH
        if (avail <= 0) return

        val lineH = paint.fontSpacing
        val lines = ArrayList<ArrayList<Glyph>>()
        var line = ArrayList<Glyph>()
        var x = 0f

        fun flush() {
            if (line.isNotEmpty()) {
                lines.add(line)
                line = ArrayList()
            }
            x = 0f
        }

        for (ch in fullText) {
            if (ch == '\n') {
                flush()
                continue
            }
            val s = ch.toString()
            val w = paint.measureText(s)
            if (x + w > avail && line.isNotEmpty()) flush()
            line.add(Glyph(s, x, 0f, w))
            x += w
        }
        flush()

        // 落款压在右下角，像画上的压角章。正文照常居中，不必为它让位。
        colophonSize = textSizeSp * 1.25f
        colophonLeft = width - COLOPHON_MARGIN - colophonSize
        colophonTop = height - COLOPHON_MARGIN - colophonSize

        // 垂直居中 + 每行水平居中
        val totalH = lines.size * lineH
        val padV = paddingTop + paddingBottom
        var baseline = paddingTop +
            max(0f, (height - padV - totalH) / 2f) +
            -paint.fontMetrics.ascent
        for (l in lines) {
            val lineW = l.sumOf { it.w.toDouble() }.toFloat()
            val startX = paddingLeft + (width - paddingLeft - paddingRight - lineW) / 2f
            for (g in l) {
                glyphs.add(Glyph(g.ch, g.x + startX, baseline, g.w))
            }
            baseline += lineH
        }
    }

    // ---------------- 绘制 ----------------

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(paperColor)

        if (layoutDirty) doLayout()
        if (glyphs.isEmpty()) return

        val count = glyphs.size
        val shown = revealed.coerceAtMost(count)

        for (i in 0 until shown) {
            paint.color = inkColor
            drawGlyph(canvas, glyphs[i])
        }
        // 正在渐显的那个字：从浅灰走到墨色
        if (animating && shown < count) {
            paint.color = blend(FADE_FROM, inkColor, progress)
            drawGlyph(canvas, glyphs[shown])
        }

        // 落款：正文全部显完之后才浮现
        if (colophonProgress > 0f && colophonLines.isNotEmpty()) {
            drawColophon(canvas)
        }

        // 排下一步。放在 onDraw 之后，保证一步对应一次真实刷新。
        // 落款阶段用更慢的间隔，让它"缓缓"落下来。
        if (animating && !stepScheduled) {
            stepScheduled = true
            val delay = if (revealed < glyphs.size) stepMs else colophonStepMs
            handler.postDelayed({
                stepScheduled = false
                step()
            }, delay)
        }
    }

    /**
     * 画方印。
     *
     * 颜色比正文淡一档（0.8 倍墨色），像盖上去的印而不是印上去的字；
     * 印面按传统排成 2×2，上行「9月」下行「26日」。
     */
    private fun drawColophon(canvas: Canvas) {
        val t = colophonProgress.coerceIn(0f, 1f)
        val left = colophonLeft
        val top = colophonTop

        sealPaint.color = blend(paperColor, inkColor, t * 0.8f)
        sealPaint.style = Paint.Style.STROKE
        sealPaint.strokeWidth = max(2f, colophonSize * 0.035f)
        canvas.drawRect(left, top, left + colophonSize, top + colophonSize, sealPaint)

        sealPaint.style = Paint.Style.FILL
        sealPaint.textAlign = Paint.Align.CENTER
        sealPaint.typeface = typeface
        sealPaint.textSize = colophonSize * 0.34f
        val cx = left + colophonSize / 2f
        val lineH = sealPaint.fontSpacing
        var y = top + colophonSize / 2f - lineH * colophonLines.size / 2f -
            sealPaint.fontMetrics.ascent
        for (l in colophonLines) {
            canvas.drawText(l, cx, y, sealPaint)
            y += lineH
        }
    }

    private fun drawGlyph(canvas: Canvas, g: Glyph) {
        canvas.drawText(g.ch, g.x, g.y, paint)
    }

    private fun step() {
        if (!animating) return

        // 阶段一：正文逐字渐显
        if (revealed < glyphs.size) {
            progress += 1f / fadeSteps
            if (progress >= 1f) {
                progress = 0f
                revealed++
            }
            if (revealed < glyphs.size) {
                invalidate(dirtyRectFor(revealed))
                return
            }
            // 最后一个字显完了：没有落款就直接收尾，有落款就转去盖印
            if (colophonLines.isEmpty()) finish() else invalidate(colophonRect())
            return
        }

        // 阶段二：落款浮现
        colophonProgress += 1f / COLOPHON_STEPS
        invalidate(colophonRect())
        if (colophonProgress >= 1f) finish()
    }

    private fun finish() {
        animating = false
        invalidate()
        onFinished?.invoke()
    }

    private fun colophonRect(): Rect {
        val pad = 12
        return Rect(
            (colophonLeft - pad).toInt(),
            (colophonTop - pad).toInt(),
            (colophonLeft + colophonSize + pad).toInt(),
            (colophonTop + colophonSize + pad).toInt()
        )
    }

    private fun dirtyRectFor(index: Int): Rect {
        if (index !in glyphs.indices) return Rect(0, 0, width, height)
        val g = glyphs[index]
        paint.getTextBounds(g.ch, 0, g.ch.length, tmpBounds)
        val pad = 6
        return Rect(
            (g.x + tmpBounds.left - pad).toInt(),
            (g.y + tmpBounds.top - pad).toInt(),
            (g.x + tmpBounds.right + pad).toInt(),
            (g.y + tmpBounds.bottom + pad).toInt()
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutDirty = true
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    companion object {
        /**
         * 落款印面的日期，按传统排成 2×2：上行「9月」，下行「26日」。
         *
         * 传时间戳而不是"今天" —— 历史重放时盖的应该是**当时**的日期，
         * 不然所有旧记录都会显示今天的日子。
         */
        fun dateSealLines(timeMillis: Long): List<String> {
            val cal = Calendar.getInstance().apply { timeInMillis = timeMillis }
            return listOf(
                "${cal.get(Calendar.MONTH) + 1}月",
                "${cal.get(Calendar.DAY_OF_MONTH)}日"
            )
        }

        /** 渐显的起始色：浅到几乎看不见，但仍在 16 级灰阶范围内 */
        private const val FADE_FROM = 0xFFC8C8C8.toInt()

        /** 落款浮现的步数。步数多一些、间隔慢一些，才有"缓缓落下来"的感觉 */
        private const val COLOPHON_STEPS = 8

        /** 落款距右下角的边距 */
        private const val COLOPHON_MARGIN = 56f

        private fun blend(from: Int, to: Int, t: Float): Int {
            val u = t.coerceIn(0f, 1f)
            val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * u).toInt()
            val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * u).toInt()
            val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * u).toInt()
            return Color.rgb(r, g, b)
        }
    }
}
