package com.oracle.answerbook.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.oracle.probe.R

/**
 * 莎草纸美术风格的公共件：配色、字体、贴图、控件工厂。
 *
 * 视觉参照 Potion Craft：橄榄绿暗纹壁纸 + 编织纹边框 + 莎草纸页面 +
 * 铜版雕刻插画。墨水屏上这些颜色落成灰阶，所以纸面保持浅色、字保持深色，
 * 夜间主题把贴图反相、字色翻浅，黑底像素不动、少残影。
 */
object Ui {

    var dark = false

    // ---- 配色（昼 / 夜） ----
    val ink: Int get() = if (dark) 0xFFE9DCC0.toInt() else 0xFF3B2A1A.toInt()
    val inkSoft: Int get() = if (dark) 0xFFB9A887.toInt() else 0xFF77603C.toInt()
    val line: Int get() = if (dark) 0xFF9C855C.toInt() else 0xFF8A6A3F.toInt()
    val paper: Int get() = if (dark) 0xFF221B12.toInt() else 0xFFF0E3C2.toInt()
    val paperDeep: Int get() = if (dark) 0xFF332A1B.toInt() else 0xFFE3D0A6.toInt()
    val paperLight: Int get() = if (dark) 0xFF191409.toInt() else 0xFFFAF3DF.toInt()

    fun dp(c: Context, v: Float): Float = v * c.resources.displayMetrics.density
    fun dpi(c: Context, v: Float): Int = dp(c, v).toInt()

    private var typeface: Typeface? = null
    fun font(c: Context): Typeface =
        typeface ?: c.resources.getFont(R.font.lxgw_wenkai).also { typeface = it }

    // ---- 贴图 ----
    private val bitmaps = HashMap<Int, Bitmap>()
    fun bmp(c: Context, res: Int): Bitmap =
        bitmaps[res] ?: BitmapFactory.decodeResource(c.resources, res).also { bitmaps[res] = it }

    /** 夜间主题把贴图转成灰度再反相：莎草纸变成深色纸，雕刻线变成浅线，不带色偏 */
    private val negative = ColorMatrixColorFilter(
        ColorMatrix(floatArrayOf(
            -0.299f, -0.587f, -0.114f, 0f, 255f,
            -0.299f, -0.587f, -0.114f, 0f, 255f,
            -0.299f, -0.587f, -0.114f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f
        ))
    )

