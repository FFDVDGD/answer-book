package com.oracle.answerbook

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * 设置页。
 *
 * 没有「保存」按钮 —— 输入框失焦就写盘，返回即生效。
 * [loading] 用来挡住加载阶段被控件回调误触发的写盘：填值的过程会触发
 * OnCheckedChangeListener，那时其它输入框还是空的，一 persist 就会把设置清掉。
 */
class SettingsActivity : Activity() {

    private lateinit var baseUrl: EditText
    private lateinit var apiKey: EditText
    private lateinit var unifiedCheck: CheckBox
    private lateinit var unifiedModel: EditText
    private lateinit var visionModel: EditText
    private lateinit var answerModel: EditText
    private lateinit var timeoutField: EditText
    private lateinit var keyStatus: TextView
    private lateinit var fontPreview: TextView
    private lateinit var stylusOnlyCheck: CheckBox
    private lateinit var hardwareInkCheck: CheckBox
    private val fontButtons = ArrayList<Button>()
    private lateinit var predictionLabel: TextView
    private lateinit var themeButton: Button
    private lateinit var unifiedGroup: LinearLayout
    private lateinit var separateGroup: LinearLayout

    private val styledButtons = ArrayList<Button>()
    private val io = Executors.newSingleThreadExecutor()

    /** 正在往控件里填值，期间不要写盘 */
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        EinkRefresh.init()
        buildUi()
        loadValues()
        applyTheme()
        window.decorView.postDelayed({ EinkRefresh.settle(window.decorView) }, 300)
    }

    override fun onPause() {
        persist()
        super.onPause()
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    // =====================================================================
    //  构建界面
    // =====================================================================

    private fun buildUi() {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(20), dp(28), dp(28))
        }

        column.addView(header("接口"))

        column.addView(fieldLabel("API 地址（OpenAI 兼容）"))
        baseUrl = input("https://api.openai.com/v1")
        column.addView(baseUrl)
        column.addView(hintText("填到 /v1 就行，也可以填完整的 /chat/completions"))

        column.addView(fieldLabel("API Key"))
        apiKey = input("sk-...").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        column.addView(apiKey)
        keyStatus = TextView(this).apply { textSize = 13f }
        column.addView(keyStatus)

        column.addView(
            secondaryButton("测试连接") { testConnection() },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        )

        column.addView(header("模型"))

        unifiedCheck = CheckBox(this).apply {
            text = "转写和回答用同一个模型（必须支持图片输入）"
            textSize = 17f
            setOnCheckedChangeListener { _, checked ->
                if (loading) return@setOnCheckedChangeListener
                unifiedGroup.visibility = if (checked) View.VISIBLE else View.GONE
                separateGroup.visibility = if (checked) View.GONE else View.VISIBLE
                persist()
            }
        }
        column.addView(unifiedCheck)

        unifiedGroup = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        unifiedGroup.addView(fieldLabel("模型名"))
        unifiedModel = input("gpt-4o")
        unifiedGroup.addView(unifiedModel)
        column.addView(unifiedGroup)

        separateGroup = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        separateGroup.addView(fieldLabel("转写模型（看图的）"))
        visionModel = input("gpt-4o")
        separateGroup.addView(visionModel)
        separateGroup.addView(fieldLabel("回答模型（写箴言的）"))
        answerModel = input("gpt-4o-mini")
        separateGroup.addView(answerModel)
        column.addView(separateGroup)

        column.addView(fieldLabel("常用预设"))
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in PRESETS) {
            presetRow.addView(secondaryButton(p.label) { applyPreset(p) })
        }
        column.addView(presetRow)
        column.addView(hintText("点一下就把地址和模型名一起填好，然后自己补 API Key。"))

        column.addView(header("外观与手感"))

        column.addView(fieldLabel("答案字体"))
        val fontRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val fontRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, f) in FontChoice.values().withIndex()) {
            val b = secondaryButton(f.label) {
                persist()
                val s = Store.settings
                s.font = f
                Store.saveSettings(s)
                updateFontButtons()
                Toast.makeText(this, "答案字体：${f.label}", Toast.LENGTH_SHORT).show()
            }
            fontButtons.add(b)
            (if (i < 3) fontRow1 else fontRow2).addView(b)
        }
        column.addView(fontRow1)
        column.addView(fontRow2)
        column.addView(hintText("楷体是随包带的霞鹜文楷（开源）。这台设备自带的中文字体只有黑体和宋体，没有中文手写体。"))
        fontPreview = TextView(this).apply {
            textSize = 30f
            setPadding(0, dp(10), 0, 0)
        }
        column.addView(fontPreview)

        val stylusCheck = CheckBox(this).apply {
            text = "只认笔，忽略手指和手掌（掌拒）"
            textSize = 17f
            setOnCheckedChangeListener { _, checked ->
                if (loading) return@setOnCheckedChangeListener
                persist()
                val s = Store.settings
                s.stylusOnly = checked
                Store.saveSettings(s)
            }
        }
        column.addView(stylusCheck)
        column.addView(hintText("关掉之后手指也能写字（没带笔时用），代价是手托在屏幕上会留下墨迹。"))
        stylusOnlyCheck = stylusCheck

        val hardwareInkCheckBox = CheckBox(this).apply {
            text = "手写笔直通（华为墨屏低延时通道）"
            textSize = 17f
            setOnCheckedChangeListener { _, checked ->
                if (loading) return@setOnCheckedChangeListener
                persist()
                val s = Store.settings
                s.hardwareInk = checked
                Store.saveSettings(s)
            }
        }
        column.addView(hardwareInkCheckBox)
        column.addView(
            hintText("MatePad Paper HMW-W09 在只认笔时使用原生直写：浅色黑墨，深色白墨。允许手指输入或关闭直写时使用普通画布。")
        )
        hardwareInkCheck = hardwareInkCheckBox

        themeButton = secondaryButton("") { toggleTheme() }
        column.addView(themeButton)

        predictionLabel = TextView(this).apply {
            textSize = 16f
            setPadding(0, dp(16), 0, dp(4))
        }
        column.addView(predictionLabel)
        val predRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (v in PREDICTION_STEPS) {
            predRow.addView(secondaryButton(if (v == 0f) "关" else v.toString()) {
                val s = Store.settings
                s.prediction = v
                Store.saveSettings(s)
                updatePredictionLabel()
            })
        }
        column.addView(predRow)
        column.addView(hintText("笔尖预测：沿笔迹方向把笔尖往前推，补偿墨水屏的刷新延迟。实测 0.6 最舒服。"))

        column.addView(fieldLabel("请求超时（秒）"))
        timeoutField = input("90").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        column.addView(timeoutField)

        column.addView(header("诊断"))
        column.addView(secondaryButton("打开设备诊断页") {
            startActivity(
                Intent().setClassName(packageName, "com.oracle.probe.ProbeActivity")
            )
        })
        column.addView(hintText("手写或刷新出问题时，诊断页能看到底层墨屏 API 的原始状态。"))

        setContentView(ScrollView(this).apply { addView(column) })
    }

    private fun header(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 20f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(24), 0, dp(8))
    }

    private fun fieldLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        setPadding(0, dp(10), 0, dp(4))
    }

    private fun hintText(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setPadding(0, dp(4), 0, 0)
    }

    private fun input(hintText: String): EditText = EditText(this).apply {
        hint = hintText
        textSize = 16f
        setSingleLine()
    }

    private fun secondaryButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 16f
            isAllCaps = false
            setOnClickListener { onClick() }
        }.also { styledButtons.add(it) }

    // =====================================================================
    //  读写设置
    // =====================================================================

    private fun loadValues() {
        loading = true
        val s = Store.settings
        baseUrl.setText(s.baseUrl)
        apiKey.setText(s.apiKey)
        unifiedCheck.isChecked = s.unifiedModel
        unifiedModel.setText(s.unifiedModelName)
        visionModel.setText(s.visionModel)
        answerModel.setText(s.answerModel)
        timeoutField.setText(s.timeoutSeconds.toString())
        unifiedGroup.visibility = if (s.unifiedModel) View.VISIBLE else View.GONE
        separateGroup.visibility = if (s.unifiedModel) View.GONE else View.VISIBLE
        updatePredictionLabel()
        updateKeyStatus()
        updateFontButtons()
        stylusOnlyCheck.isChecked = s.stylusOnly
        hardwareInkCheck.isChecked = s.hardwareInk
        loading = false

        for (e in listOf(baseUrl, apiKey, unifiedModel, visionModel, answerModel, timeoutField)) {
            e.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) persist() }
        }
    }

    private fun updatePredictionLabel() {
        predictionLabel.text = "笔尖预测强度：${Store.settings.prediction}"
    }

    /**
     * 只显示 Key 的**长度**，不显示内容。
     *
     * 密码框里全是圆点，用户没法确认到底填进去没有；直接把明文显示在墨水屏上又太露。
     * 给个长度就够了 —— 能确认"写进去了"，又不会留在屏幕上。
     */
    private fun updateKeyStatus() {
        val n = apiKey.text.toString().trim().length
        keyStatus.text = if (n == 0) "还没填" else "已填入 $n 个字符"
        keyStatus.setTextColor(Theme.subtle(Store.settings.theme))
    }

    /** 当前字体那一个按钮点亮，其余压暗；下面的预览行用该字体渲染，方便直接比较 */
    private fun updateFontButtons() {
        val cur = Store.settings.font
        for (b in fontButtons) {
            b.alpha = if (b.text.toString() == cur.label) 1f else 0.5f
        }
        fontPreview.typeface = Fonts.of(this, cur)
        fontPreview.text = "答案之书 · ${cur.label}"
        fontPreview.setTextColor(Theme.ink(Store.settings.theme))
    }

    private fun persist() {
        if (loading) return
        val s = Store.settings
        s.baseUrl = baseUrl.text.toString().trim()
        s.apiKey = apiKey.text.toString().trim()
        s.unifiedModel = unifiedCheck.isChecked
        s.unifiedModelName = unifiedModel.text.toString().trim()
        s.visionModel = visionModel.text.toString().trim()
        s.answerModel = answerModel.text.toString().trim()
        s.timeoutSeconds = timeoutField.text.toString().toIntOrNull()?.coerceIn(10, 600) ?: 90
        Store.saveSettings(s)
        updateKeyStatus()
    }

    // =====================================================================
    //  动作
    // =====================================================================

    /** 一键填好地址 + 模型名。模型名在墨屏键盘上敲很容易打错，给几个能用的预设省事。 */
    private fun applyPreset(p: Preset) {
        baseUrl.setText(p.baseUrl)
        if (unifiedCheck.isChecked) {
            unifiedModel.setText(p.model)
        } else {
            visionModel.setText(p.model)
            answerModel.setText(p.model)
        }
        persist()
        Toast.makeText(this, "已套用 ${p.label}：${p.model}", Toast.LENGTH_SHORT).show()
    }

    private fun toggleTheme() {
        persist()
        val s = Store.settings
        s.theme = if (s.theme == AppTheme.DARK) AppTheme.LIGHT else AppTheme.DARK
        Store.saveSettings(s)
        applyTheme()
    }

    private fun testConnection() {
        persist()
        val s = Store.settings
        if (s.baseUrl.isBlank() || s.answerModelName.isBlank()) {
            Toast.makeText(this, "先填地址和模型名", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "正在测试…", Toast.LENGTH_SHORT).show()
        io.execute {
            val result = try {
                "连接正常，模型回了：${ApiClient.ping(s).take(60)}"
            } catch (t: Throwable) {
                t.message ?: t.javaClass.simpleName
            }
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle("测试结果")
                    .setMessage(result)
                    .setPositiveButton("知道了", null)
                    .show()
            }
        }
    }

    // =====================================================================
    //  主题
    // =====================================================================

    private fun applyTheme() {
        val t = Store.settings.theme
        Theme.applyTo(this, t)
        themeButton.text = if (t == AppTheme.DARK) "当前：深色（点击切浅色）" else "当前：浅色（点击切深色）"

        // 注意判断顺序：CheckBox 是 Button 的子类，Button 和 EditText 又都是 TextView 的子类
        fun walk(v: View) {
            when (v) {
                is CheckBox -> v.setTextColor(Theme.ink(t))
                is EditText -> {
                    v.setTextColor(Theme.ink(t))
                    v.setHintTextColor(Theme.subtle(t))
                }
                is Button -> {
                    v.setTextColor(Theme.ink(t))
                    v.background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(Theme.buttonBg(t))
                        setStroke(dp(1), Theme.buttonStroke(t))
                    }
                }
                is TextView -> v.setTextColor(Theme.ink(t))
                is ViewGroup -> for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(window.decorView)
        updateFontButtons()
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()

    private data class Preset(val label: String, val baseUrl: String, val model: String)

    private companion object {
        val PREDICTION_STEPS = listOf(0f, 0.4f, 0.6f, 0.9f, 1.2f)

        /**
         * 只列**确认支持图片输入**的 OpenAI 兼容端点 —— 转写手写必须看图。
         * 模型名以各家官方文档为准，写错会直接 400。
         */
        val PRESETS = listOf(
            Preset("DeepSeek", "https://api.deepseek.com/v1", "deepseek-flash"),
            Preset("OpenAI", "https://api.openai.com/v1", "gpt-4o")
        )
    }
}
