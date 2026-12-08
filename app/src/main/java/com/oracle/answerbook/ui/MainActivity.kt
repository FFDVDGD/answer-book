package com.oracle.answerbook.ui

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.oracle.answerbook.ApiClient
import com.oracle.answerbook.AskFlow
import com.oracle.answerbook.EinkRefresh
import com.oracle.answerbook.Messages
import com.oracle.answerbook.Store
import com.oracle.probe.R

/**
 * 主页：莎草纸上写下问题，书答一句箴言。
 *
 * 业务流程全在 [AskFlow]，这里只摆页面、切状态、管墨屏波形：
 * 落笔切 DU（快），抬手回 GC16（干净），状态落定再整页清残影。
 */
class MainActivity : BookActivity() {

    private enum class State { WRITE, WAIT, ANSWER, ERROR }

    private lateinit var ink: InkView
    private lateinit var inkWrap: FrameLayout
    private lateinit var hint: TextView
    private lateinit var shelf: ImageView
    private lateinit var waitPanel: LinearLayout
    private lateinit var waitText: TextView
    private lateinit var answerScroll: ScrollView
    private lateinit var questionText: TextView
    private lateinit var answerText: TextView
    private lateinit var errorPanel: LinearLayout
    private lateinit var errorTitle: TextView
    private lateinit var errorDetail: TextView
    private lateinit var errorRetry: TextView
    private lateinit var errorSettings: TextView
    private lateinit var writeRow: LinearLayout
    private lateinit var answerRow: LinearLayout
    private lateinit var askBtn: TextView
    private lateinit var banner: TextView

