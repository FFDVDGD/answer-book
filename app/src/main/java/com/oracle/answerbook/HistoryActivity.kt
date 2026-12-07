package com.oracle.answerbook

import android.app.Activity
import android.app.AlertDialog
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 历史页。
 *
 * 每条记录都能**离线重放**渐显动画 —— 答案文本存在本地，不依赖网络，
 * 也没有"再问一次"的不确定性。重放时顺便把手写原图也显示出来。
 */
class HistoryActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var listColumn: LinearLayout
    private lateinit var emptyLabel: TextView

    private lateinit var replayOverlay: FrameLayout
    private lateinit var replayInk: ImageView
    private lateinit var replayQuestion: TextView
    private lateinit var replayView: RevealView

    private val styledButtons = ArrayList<Button>()
    private val dateFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        EinkRefresh.init()
        buildUi()
        applyTheme()
        reload()
        root.postDelayed({ EinkRefresh.settle(root) }, 300)
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    // =====================================================================

    private fun buildUi() {
        root = FrameLayout(this)

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        toolbar.addView(secondaryButton("返回") { finish() })
        toolbar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        toolbar.addView(secondaryButton("清空全部") { confirmClearAll() })
        column.addView(toolbar)

        listColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(24))
        }
        emptyLabel = TextView(this).apply {
            text = "这本书还没有被翻过。"
            textSize = 20f
            setPadding(dp(24), dp(48), dp(24), 0)
        }
        val listWrap = FrameLayout(this)
        listWrap.addView(
            ScrollView(this).apply { addView(listColumn) },
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        listWrap.addView(
            emptyLabel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        column.addView(
            listWrap,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        root.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // ---- 重放覆盖层 ----
        replayOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            setOnClickListener { onReplayTap() }
        }
        replayView = RevealView(this).apply { textSizeSp = 76f }
        replayInk = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        replayQuestion = TextView(this).apply {
            textSize = 20f
            setPadding(dp(32), dp(24), dp(32), 0)
        }
        replayOverlay.addView(
            replayInk,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(220), Gravity.TOP
            ).apply { topMargin = dp(72) }
        )
        replayOverlay.addView(
            replayView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        replayOverlay.addView(
            replayQuestion,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )
        root.addView(
            replayOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(root)
    }

    private fun secondaryButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 16f
            isAllCaps = false
            setOnClickListener { onClick() }
        }.also { styledButtons.add(it) }

    // =====================================================================

    private fun reload() {
        val entries = Store.history()
        listColumn.removeAllViews()
        emptyLabel.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE

        val t = Store.settings.theme
        for (e in entries) {
            listColumn.addView(rowFor(e, t))
        }
    }

    private fun rowFor(e: HistoryEntry, t: AppTheme): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Theme.buttonBg(t))
                setStroke(dp(1), Theme.buttonStroke(t))
            }
            setOnClickListener { replay(e) }
            setOnLongClickListener {
                AlertDialog.Builder(this@HistoryActivity)
                    .setMessage("删除这条记录？")
                    .setPositiveButton("删除") { _, _ ->
                        Store.deleteHistory(e.id)
                        reload()
                    }
                    .setNegativeButton("取消", null)
                    .show()
                true
            }
        }
        row.addView(TextView(this).apply {
            text = dateFmt.format(Date(e.createdAt))
            textSize = 13f
            setTextColor(Theme.subtle(t))
        })
        if (e.question.isNotBlank()) {
            row.addView(TextView(this).apply {
                text = e.question.replace('\n', ' ')
                textSize = 15f
                setTextColor(Theme.subtle(t))
                setPadding(0, dp(4), 0, 0)
                maxLines = 2
            })
        }
        row.addView(TextView(this).apply {
            text = e.answer
            textSize = 26f
            typeface = Fonts.of(this@HistoryActivity, Store.settings.font)
            setTextColor(Theme.ink(t))
            setPadding(0, dp(6), 0, 0)
        })

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(12)
        row.layoutParams = lp
        return row
    }

    // =====================================================================

    private fun replay(e: HistoryEntry) {
        replayQuestion.text = e.question
        val f = Store.inkFile(e)
        if (f != null) {
            replayInk.visibility = View.VISIBLE
            replayInk.setImageURI(null)
            replayInk.setImageURI(android.net.Uri.fromFile(f))
        } else {
            replayInk.visibility = View.GONE
        }
        replayOverlay.visibility = View.VISIBLE
        // 落款盖的是**当时**的日期，不是今天的
        replayView.colophonLines = RevealView.dateSealLines(e.createdAt)
        EinkRefresh.setMode(root, EinkRefresh.modeClean)
        replayView.reveal(e.answer)
        root.postDelayed({ EinkRefresh.clearGhosting(root) }, 120)
    }

    private fun onReplayTap() {
        if (replayView.isAnimating) {
            replayView.completeNow()
        } else {
            replayOverlay.visibility = View.GONE
            EinkRefresh.clearGhosting(root)
        }
    }

    private fun confirmClearAll() {
        if (Store.history().isEmpty()) {
            Toast.makeText(this, "本来就是空的", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setMessage("清空全部历史？删掉就找不回来了。")
            .setPositiveButton("清空") { _, _ ->
                Store.clearHistory()
                reload()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // =====================================================================

    private fun applyTheme() {
        val t = Store.settings.theme
        Theme.applyTo(this, t)
        root.setBackgroundColor(Theme.paper(t))
        replayOverlay.setBackgroundColor(Theme.paper(t))
        replayQuestion.setTextColor(Theme.subtle(t))
        replayView.inkColor = Theme.ink(t)
        replayView.paperColor = Theme.paper(t)
        replayView.typeface = Fonts.of(this, Store.settings.font)
        emptyLabel.setTextColor(Theme.subtle(t))
        for (b in styledButtons) {
            b.setTextColor(Theme.ink(t))
            b.background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Theme.buttonBg(t))
                setStroke(dp(1), Theme.buttonStroke(t))
            }
        }
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()

    override fun onBackPressed() {
        if (replayView.isAnimating) replayView.completeNow()
        else if (replayOverlay.visibility == View.VISIBLE) onReplayTap()
        else super.onBackPressed()
    }
}
