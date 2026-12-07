package com.oracle.answerbook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast

interface InkCanvas {
    var inkColor: Int
    var paperColor: Int
    var prediction: Float
    var stylusOnly: Boolean
    var onPenStateChanged: ((Boolean) -> Unit)?
    var onContentChanged: (() -> Unit)?
    fun isEmpty(): Boolean
    fun undo()
    fun clear()
    fun exportBitmap(scale: Float = 1f, padding: Int = 24): Bitmap?
    fun contentBounds(): RectF?
}

/** Owns one write rectangle. Native and application ink use the same local pixel origin. */
internal class HwInkSurface(context: Context) : FrameLayout(context), InkCanvas {
    private val appInk = InkView(context)
    private val main = Handler(Looper.getMainLooper())
    private val reported = ArrayList<InkStroke>()
    private var vendor: HuaweiDirectInk? = null
    private var vendorFailed = false
    private var rejectedBrushColor: Int? = null
    private var foreground = false
    private var focused = false
    private var hardwareInk = false
    private var writingAllowed = true
    private var transferring = false
    @Volatile private var batch = 0

    override var inkColor: Int by appInk::inkColor
    override var paperColor: Int by appInk::paperColor
    override var prediction: Float by appInk::prediction
    override var stylusOnly: Boolean by appInk::stylusOnly
    override var onPenStateChanged: ((Boolean) -> Unit)? by appInk::onPenStateChanged
    override var onContentChanged: (() -> Unit)? by appInk::onContentChanged

