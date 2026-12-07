package com.oracle.answerbook

import android.content.Context
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.lang.reflect.Proxy

internal data class InkPoint(val x: Float, val y: Float, val eventTime: Long, val pressure: Float)
internal data class InkStroke(val penType: Int, val widthPx: Float, val colorArgb: Int,
    val bounds: RectF, val points: List<InkPoint>)

/** PaperDirectTest 0.7.0's firmware binding, without the diagnostic UI or Java input trace. */
internal class HuaweiDirectInk(
    context: Context,
    onStroke: (InkStroke) -> Unit,
    private val onUnavailable: () -> Unit
) : SurfaceHolder.Callback {
    private val edit = Class.forName("android.eink.view.edit.HWEditView")
    private val surface = Class.forName("android.eink.view.IFBHandSurface")
    private val listener = Class.forName("android.eink.view.IAhwTouchListener")
    private val track = Class.forName("android.eink.view.edit.IHWTrack")
    private val point = Class.forName("android.eink.view.edit.HWPoint")
    private val eventTime = point.getField("eventtime")
    private val pressure = point.getField("pressure")
    private val getPoints = track.getMethod("getPoints")
    private val getPenType = track.getMethod("getPenType")
    private val getPenWidth = track.getMethod("getPenWidth")
    private val getPenColor = track.getMethod("getPenColor")
    private val getBounds = track.getMethod("getBounds")
    val view = edit.getConstructor(Context::class.java).newInstance(context) as SurfaceView
    private val board = checkNotNull(edit.getMethod("getFBSurface").invoke(view))
    private val auto = surface.getMethod("setAutoHandWrite", Boolean::class.javaPrimitiveType)
    private val state = edit.getMethod("setState", Int::class.javaPrimitiveType)
    private val setPen = surface.getMethod("setAhwPen", Int::class.javaPrimitiveType,
        Float::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    private val simplePen = Class.forName("android.eink.view.HandPenConfig").getField("PEN_TYPE_SIMPLE").getInt(null)
    private val getTracks = edit.getMethod("getTrackList")
    private val setTracks = edit.getMethod("setTrackList", List::class.java)
    private val receiving = edit.getMethod("isReceivingTrack")
    private val buffer = edit.getMethod("getActiveBuffer")
    private val handwriting = edit.getField("STATE_HADNWRITE").getInt(null)
    private val idle = edit.getField("STATE_NONE").getInt(null)
    private val epdc = Class.forName("android.eink.EPDCDevice")
    private val getCompare = epdc.getMethod("getNeedCompareFrame")
    private val setCompare = epdc.getMethod("setNeedCompareFrame", Boolean::class.javaPrimitiveType)
    private var previousCompare: Boolean? = null
    private var requested = false
    private var active = false
    private var ready = false
    private var failed = false
    private var surfaceGeneration = 0
    private var sawPoint = false
    var penColor: Int = Color.BLACK
        private set

    init {
        auto.invoke(board, false)
        state.invoke(view, idle)
        setPen.invoke(board, simplePen, 4f, penColor)
        surface.getMethod("setAhwToolTypes", IntArray::class.java).invoke(board,
            intArrayOf(MotionEvent.TOOL_TYPE_STYLUS))
        val callback = Proxy.newProxyInstance(listener.classLoader, arrayOf(listener)) { proxy, method, args ->
            when (method.name) {
                "onAhwAddPoint" -> { sawPoint = true; null }
                "onAhwAddTrack" -> {
                    // The framework listener has already appended the track. Copy it now, not in a later task.
                    if (sawPoint) {
                        sawPoint = false
                        try {
                            (getTracks.invoke(view) as List<*>).lastOrNull()?.let { onStroke(copyStroke(it)) }
                        } catch (e: Exception) {
                            Log.w(TAG, "Completed track callback failed", e)
                        }
                    }
                    null
                }
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "AnswerBook native track observer"
                else -> null
            }
        }
        surface.getMethod("setAhwTouchListener", listener).invoke(board, callback)
        val picture = checkNotNull(edit.getMethod("getSurfacePicture").invoke(view))
        picture.javaClass.getMethod("bindColor", Int::class.javaPrimitiveType).invoke(picture, Color.TRANSPARENT)
        view.holder.addCallback(this)
    }

    private fun copyStroke(raw: Any): InkStroke {
        val points = (getPoints.invoke(raw) as List<*>).map {
            val p = it as PointF
            InkPoint(p.x, p.y, eventTime.getLong(p), pressure.getFloat(p))
        }
        return InkStroke(getPenType.invoke(raw) as Int, getPenWidth.invoke(raw) as Float,
            getPenColor.invoke(raw) as Int, RectF(getBounds.invoke(raw) as RectF), points)
    }

    private fun completedTracks(): List<Any> {
        check(receiving.invoke(view) != true) { "仍在接收手写笔迹" }
        return (getTracks.invoke(view) as List<*>).filterNotNull()
    }

    fun snapshot(): List<InkStroke> = completedTracks().map(::copyStroke)

    /** Change the native brush only after the host has taken over the previous color's tracks. */
    fun setBrushColor(color: Int) {
        check(!active && completedTracks().isEmpty())
        setPen.invoke(board, simplePen, 4f, color)
        penColor = color
    }

    fun erase(lastOnly: Boolean) {
        val tracks = completedTracks()
        if (tracks.isEmpty()) return
        setTracks.invoke(view, if (lastOnly) ArrayList(tracks.dropLast(1)) else arrayListOf<Any>())
    }

    fun enable(enable: Boolean) {
        requested = enable
        applyState()
    }

    private fun applyState() {
        val next = requested && ready && !failed
        if (next == active) return
        try {
            if (next) {
                previousCompare = getCompare.invoke(null) as Boolean
                setCompare.invoke(null, false)
                state.invoke(view, handwriting)
                auto.invoke(board, true)
                active = true
                Log.i(TAG, "Native handwriting enabled")
            } else {
                stop()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Native handwriting state change failed", e)
            fail()
        }
    }

    private fun stop() {
        try {
            auto.invoke(board, false)
        } finally {
            try {
                state.invoke(view, idle)
            } finally {
                active = false
                previousCompare?.let { setCompare.invoke(null, it) }
                previousCompare = null
            }
        }
    }

    private fun fail() {
        if (failed) return
        failed = true
        runCatching { stop() }.onFailure { Log.w(TAG, "Native handwriting cleanup failed", it) }
        view.post(onUnavailable)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val generation = ++surfaceGeneration
        ready = false
        applyState()
        // The framework binds the active buffer in its holder callback on this same turn.
        view.post {
            if (failed || generation != surfaceGeneration || !holder.surface.isValid) return@post
            try {
                check(buffer.invoke(view) != null) { "厂商帧缓冲未绑定" }
                ready = true
                Log.i(TAG, "Native surface bound ${width}x$height")
                applyState()
            } catch (e: Exception) {
                Log.w(TAG, "Native surface binding failed", e)
                fail()
            }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceGeneration++
        ready = false
        applyState()
    }

    companion object {
        private const val TAG = "HuaweiDirectInk"

        fun supported() = Build.VERSION.SDK_INT >= 29 && Build.MANUFACTURER.equals("HUAWEI", true) &&
            Build.MODEL.replace('_', '-') == "HMW-W09"
    }
}
