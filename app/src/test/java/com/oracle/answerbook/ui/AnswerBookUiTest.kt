package com.oracle.answerbook.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.oracle.answerbook.Settings
import com.oracle.answerbook.Store
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.InetSocketAddress

/**
 * 手写与提问流程的契约测试：只认笔、掌拒、白底黑字导出，
 * 以及「手写 → 转写 → 箴言 → 存档 → 上页」整条链路（API 用本机假服务）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnswerBookUiTest {

    private fun app() = RuntimeEnvironment.getApplication()

    private fun ink(): InkView = InkView(app()).apply {
        measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        )
        layout(0, 0, 600, 400)
    }

    private fun event(tool: Int, action: Int, x: Float, y: Float, p: Float, t: Long): MotionEvent {
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x; this.y = y; pressure = p; size = 1f
        })
        val ev = MotionEvent.obtain(t, t, action, 1, intArrayOf(0), coords, 0, 1f, 1f, 0, 0,
            android.view.InputDevice.SOURCE_STYLUS, 0)
        // toolType 没有公开 setter；改 shadow 里那份 native 事件的指针属性
        val ptr = MotionEvent::class.java.getDeclaredField("mNativePtr")
            .apply { isAccessible = true }.getLong(ev)
        val sm = shadowOf(ev).javaClass
        val native = sm.getDeclaredMethod("getNativeMotionEvent", Long::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(null, ptr)
        @Suppress("UNCHECKED_CAST")
        val props = native.javaClass.getMethod("getPointerProperties")
            .apply { isAccessible = true }.invoke(native) as java.util.ArrayList<MotionEvent.PointerProperties>
        props[0].toolType = tool
        return ev
    }

    private fun stylus(action: Int, x: Float, y: Float, p: Float, t: Long) =
        event(MotionEvent.TOOL_TYPE_STYLUS, action, x, y, p, t)

    private fun finger(action: Int, x: Float, y: Float, t: Long) =
        event(MotionEvent.TOOL_TYPE_FINGER, action, x, y, 1f, t)

    private fun stroke(v: InkView, x0: Float, y0: Float, x1: Float, y1: Float, p: Float, t0: Long) {
        v.dispatchTouchEvent(stylus(MotionEvent.ACTION_DOWN, x0, y0, p, t0))
        v.dispatchTouchEvent(stylus(MotionEvent.ACTION_MOVE, (x0 + x1) / 2, (y0 + y1) / 2, p, t0 + 8))
        v.dispatchTouchEvent(stylus(MotionEvent.ACTION_UP, x1, y1, p, t0 + 16))
    }

    @Test
    fun stylusOnlyRejectsFinger() {
        val v = ink()
        v.stylusOnly = true
        v.dispatchTouchEvent(finger(MotionEvent.ACTION_DOWN, 100f, 100f, 1))
        v.dispatchTouchEvent(finger(MotionEvent.ACTION_MOVE, 200f, 200f, 9))
        v.dispatchTouchEvent(finger(MotionEvent.ACTION_UP, 200f, 200f, 17))
        assertFalse(v.hasInk())
        assertNull(v.export().second)
    }

    @Test
    fun palmIsDroppedWhilePenIsDown() {
        val v = ink()
        v.stylusOnly = false
        v.dispatchTouchEvent(stylus(MotionEvent.ACTION_DOWN, 50f, 50f, 1f, 1))
        v.dispatchTouchEvent(stylus(MotionEvent.ACTION_MOVE, 100f, 50f, 1f, 9))
        // 掌根压上来：坐标远在笔迹之外，不能进笔迹
        v.dispatchTouchEvent(finger(MotionEvent.ACTION_MOVE, 500f, 350f, 17))
        v.dispatchTouchEvent(stylus(MotionEvent.ACTION_UP, 120f, 50f, 1f, 25))
        val bounds = v.export().second
        assertNotNull(bounds)
        assertTrue("手掌坐标混进了笔迹: $bounds", bounds!!.right < 200f && bounds.bottom < 200f)
    }

    @Test
    fun exportIsWhiteWithBlackInkRegardlessOfTheme() {
        val v = ink()
        stroke(v, 100f, 100f, 300f, 200f, 2f, 1)
        val (bmp, bounds) = v.export()
        assertNotNull(bounds)
        assertEquals(Color.WHITE, bmp.getPixel(0, 0))
        assertEquals(Color.WHITE, bmp.getPixel(bmp.width - 1, bmp.height - 1))
        var black = 0
        for (y in 0 until bmp.height step 4) for (x in 0 until bmp.width step 4) {
            if (bmp.getPixel(x, y) == Color.BLACK) black++
        }
        assertTrue("导出图里没有黑墨", black > 20)
    }

    @Test
    fun clearEmptiesInkAndBounds() {
        val v = ink()
        stroke(v, 100f, 100f, 300f, 200f, 2f, 1)
        assertTrue(v.hasInk())
        v.clear()
        assertFalse(v.hasInk())
        assertNull(v.export().second)
    }

    @Test
    fun immersiveHidesSystemBars() {
        Store.saveSettings(Settings())
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        @Suppress("DEPRECATION")
        val flags = a.window.decorView.systemUiVisibility
        assertTrue(flags and View.SYSTEM_UI_FLAG_FULLSCREEN != 0)
        assertTrue(flags and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION != 0)
        assertTrue(flags and View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY != 0)
    }

    // ---------------- 提问链路 ----------------

    private fun server(status: Int, answer: String): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/v1/chat/completions") { ex ->
                val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                val content = if (body.contains("image_url")) "明日宜出行否？" else answer
                val resp = if (status == 200) {
                    """{"choices":[{"message":{"content":"$content"}}]}"""
                } else {
                    """{"error":{"message":"bad key"}}"""
                }
                val bytes = resp.toByteArray()
                ex.sendResponseHeaders(status, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            start()
        }

    private fun field(a: Any, name: String): Any? =
        a.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(a)

    private fun findText(v: View, text: String): TextView? {
        if (v is TextView && v.text.toString() == text) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findText(v.getChildAt(i), text)?.let { return it }
        return null
    }

    private fun findView(v: View, cls: Class<*>): View? {
        if (cls.isInstance(v)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findView(v.getChildAt(i), cls)?.let { return it }
        return null
    }

    private fun waitUntil(timeoutMs: Long = 15000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (cond()) return
            Thread.sleep(50)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("等待超时", cond())
    }

    private fun mainWithInk(port: Int): MainActivity {
        Store.saveSettings(Settings(
            baseUrl = "http://127.0.0.1:$port/v1", apiKey = "test-key", unifiedModelName = "m"
        ))
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val v = findView(a.window.decorView, InkView::class.java) as InkView
        stroke(v, 150f, 150f, 450f, 250f, 2f, 1)
        return a
    }

    @Test
    fun askWritesAnswerAndHistory() {
        val srv = server(200, "风会告诉你方向。")
        try {
            val a = mainWithInk(srv.address.port)
            findText(a.window.decorView, "问书")!!.performClick()
            waitUntil { Store.history().isNotEmpty() }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("风会告诉你方向。", (field(a, "answerText") as TextView).text.toString())
            assertEquals("明日宜出行否？", (field(a, "questionText") as TextView).text.toString())
            assertEquals(View.VISIBLE, (field(a, "answerScroll") as View).visibility)
            val e = Store.history().first()
            assertEquals("明日宜出行否？", e.question)
            assertEquals("风会告诉你方向。", e.answer)
            assertNotNull("历史应存手写缩略图", e.inkPath)
        } finally {
            srv.stop(0)
        }
    }

    @Test
    fun badKeyShowsGuidanceAndSettingsButton() {
        val srv = server(401, "")
        try {
            val a = mainWithInk(srv.address.port)
            findText(a.window.decorView, "问书")!!.performClick()
            waitUntil { (field(a, "errorTitle") as TextView).text.isNotEmpty() }
            assertEquals("钥匙不对", (field(a, "errorTitle") as TextView).text.toString())
            assertEquals(View.VISIBLE, (field(a, "errorSettings") as View).visibility)
            assertEquals(View.GONE, (field(a, "errorRetry") as View).visibility)
            assertTrue(Store.history().isEmpty())
        } finally {
            srv.stop(0)
        }
    }
}