    init {
        addView(appInk, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun useHardwareInk(enabled: Boolean) {
        hardwareInk = enabled
        reconcile()
    }

    fun foreground(active: Boolean) {
        foreground = active
        reconcile()
    }

    fun focus(active: Boolean) {
        focused = active
        reconcile()
    }

    fun allowWriting(allowed: Boolean) {
        writingAllowed = allowed
        reconcile()
    }

    private fun reconcile() {
        val wantsNative = hardwareInk && stylusOnly && inkColor != rejectedBrushColor &&
            isHardwareAccelerated && HuaweiDirectInk.supported() && !vendorFailed
        if (wantsNative && foreground && vendor == null) {
            try {
                val ink = HuaweiDirectInk(context, onStroke = { stroke ->
                    val receivedBatch = batch
                    // Touching UI stays on the host main thread; the adapter has already copied the track.
                    if (Looper.myLooper() == Looper.getMainLooper()) record(stroke, receivedBatch)
                    else main.post { record(stroke, receivedBatch) }
                }, onUnavailable = ::fallBack)
                vendor = ink
                ink.view.visibility = View.GONE
                addView(ink.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            } catch (e: Exception) {
                Log.w(TAG, "Native handwriting unavailable", e)
                fallBack()
                return
            }
        }
        val ink = vendor
        val canWrite = foreground && focused && writingAllowed && !transferring
        if (ink != null) {
            val recolor = ink.penColor != inkColor
            if (!wantsNative || recolor) {
                ink.enable(false)
                // The app redraws old strokes in the new theme before the native brush changes.
                if (ink.view.visibility == View.VISIBLE && !transferring && foreground) {
                    takeOver { success -> if (success) reconcile() }
                    return
                }
            }
            // Bind the Surface on resume; focus gates the pen, not buffer preparation.
            if (wantsNative && foreground && writingAllowed && !transferring) {
                if (recolor) {
                    try {
                        ink.setBrushColor(inkColor)
                    } catch (e: Exception) {
                        rejectedBrushColor = inkColor
                        Log.w(TAG, "Native brush color unavailable", e)
                        Toast.makeText(context, "当前主题的原生墨色不可用，已切换普通画布", Toast.LENGTH_SHORT).show()
                        reconcile()
                        return
                    }
                }
                ink.view.visibility = View.VISIBLE
            }
            ink.enable(canWrite && wantsNative)
        }
        appInk.acceptInput = canWrite && (ink == null || ink.view.visibility != View.VISIBLE)
    }

    private fun record(stroke: InkStroke, receivedBatch: Int) {
        if (!isAttachedToWindow || receivedBatch != batch || stroke.points.isEmpty()) return
        reported.add(stroke)
        onContentChanged?.invoke()
        // A theme switch during a pending track can finish once that track is delivered.
        if (vendor?.penColor != inkColor && !transferring) main.post { reconcile() }
    }

    /** Called when the host needs stable, app-owned ink (model request or a new canvas mode). */
    fun takeOver(done: (Boolean) -> Unit) {
        if (transferring) { done(false); return }
        val ink = vendor?.takeIf { it.view.visibility == View.VISIBLE }
        if (ink == null || Build.VERSION.SDK_INT < 29) { done(true); return }
        transferring = true
        appInk.acceptInput = false
        ink.enable(false)
        val strokes = nativeOperation { ink.snapshot() }
        if (strokes == null) {
            transferring = false
            done(false)
            return
        }
        if (strokes.isEmpty()) {
            batch++
            reported.clear()
            ink.view.visibility = View.GONE
            transferring = false
            onContentChanged?.invoke()
            done(true)
            return
        }

        // Both children occupy the exact write rectangle; do not add the toolbar/status-bar offset.
        // A frame commit acknowledges Android submission, not the physical e-ink waveform.
        val submittedBatch = batch
        viewTreeObserver.registerFrameCommitCallback {
            main.post {
                if (!isAttachedToWindow || vendor !== ink || batch != submittedBatch) return@post
                batch++
                reported.clear()
                try {
                    ink.erase(lastOnly = false)
                } catch (e: Exception) {
                    // The app already owns the full snapshot; retire this Surface instead of replaying twice.
                    Log.w(TAG, "Cannot clear transferred native ink", e)
                    vendorFailed = true
                    removeView(ink.view)
                    vendor = null
                }
                ink.view.visibility = View.GONE
                transferring = false
                onContentChanged?.invoke()
                done(true)
            }
        }
        appInk.appendNative(strokes)
    }

    private fun fallBack() {
        if (vendorFailed) return
        vendorFailed = true
        val ink = vendor
        if (ink != null && !transferring) {
            takeOver { success ->
                if (!success) {
                    appInk.appendNative(reported.toList())
                    reported.clear()
                    batch++
                }
                removeView(ink.view)
                vendor = null
                reconcile()
            }
        } else {
            reconcile()
        }
        Toast.makeText(context, "原生直写不可用，已切换普通画布", Toast.LENGTH_SHORT).show()
    }

    override fun isEmpty(): Boolean = reported.isEmpty() && appInk.isEmpty()

    override fun undo() {
        if (transferring || !writingAllowed) return
        val ink = vendor?.takeIf { it.view.visibility == View.VISIBLE }
        if (ink == null) { appInk.undo(); return }
        ink.enable(false)
        nativeOperation<Unit> {
            val strokes = ink.snapshot()
            if (strokes.isEmpty()) appInk.undo() else ink.erase(lastOnly = true)
            batch++
            reported.clear()
            if (strokes.isNotEmpty()) reported.addAll(strokes.dropLast(1))
            onContentChanged?.invoke()
        }
        reconcile()
    }

    override fun clear() {
        if (transferring) return
        vendor?.takeIf { it.view.visibility == View.VISIBLE }?.let {
            it.enable(false)
            if (nativeOperation { it.erase(lastOnly = false) } == null) { reconcile(); return }
        }
        batch++
        reported.clear()
        appInk.clear()
        reconcile()
    }

    private inline fun <T : Any> nativeOperation(action: () -> T): T? = try {
        action()
    } catch (e: Exception) {
        Log.w(TAG, "Cannot edit native ink yet", e)
        Toast.makeText(context, "笔迹尚未就绪，请抬笔后再试", Toast.LENGTH_SHORT).show()
        null
    }

    override fun exportBitmap(scale: Float, padding: Int): Bitmap? = appInk.exportBitmap(scale, padding)
    override fun contentBounds(): RectF? = appInk.contentBounds()

    override fun onDetachedFromWindow() {
        vendor?.enable(false)
        super.onDetachedFromWindow()
    }

    private companion object { const val TAG = "HwInkSurface" }
}