    private var state = State.WRITE
    private var asking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        show(State.WRITE)
    }

    override fun onResume() {
        super.onResume()
        ink.prediction = Store.settings.prediction
        ink.stylusOnly = Store.settings.stylusOnly
        banner.visibility = if (Store.settings.configured) View.GONE else View.VISIBLE
    }

    // ---------------- 页面 ----------------

    private fun buildUi() {
        val c = this
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        page.addView(col, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // 顶栏：叶饰夹着书名，右侧历史 / 设置
        val header = FrameLayout(c)
        val titleRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        titleRow.addView(leaf(c, false), LinearLayout.LayoutParams(Ui.dpi(c, 96f), Ui.dpi(c, 32f)))
        titleRow.addView(Ui.title(c, "答案之书").apply {
            setPadding(Ui.dpi(c, 14f), 0, Ui.dpi(c, 14f), 0)
        })
        titleRow.addView(leaf(c, true), LinearLayout.LayoutParams(Ui.dpi(c, 96f), Ui.dpi(c, 32f)))
        header.addView(titleRow, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        val nav = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        nav.addView(Ui.iconButton(c, R.drawable.ic_book, "历史") {
            startActivity(Intent(c, HistoryActivity::class.java))
        }, LinearLayout.LayoutParams(Ui.dpi(c, 42f), Ui.dpi(c, 42f)))
        nav.addView(Ui.iconButton(c, R.drawable.ic_gear, "设置") {
            startActivity(Intent(c, SettingsActivity::class.java))
        }, LinearLayout.LayoutParams(Ui.dpi(c, 42f), Ui.dpi(c, 42f)).apply {
            marginStart = Ui.dpi(c, 10f)
        })
        header.addView(nav, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL
        ))
        col.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        col.addView(Ui.divider(c))

        // 正文：一张大纸
        val body = FrameLayout(c)
        col.addView(body, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        body.addView(Ui.PanelView(c), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val content = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        body.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        shelf = ImageView(c).apply {
            setImageDrawable(Ui.art(c, R.drawable.woodcut_shelf))
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            alpha = 0.55f
        }

        inkWrap = FrameLayout(c)
        ink = InkView(c)
        ink.onPenStateChanged = { down ->
            EinkRefresh.setMode(root, if (down) EinkRefresh.modeFast else EinkRefresh.modeClean)
        }
        ink.onInkPresenceChanged = { has ->
            hint.visibility = if (has) View.GONE else View.VISIBLE
            askBtn.isEnabled = has
        }
        inkWrap.addView(ink, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        hint = Ui.label(c, "以笔写下问题，书将作答", 20f, Ui.inkSoft).apply {
            gravity = Gravity.CENTER
        }
        inkWrap.addView(hint, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        content.addView(inkWrap, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        content.addView(shelf, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // 等待：纸牌浮在笔迹上
        waitPanel = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(c, 2f)
                setColor(Ui.paperLight)
                setStroke(Ui.dpi(c, 1.2f), Ui.line)
            }
            setPadding(Ui.dpi(c, 34f), Ui.dpi(c, 24f), Ui.dpi(c, 34f), Ui.dpi(c, 24f))
        }
        waitPanel.addView(ImageView(c).apply {
            setImageDrawable(Ui.icon(c, R.drawable.ic_flask, 40f))
        }, LinearLayout.LayoutParams(Ui.dpi(c, 40f), Ui.dpi(c, 40f)))
        waitText = Ui.label(c, "正在辨认笔迹…", 18f).apply {
            setPadding(0, Ui.dpi(c, 12f), 0, 0)
        }
        waitPanel.addView(waitText)
        body.addView(waitPanel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))

        // 答案页
        answerScroll = ScrollView(c).apply { isFillViewport = true }
        val answerCol = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(Ui.dpi(c, 30f), Ui.dpi(c, 26f), Ui.dpi(c, 30f), Ui.dpi(c, 26f))
        }
        answerCol.addView(Ui.label(c, "你问", 14f, Ui.inkSoft).apply { gravity = Gravity.CENTER })
        questionText = Ui.label(c, "", 18f, Ui.inkSoft).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dpi(c, 6f), 0, Ui.dpi(c, 10f))
        }
        answerCol.addView(questionText)
        answerCol.addView(Ui.divider(c))
        answerText = Ui.label(c, "", 32f, Ui.ink, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dpi(c, 30f), 0, Ui.dpi(c, 30f))
        }
        answerCol.addView(answerText)
        answerCol.addView(Ui.divider(c))
        answerCol.addView(ImageView(c).apply {
            setImageDrawable(Ui.art(c, R.drawable.leaf_flourish))
            alpha = 0.85f
        }, LinearLayout.LayoutParams(Ui.dpi(c, 180f), Ui.dpi(c, 60f)).apply {
            topMargin = Ui.dpi(c, 18f)
        })
        answerScroll.addView(answerCol)
        body.addView(answerScroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // 出错页
        errorPanel = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(Ui.dpi(c, 30f), Ui.dpi(c, 20f), Ui.dpi(c, 30f), Ui.dpi(c, 20f))
        }
        errorTitle = Ui.label(c, "", 24f, Ui.ink, true).apply { gravity = Gravity.CENTER }
        errorPanel.addView(errorTitle)
        errorDetail = Ui.label(c, "", 16f, Ui.inkSoft).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dpi(c, 10f), 0, Ui.dpi(c, 20f))
        }
        errorPanel.addView(errorDetail)
        val errorRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        errorRetry = Ui.plaque(c, "再试一次", R.drawable.ic_flask) { ask() }
        errorSettings = Ui.plaque(c, "去设置", R.drawable.ic_gear) {
            startActivity(Intent(c, SettingsActivity::class.java))
        }
        errorRow.addView(errorRetry)
        errorRow.addView(errorSettings, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = Ui.dpi(c, 18f) })
        errorPanel.addView(errorRow)
        body.addView(errorPanel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        banner = Ui.label(c, "书还没有开光：先在设置里填写 API 地址与模型名", 14f, Ui.inkSoft).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dpi(c, 8f), 0, 0)
        }
        col.addView(banner)

        // 底栏按钮
        writeRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, Ui.dpi(c, 10f), 0, 0)
        }
        writeRow.addView(Ui.plaque(c, "重写", R.drawable.ic_broom) {
            ink.clear()
            show(State.WRITE)
        })
        askBtn = Ui.plaque(c, "问书", R.drawable.ic_flask) { ask() }
        askBtn.isEnabled = false
        writeRow.addView(askBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = Ui.dpi(c, 26f) })
        col.addView(writeRow)

        answerRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, Ui.dpi(c, 10f), 0, 0)
        }
        answerRow.addView(Ui.plaque(c, "再问一次", R.drawable.ic_quill) {
            ink.clear()
            show(State.WRITE)
        })
        answerRow.addView(Ui.plaque(c, "翻看历史", R.drawable.ic_book) {
            startActivity(Intent(c, HistoryActivity::class.java))
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = Ui.dpi(c, 26f) })
        col.addView(answerRow)
    }

    private fun leaf(c: android.content.Context, flip: Boolean): ImageView =
        ImageView(c).apply {
            setImageDrawable(Ui.art(c, if (flip) R.drawable.leaf_right else R.drawable.leaf_left))
            scaleType = ImageView.ScaleType.FIT_CENTER
            alpha = 0.9f
        }

    // ---------------- 状态 ----------------

    private fun show(s: State) {
        state = s
        val writing = s == State.WRITE || s == State.WAIT
        inkWrap.visibility = if (writing) View.VISIBLE else View.GONE
        shelf.visibility = if (writing) View.VISIBLE else View.GONE
        hint.visibility = if (s == State.WRITE && !ink.hasInk()) View.VISIBLE else View.GONE
        waitPanel.visibility = if (s == State.WAIT) View.VISIBLE else View.GONE
        answerScroll.visibility = if (s == State.ANSWER) View.VISIBLE else View.GONE
        errorPanel.visibility = if (s == State.ERROR) View.VISIBLE else View.GONE
        writeRow.visibility = if (s == State.WRITE || s == State.ERROR) View.VISIBLE else View.GONE
        answerRow.visibility = if (s == State.ANSWER) View.VISIBLE else View.GONE
        ink.isEnabled = s == State.WRITE
        settle()
    }

    private fun ask() {
        if (asking || !ink.hasInk()) return
        asking = true
        val (full, bounds) = ink.export()
        val settings = Store.settings
        waitText.text = "正在辨认笔迹…"
        show(State.WAIT)
        Thread {
            val result = try {
                val entry = AskFlow.run(settings, full, bounds) { phase ->
                    runOnUiThread {
                        waitText.text = when (phase) {
                            AskFlow.Phase.READING -> "正在辨认笔迹…"
                            AskFlow.Phase.THINKING -> "书正在沉思…"
                        }
                    }
                }
                Result.success(entry)
            } catch (t: Throwable) {
                Result.failure(t)
            }
            runOnUiThread {
                asking = false
                result.fold(
                    onSuccess = { entry ->
                        questionText.text = entry.question
                        answerText.text = entry.answer
                        show(State.ANSWER)
                    },
                    onFailure = { t ->
                        val (title, detail) = Messages.forError(t)
                        errorTitle.text = title
                        errorDetail.text = detail
                        // 配置类错误（没配、钥匙错、路错）重试无意义，直接引去设置
                        val goSettings = t is ApiClient.ApiError.NotConfigured ||
                            (t is ApiClient.ApiError.Http && t.code in intArrayOf(401, 403, 404))
                        errorRetry.visibility = if (goSettings) View.GONE else View.VISIBLE
                        errorSettings.visibility = if (goSettings) View.VISIBLE else View.GONE
                        show(State.ERROR)
                    }
                )
            }
        }.start()
    }
}
