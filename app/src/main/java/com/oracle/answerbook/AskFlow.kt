package com.oracle.answerbook

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF

/**
 * 提问流程：手写图 → 转写 → 箴言 → 存档。
 *
 * 纯流程，不碰任何 View。阻塞执行，调用方自己放到后台线程；
 * [onPhase] 在执行线程上回调，UI 拿它切换等待文案。
 */
object AskFlow {

    /** 转写阶段 / 回答阶段。 */
    enum class Phase { READING, THINKING }

    /** 裁不出有效的手写区域 —— 字迹太淡或太小。 */
    class TooFaint : Exception("字迹太淡，看不清")

    fun run(
        settings: Settings,
        full: Bitmap,
        bounds: RectF?,
        onPhase: (Phase) -> Unit
    ): HistoryEntry {
        val askBitmap = buildAskBitmap(full, bounds) ?: throw TooFaint()
        onPhase(Phase.READING)
        val question = ApiClient.transcribe(settings, askBitmap)
        if (question.isBlank()) throw ApiClient.ApiError.Empty()
        onPhase(Phase.THINKING)
        val answer = ApiClient.ask(settings, question)
        // 历史里存一张缩略图就够了，原图太占空间
        val thumb = scaleToLongEdge(full, 900)
        return Store.addHistory(question, answer, thumb)
    }

    /**
     * 送给模型的手写图。
     *
     * 先按内容裁掉大片空白（模型对居中的小字迹识别率会下降），再把长边缩到 1280 以内
     * —— 太大徒增 token 和耗时，太小笔画会糊。始终导出成白底黑字，深色主题也一样，
     * 模型对白底黑字的手写最稳。
     */
    private fun buildAskBitmap(full: Bitmap, bounds: RectF?): Bitmap? {
        val b = bounds ?: return null
        val margin = 48f
        val rect = Rect(
            (b.left - margin).coerceAtLeast(0f).toInt(),
            (b.top - margin).coerceAtLeast(0f).toInt(),
            (b.right + margin).coerceAtMost(full.width.toFloat()).toInt(),
            (b.bottom + margin).coerceAtMost(full.height.toFloat()).toInt()
        )
        if (rect.width() < 12 || rect.height() < 12) return null
        val cropped = try {
            Bitmap.createBitmap(full, rect.left, rect.top, rect.width(), rect.height())
        } catch (t: Throwable) {
            return null
        }
        return scaleToLongEdge(cropped, 1280)
    }

    private fun scaleToLongEdge(src: Bitmap, maxEdge: Int): Bitmap {
        val longEdge = maxOf(src.width, src.height)
        if (longEdge <= maxEdge) return src
        val k = maxEdge.toFloat() / longEdge
        return Bitmap.createScaledBitmap(
            src,
            (src.width * k).toInt().coerceAtLeast(1),
            (src.height * k).toInt().coerceAtLeast(1),
            true
        )
    }
}
