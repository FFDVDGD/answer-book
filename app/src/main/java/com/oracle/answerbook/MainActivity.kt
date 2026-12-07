package com.oracle.answerbook

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * 主页面：写字 → 提问 → 显现答案。
 *
 * 单页设计 —— 没有多余的导航层级，打开就是一张白纸。
 * 历史、设置都收在顶栏里，需要时才进。
 */
class MainActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var inkCanvas: HwInkSurface
    private lateinit var revealOverlay: FrameLayout
    private lateinit var revealView: RevealView
    private lateinit var questionLabel: TextView
    private lateinit var statusView: TextView
    private lateinit var askButton: Button
    private lateinit var undoButton: Button
    private lateinit var clearButton: Button

    /** 按钮的可用状态。每写一笔都去改按钮，就是每笔多一次局部刷新。 */
    private var lastEmpty: Boolean? = null
    private var lastBusy = false

    private val io = Executors.newSingleThreadExecutor()

    /** 接管笔迹和等待模型期间暂停书写。 */
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        EinkRefresh.init()
        android.util.Log.i(
            "AnswerBook",
            "onCreate einkAvailable=${EinkRefresh.available}" +
                " modeFast=${EinkRefresh.modeFast} modeClean=${EinkRefresh.modeClean}" +
                " modeForce=${EinkRefresh.modeForce}"
        )
        // 只打长度，绝不打 Key 本身
        android.util.Log.i(
            "AnswerBook",
            "settings baseUrl=${Store.settings.baseUrl}" +
                " unified=${Store.settings.unifiedModel}" +
                " model=${Store.settings.transcribeModel}" +
                " keyLen=${Store.settings.apiKey.length}" +
                " configured=${Store.settings.configured}"
        )
        buildUi()
        applyTheme()
        Theme.setKeepScreenOn(this, true)
    }

    override fun onResume() {
        super.onResume()
        // 从设置页回来可能换了主题
        applyTheme()
        inkCanvas.foreground(true)
    }

    override fun onPause() {
        inkCanvas.foreground(false)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        inkCanvas.focus(hasFocus)
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }


    // =====================================================================
    //  界面
    // =====================================================================

    private fun buildUi() {
        root = FrameLayout(this)

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // ---- 顶栏 ----
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        toolbar.addView(textButton("历史") { startActivity(Intent(this, HistoryActivity::class.java)) })
        toolbar.addView(textButton("设置") { startActivity(Intent(this, SettingsActivity::class.java)) })
        toolbar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        toolbar.addView(textButton("切换主题") { toggleTheme() })
        column.addView(toolbar)

        // ---- 写字区 ----
        inkCanvas = HwInkSurface(this).apply {
            onContentChanged = { refreshButtons() }
        }
        column.addView(
            inkCanvas,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        // ---- 底栏 ----
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(12))
        }
        undoButton = textButton("撤销") { inkCanvas.undo() }
        clearButton = textButton("清空") { confirmClear() }
        bottomBar.addView(undoButton)
        bottomBar.addView(clearButton)
        bottomBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        askButton = primaryButton("提 问") { onAsk() }
        bottomBar.addView(askButton)
        column.addView(bottomBar)

        root.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // ---- 答案覆盖层 ----
        revealOverlay = FrameLayout(this).apply { visibility = View.GONE }
        revealView = RevealView(this).apply {
            textSizeSp = 76f
        }
        questionLabel = TextView(this).apply {
            textSize = 20f
            setPadding(dp(32), dp(24), dp(32), 0)
        }
        revealOverlay.addView(
            revealView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        revealOverlay.addView(
            questionLabel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )
        // 点一下：正在显现就立刻显完，已经显完就收起
        revealOverlay.setOnClickListener {
            if (revealView.isAnimating) revealView.completeNow() else hideReveal()
        }
        root.addView(
            revealOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // ---- 状态提示（等书页读、等答案凝成）----
        statusView = TextView(this).apply {
            textSize = 30f
            gravity = Gravity.CENTER
            visibility = View.GONE
            letterSpacing = 0.08f
            setPadding(dp(36), dp(18), dp(36), dp(18))
        }
        root.addView(
            statusView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        setContentView(root)

        refreshButtons()
    }

    private val styledButtons = ArrayList<Button>()

    private fun textButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 17f
            isAllCaps = false
            setOnClickListener { onClick() }
        }.also { styledButtons.add(it) }

    private fun primaryButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 20f
            isAllCaps = false
            setPadding(dp(40), dp(10), dp(40), dp(10))
            setOnClickListener { onClick() }
        }

    private fun applyTheme() {
        val t = Store.settings.theme
        Theme.applyTo(this, t)
        root.setBackgroundColor(Theme.paper(t))

        inkCanvas.inkColor = Theme.ink(t)
        inkCanvas.paperColor = Theme.paper(t)

        revealView.inkColor = Theme.ink(t)
        revealView.paperColor = Theme.paper(t)
        revealView.typeface = Fonts.of(this, Store.settings.font)
        inkCanvas.stylusOnly = Store.settings.stylusOnly
        inkCanvas.prediction = Store.settings.prediction
        inkCanvas.useHardwareInk(Store.settings.hardwareInk)
        revealOverlay.setBackgroundColor(Theme.paper(t))
        questionLabel.setTextColor(Theme.subtle(t))

        statusView.setTextColor(Theme.ink(t))
        statusView.setBackgroundColor(Theme.paper(t))
        statusView.typeface = Fonts.of(this, Store.settings.font)

        for (b in styledButtons) styleSecondary(b, t)
        stylePrimary(askButton, t)
    }

    private fun styleSecondary(b: Button, t: AppTheme) {
        b.setTextColor(Theme.ink(t))
        b.background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(Theme.buttonBg(t))
            setStroke(dp(1), Theme.buttonStroke(t))
        }
    }

    private fun stylePrimary(b: Button, t: AppTheme) {
        b.setTextColor(Theme.primaryText(t))
        b.background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(Theme.primaryBg(t))
        }
    }

    private fun toggleTheme() {
        val s = Store.settings
        s.theme = if (s.theme == AppTheme.DARK) AppTheme.LIGHT else AppTheme.DARK
        Store.saveSettings(s)
        applyTheme()
    }

    private fun refreshButtons() {
        val empty = inkCanvas.isEmpty()
        if (empty == lastEmpty && busy == lastBusy) return
        lastEmpty = empty
        lastBusy = busy
        undoButton.isEnabled = !empty && !busy
        clearButton.isEnabled = !empty && !busy
        askButton.isEnabled = !busy
    }

    // =====================================================================
    //  等待时的文字
    // =====================================================================

    /**
     * 等待时显示的句子。
     *
     * 刻意不写「正在识别」「正在请求」这类说明性文字 —— 一本魔法书不该暴露自己
     * 是怎么运作的，它只是在**读**和**想**。每段等两句话池，随机取一句，
     * 每次都不一样，看起来才像活的而不是进度条。
     */
    private val readingLines = listOf(
        "墨迹渗入纸页…",
        "纸页正读着你的字…",
        "笔迹正在沉淀…"
    )

    private val thinkingLines = listOf(
        "答案在纸页深处凝成…",
        "书页间的文字正在苏醒…",
        "墨色正在聚拢…"
    )

    private fun pick(lines: List<String>): String = lines.random()

    // =====================================================================
    //  提问
    // =====================================================================

    private fun onAsk() {
        if (busy) return
        if (inkCanvas.isEmpty()) {
            toast("纸页还是空的")
            return
        }
        val settings = Store.settings
        if (!settings.configured) {
            AlertDialog.Builder(this)
                .setTitle("还没配置模型")
                .setMessage("需要先填 API 地址和模型名才能提问。现在去设置吗？")
                .setPositiveButton("去设置") { _, _ ->
                    startActivity(Intent(this, SettingsActivity::class.java))
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }

        setBusy(true)
        inkCanvas.takeOver { success ->
            if (!success) setBusy(false) else askFromAppInk(settings.copy())
        }
    }

    private fun askFromAppInk(settings: Settings) {
        val full = inkCanvas.exportBitmap(1f, 0)
        val askBitmap = full?.let(::buildAskBitmap)
        if (full == null || askBitmap == null) {
            setBusy(false)
            toast("字迹太淡了，看不清")
            return
        }

        setStatus(pick(readingLines))

        io.execute {
            try {
                val question = ApiClient.transcribe(settings, askBitmap)
                if (question.isBlank()) throw ApiClient.ApiError.Empty()
                runOnUiThread { setStatus(pick(thinkingLines)) }

                val answer = ApiClient.ask(settings, question)

                // 历史里存一张缩略图就够了，原图太占空间
                val thumb = scaleToLongEdge(full, 900)
                Store.addHistory(question, answer, thumb)

                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    setStatus(null)
                    showReveal(question, answer)
                    setBusy(false)
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    setBusy(false)
                    setStatus(null)
                    val msg = t.message ?: t.javaClass.simpleName
                    val hint = when {
                        t is ApiClient.ApiError.Http && t.code == 401 ->
                            "\n\n提示：401 是密钥不对。去设置页确认 API Key 填完整了。"
                        t is ApiClient.ApiError.Http && t.code == 404 ->
                            "\n\n提示：404 一般是地址或模型名不对。去设置页用「常用预设」一键填好。"
                        t is ApiClient.ApiError.Http && t.code == 400 ->
                            "\n\n提示：400 多半是模型名写错，或者这个模型不支持图片输入。" +
                                "转写手写必须要能看图的模型。"
                        t is ApiClient.ApiError.Network ->
                            "\n\n提示：平板需要能上外网。如果是自建服务，确认地址从平板能访问到。"
                        else -> ""
                    }
                    AlertDialog.Builder(this)
                        .setTitle("没能得到回答")
                        .setMessage(msg + hint)
                        .setPositiveButton("知道了", null)
                        .show()
                }
            }
        }
    }

    /**
     * 送给模型的手写图。
     *
     * 先按内容裁掉大片空白（模型对居中的小字迹识别率会下降），再把长边缩到 1280 以内
     * —— 太大徒增 token 和耗时，太小笔画会糊。始终导出成白底黑字，深色主题也一样，
     * 模型对白底黑字的手写最稳。
     */
    private fun buildAskBitmap(full: Bitmap): Bitmap? {
        val b = inkCanvas.contentBounds() ?: return null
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

    // =====================================================================
    //  答案显现
    // =====================================================================

    private fun showReveal(question: String, answer: String) {
        questionLabel.text = question
        revealOverlay.visibility = View.VISIBLE
        revealView.colophonLines = todaySealLines()
        // 显现要灰阶，必须停在 GC16 系模式上
        EinkRefresh.setMode(revealView, EinkRefresh.modeClean)
        revealView.reveal(answer)
        // 覆盖层刚出现时整屏都变了，让它干净刷一次再开始逐字显现
        root.postDelayed({ EinkRefresh.clearGhosting(root) }, 120)
    }

    /** 落款印面：按传统排成 2×2，上行「9月」下行「26日」 */
    private fun todaySealLines(): List<String> =
        RevealView.dateSealLines(System.currentTimeMillis())

    private fun hideReveal() {
        revealOverlay.visibility = View.GONE
        // 一页一问：收起答案就翻到新的一页，不用手动清空
        inkCanvas.clear()
        refreshButtons()
        EinkRefresh.clearGhosting(root)
        inkCanvas.allowWriting(true)
    }

    // =====================================================================
    //  杂项
    // =====================================================================

    private fun setBusy(b: Boolean) {
        busy = b
        inkCanvas.allowWriting(!b && revealOverlay.visibility != View.VISIBLE)
        refreshButtons()
    }

    private fun setStatus(text: String?) {
        if (text == null) {
            statusView.visibility = View.GONE
        } else {
            statusView.text = text
            statusView.visibility = View.VISIBLE
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setMessage("撕掉这一页？")
            .setPositiveButton("撕掉") { _, _ ->
                inkCanvas.clear()
                refreshButtons()
            }
            .setNegativeButton("留下", null)
            .show()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()

    override fun onBackPressed() {
        when {
            revealView.isAnimating -> revealView.completeNow()
            revealOverlay.visibility == View.VISIBLE -> hideReveal()
            else -> super.onBackPressed()
        }
    }
}
