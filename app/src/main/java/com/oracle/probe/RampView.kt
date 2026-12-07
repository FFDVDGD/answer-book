package com.oracle.probe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/**
 * 灰度标尺：16 级平滑灰阶 + 同灰度的 Bayer 抖动版 + 不同灰度的文字。
 * 用来判断面板在当前刷新模式下到底能显示几级灰度。
 * 内容缓存在 Bitmap 里，避免每帧重算抖动点阵。
 */
class RampView(context: Context) : View(context) {

    private var cache: Bitmap? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cache = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        var bmp = cache
        if (bmp == null || bmp.width != width || bmp.height != height) {
            bmp = render(width, height)
            cache = bmp
        }
        canvas.drawBitmap(bmp, 0f, 0f, null)
    }

    private fun render(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)

        val pad = 20f
        val steps = 16
        val cellW = ((w - pad * 2) / steps).toInt()
        val rampH = 44f
        val fill = Paint().apply { style = Paint.Style.FILL }

        // --- 平滑灰阶 ---
        for (i in 0 until steps) {
            val v = (255.0 * i / (steps - 1)).toInt()
            fill.color = Color.rgb(v, v, v)
            c.drawRect(pad + i * cellW, 6f, pad + (i + 1) * cellW, 6f + rampH, fill)
        }

        // --- Bayer 8x8 抖动版（同样 16 级，用点阵模拟）---
        val dTop = 6f + rampH + 6f
        val bayer = BAYER8
        for (i in 0 until steps) {
            val target = (255.0 * i / (steps - 1)).toInt()
            val x0 = (pad + i * cellW).toInt()
            for (y in 0 until rampH.toInt()) {
                val by = (y and 7) * 8
                for (x in 0 until cellW) {
                    val on = target > bayer[by + (x and 7)]
                    fill.color = if (on) Color.BLACK else Color.WHITE
                    c.drawPoint((x0 + x).toFloat(), dTop + y, fill)
                }
            }
        }

        // --- 不同灰度的文字 ---
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f }
        val tTop = dTop + rampH + 34f
        val grays = intArrayOf(0, 64, 128, 192, 255)
        for ((idx, g) in grays.withIndex()) {
            tp.color = Color.rgb(g, g, g)
            c.drawText("$g  答案之书 Answer", pad, tTop + idx * 34f, tp)
        }

        // --- 细线可见性 ---
        tp.color = Color.BLACK
        c.drawText("细线:", pad, tTop + grays.size * 34f + 24f, tp)
        val lp = Paint().apply { color = Color.BLACK; strokeWidth = 1f }
        for (i in 0 until 4) {
            val y = tTop + grays.size * 34f + 14f + i * 4f
            c.drawLine(pad + 70f, y, w - pad, y, lp)
        }

        return bmp
    }

    companion object {
        private val BAYER8 = intArrayOf(
            0, 32, 8, 40, 2, 34, 10, 42,
            48, 16, 56, 24, 50, 18, 58, 26,
            12, 44, 4, 36, 14, 46, 6, 38,
            60, 28, 52, 20, 62, 30, 54, 22,
            3, 35, 11, 43, 1, 33, 9, 41,
            51, 19, 59, 27, 49, 17, 57, 25,
            15, 47, 7, 39, 13, 45, 5, 37,
            63, 31, 55, 23, 61, 29, 53, 21
        ).map { it * 4 }.toIntArray()
    }
}