    fun assetPaint(): Paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        if (dark) colorFilter = negative
    }

    private fun tile(c: Context, res: Int, displayDp: Float): BitmapShader =
        BitmapShader(bmp(c, res), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            val k = dp(c, displayDp) / bmp(c, res).width
            setLocalMatrix(android.graphics.Matrix().apply { setScale(k, k) })
        }

    fun icon(c: Context, res: Int, sizeDp: Float): BitmapDrawable =
        BitmapDrawable(c.resources, bmp(c, res)).apply {
            setBounds(0, 0, dpi(c, sizeDp), dpi(c, sizeDp))
            paint.isFilterBitmap = true
            if (dark) paint.colorFilter = negative
        }

    /** 整幅插画（不缩放到固定尺寸），夜间反相 */
    fun art(c: Context, res: Int): BitmapDrawable =
        BitmapDrawable(c.resources, bmp(c, res)).apply {
            paint.isFilterBitmap = true
            if (dark) paint.colorFilter = negative
        }

    // ---- 背景与边框 ----

    /** 整屏底：壁纸 + 编织边框 + 莎草纸页面。内容区留 [pageInset] 的边。 */
    class FrameView(c: Context) : View(c) {
        private val wall = Paint()
        private val page = Paint()
        private val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val band = assetPaint()
        private val stud = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val t = dp(context, 13f)
            val m = dp(context, 16f)   // 边框外留一圈壁纸，像参考图那样
            val inset = m + t
            wall.shader = tile(context, R.drawable.damask, 150f)
            if (dark) wall.colorFilter = negative
            canvas.drawRect(0f, 0f, w, h, wall)
            page.shader = tile(context, R.drawable.parchment, 340f)
            if (dark) page.colorFilter = negative
            canvas.drawRect(inset, inset, w - inset, h - inset, page)

            // 编织带：上下横铺，左右旋转 90° 竖铺
            val b = bmp(context, R.drawable.braid)
            val len = h - 2 * inset
            canvas.drawBitmap(b, null, RectF(0f, m, w, m + t), band)
            canvas.drawBitmap(b, null, RectF(0f, h - m - t, w, h - m), band)
            canvas.save()
            canvas.translate(m, inset + len)
            canvas.rotate(-90f)
            canvas.drawBitmap(b, null, RectF(0f, 0f, len, t), band)
            canvas.restore()
            canvas.save()
            canvas.translate(w - m - t, inset + len)
            canvas.rotate(-90f)
            canvas.drawBitmap(b, null, RectF(0f, 0f, len, t), band)
            canvas.restore()

            // 四角接头钉一枚菱形铜钉
            stud.color = line
            for (cx in floatArrayOf(m + t / 2, w - m - t / 2)) {
                for (cy in floatArrayOf(m + t / 2, h - m - t / 2)) {
                    canvas.save()
                    canvas.translate(cx, cy)
                    canvas.rotate(45f)
                    val s = t * 0.34f
                    canvas.drawRect(-s, -s, s, s, stud)
                    canvas.restore()
                }
            }

            // 页面内缘两道细线，像手抄本的版框
            rule.color = line
            rule.alpha = 150
            rule.strokeWidth = dp(context, 1f)
            val i1 = inset + dp(context, 5f)
            canvas.drawRect(i1, i1, w - i1, h - i1, rule)
            rule.alpha = 90
            val i2 = inset + dp(context, 8f)
            canvas.drawRect(i2, i2, w - i2, h - i2, rule)
        }
    }

    /** 页面里的 inset 面板：稍亮的纸 + 双细线 + 四角菱钉 */
    class PanelView(c: Context) : View(c) {
        private val fill = Paint()
        private val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val stud = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            fill.color = paperLight
            fill.alpha = if (dark) 255 else 120
            canvas.drawRect(0f, 0f, w, h, fill)
            rule.color = line
            rule.strokeWidth = dp(context, 1.2f)
            canvas.drawRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, rule)
            rule.alpha = 110
            val i = dp(context, 4f)
            canvas.drawRect(i, i, w - i, h - i, rule)
            rule.alpha = 255
            stud.color = line
            val s = dp(context, 3f)
            for (cx in floatArrayOf(0f, w)) for (cy in floatArrayOf(0f, h)) {
                canvas.save()
                canvas.translate(cx, cy)
                canvas.rotate(45f)
                canvas.drawRect(-s, -s, s, s, stud)
                canvas.restore()
            }
        }
    }

    /** 分隔饰线：──◆──◆──◆── */
    class DividerView(c: Context) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val y = height / 2f
            val cx = width / 2f
            p.color = line
            p.strokeWidth = dp(context, 1f)
            val gap = dp(context, 26f)
            canvas.drawLine(dp(context, 8f), y, cx - gap, y, p)
            canvas.drawLine(cx + gap, y, width - dp(context, 8f), y, p)
            for (x in floatArrayOf(cx - gap, cx, cx + gap)) {
                canvas.save()
                canvas.translate(x, y)
                canvas.rotate(45f)
                val s = if (x == cx) dp(context, 4f) else dp(context, 2.6f)
                p.style = Paint.Style.FILL
                canvas.drawRect(-s, -s, s, s, p)
                p.style = Paint.Style.STROKE
                canvas.restore()
            }
        }
    }

    /** 书脊阴影：两页之间的竖直渐变 */
    class SpineView(c: Context) : View(c) {
        private val p = Paint()
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            p.shader = android.graphics.LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(0x00000000, (if (dark) 0x88000000 else 0x55584020).toInt(), 0x00000000),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, height.toFloat(), p)
        }
    }

    // ---- 控件工厂 ----

    private fun plaqueBg(c: Context, pressed: Boolean): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(c, 2f)
            setColor(if (pressed) paperDeep else paperLight)
            setStroke(dpi(c, 1.2f), line)
        }

    private fun plaqueStates(c: Context): StateListDrawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), plaqueBg(c, true))
        addState(intArrayOf(-android.R.attr.state_enabled), plaqueBg(c, false).apply { alpha = 110 })
        addState(intArrayOf(), plaqueBg(c, false))
    }

    /** 纸牌按钮：图标 + 文字，按压变深 */
    fun plaque(c: Context, text: String, iconRes: Int?, onClick: () -> Unit): TextView =
        TextView(c).apply {
            this.text = text
            typeface = font(c)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(ink)
            gravity = Gravity.CENTER
            background = plaqueStates(c)
            setPadding(dpi(c, 16f), dpi(c, 9f), dpi(c, 16f), dpi(c, 9f))
            if (iconRes != null) {
                setCompoundDrawables(icon(c, iconRes, 22f), null, null, null)
                compoundDrawablePadding = dpi(c, 8f)
            }
            setOnClickListener { onClick() }
        }

    /** 方形图标按钮（顶栏的历史 / 设置） */
    fun iconButton(c: Context, res: Int, desc: String, onClick: () -> Unit): ImageView =
        ImageView(c).apply {
            setImageDrawable(icon(c, res, 24f))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = plaqueStates(c)
            contentDescription = desc
            setPadding(dpi(c, 8f), dpi(c, 8f), dpi(c, 8f), dpi(c, 8f))
            setOnClickListener { onClick() }
        }

    fun label(c: Context, text: String, sizeSp: Float, color: Int = ink, bold: Boolean = false): TextView =
        TextView(c).apply {
            this.text = text
            typeface = font(c)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(color)
            if (bold) paint.isFakeBoldText = true
        }

    fun title(c: Context, text: String): TextView = label(c, text, 26f, ink, true).apply {
        gravity = Gravity.CENTER
    }

    fun divider(c: Context): DividerView = DividerView(c).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpi(c, 16f))
    }

    /** 输入框：凹进纸面的浅色槽 */
    fun field(c: Context, hint: String, value: String, password: Boolean = false, numeric: Boolean = false): EditText =
        EditText(c).apply {
            this.hint = hint
            setText(value)
            typeface = font(c)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ink)
            setHintTextColor(inkSoft)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(c, 2f)
                setColor(paperLight)
                setStroke(dpi(c, 1f), line)
            }
            setPadding(dpi(c, 10f), dpi(c, 8f), dpi(c, 10f), dpi(c, 8f))
            setSingleLine(true)
            if (password) transformationMethod = PasswordTransformationMethod.getInstance()
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
        }

    /** 勾选格：纸面小方格 + 手勾 */
    private class CheckSquare(c: Context, var checked: Boolean) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tick = Path()
        override fun onDraw(canvas: Canvas) {
            val s = width.toFloat()
            p.style = Paint.Style.FILL
            p.color = paperLight
            canvas.drawRect(0f, 0f, s, s, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = dp(context, 1.4f)
            p.color = line
            canvas.drawRect(1f, 1f, s - 1f, s - 1f, p)
            if (checked) {
                p.color = ink
                p.strokeWidth = dp(context, 2.2f)
                tick.reset()
                tick.moveTo(s * 0.22f, s * 0.52f)
                tick.lineTo(s * 0.42f, s * 0.74f)
                tick.lineTo(s * 0.8f, s * 0.26f)
                canvas.drawPath(tick, p)
            }
        }
    }

    fun checkRow(c: Context, text: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val box = CheckSquare(c, checked)
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dpi(c, 6f), 0, dpi(c, 6f))
            addView(box, LinearLayout.LayoutParams(dpi(c, 22f), dpi(c, 22f)))
            addView(label(c, text, 16f).apply {
                setPadding(dpi(c, 10f), 0, 0, 0)
            })
            setOnClickListener {
                box.checked = !box.checked
                box.invalidate()
                onChange(box.checked)
            }
        }
        return row
    }

    /** 滑杆：细线 + 菱形滑钮，像地图上的刻度尺 */
    private class Slider(c: Context, var value: Float, val min: Float, val max: Float, val onChange: (Float) -> Unit) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val y = height / 2f
            val pad = dp(context, 10f)
            p.color = line
            p.strokeWidth = dp(context, 1.6f)
            canvas.drawLine(pad, y, width - pad, y, p)
            val k = (value - min) / (max - min)
            val x = pad + k * (width - 2 * pad)
            canvas.save()
            canvas.translate(x, y)
            canvas.rotate(45f)
            val s = dp(context, 7f)
            p.style = Paint.Style.FILL
            p.color = paperLight
            canvas.drawRect(-s, -s, s, s, p)
            p.style = Paint.Style.STROKE
            p.color = line
            canvas.drawRect(-s, -s, s, s, p)
            canvas.restore()
        }

        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE -> {
                    val pad = dp(context, 10f)
                    val k = ((e.x - pad) / (width - 2 * pad)).coerceIn(0f, 1f)
                    value = min + k * (max - min)
                    invalidate()
                    onChange(value)
                    return true
                }
            }
            return super.onTouchEvent(e)
        }
    }

    fun sliderRow(c: Context, text: String, value: Float, min: Float, max: Float, fmt: (Float) -> String, onChange: (Float) -> Unit): LinearLayout {
        val readout = label(c, fmt(value), 15f, inkSoft)
        return LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dpi(c, 6f), 0, dpi(c, 6f))
            addView(label(c, text, 16f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(Slider(c, value, min, max) { v ->
                readout.text = fmt(v)
                onChange(v)
            }, LinearLayout.LayoutParams(0, dpi(c, 32f), 1.4f))
            addView(readout, LinearLayout.LayoutParams(dpi(c, 52f), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.END
            })
        }
    }

    /** 一行「标签 + 输入框」 */
    fun fieldRow(c: Context, text: String, edit: EditText): LinearLayout =
        LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dpi(c, 5f), 0, dpi(c, 5f))
            addView(label(c, text, 16f), LinearLayout.LayoutParams(dpi(c, 96f), LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(edit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

    fun section(c: Context, text: String): LinearLayout =
        LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dpi(c, 14f), 0, 0)
            addView(label(c, text, 18f, ink, true))
            addView(divider(c))
        }
}
