package com.oracle.answerbook.ui

import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.oracle.answerbook.HistoryEntry
import com.oracle.answerbook.Store
import com.oracle.probe.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 历史：摊开的书，左页目录、右页正文，中间一道书脊阴影。
 * 擦除一页要点两次确认 —— 墨水屏上弹对话框又慢又留残影。
 */
class HistoryActivity : BookActivity() {

    private lateinit var listCol: LinearLayout
    private lateinit var rightScroll: ScrollView
    private lateinit var rightCol: LinearLayout
    private lateinit var emptyView: LinearLayout
    private lateinit var countText: TextView
    private lateinit var questionText: TextView
    private lateinit var answerText: TextView
    private lateinit var inkImage: ImageView
    private lateinit var inkCard: FrameLayout
    private lateinit var deleteBtn: TextView

    private var entries: List<HistoryEntry> = emptyList()
    private var selected: Long = -1
    private var confirmDelete = false

    private val dateFmt = SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.CHINA)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        reload()
    }

    private fun buildUi() {
        val c = this
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        page.addView(col, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val header = FrameLayout(c)
        val back = Ui.plaque(c, "返回", null) { finish() }
        header.addView(back, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.START or Gravity.CENTER_VERTICAL
        ))
        header.addView(Ui.title(c, "问答历史"), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        countText = Ui.label(c, "", 14f, Ui.inkSoft)
        header.addView(countText, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL
        ))
        col.addView(header)
        col.addView(Ui.divider(c))

        val spread = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(spread, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // 左页：目录
        val left = FrameLayout(c)
        left.addView(Ui.PanelView(c), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        val leftScroll = ScrollView(c)
        listCol = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dpi(c, 10f), Ui.dpi(c, 10f), Ui.dpi(c, 10f), Ui.dpi(c, 10f))
        }
        leftScroll.addView(listCol)
        left.addView(leftScroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        spread.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        spread.addView(Ui.SpineView(c), LinearLayout.LayoutParams(
            Ui.dpi(c, 18f), ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // 右页：正文
        val right = FrameLayout(c)
        right.addView(Ui.PanelView(c), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        rightScroll = ScrollView(c).apply { isFillViewport = true }
        rightCol = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(Ui.dpi(c, 26f), Ui.dpi(c, 22f), Ui.dpi(c, 26f), Ui.dpi(c, 22f))
        }
        rightCol.addView(Ui.label(c, "你问", 14f, Ui.inkSoft).apply { gravity = Gravity.CENTER })
        questionText = Ui.label(c, "", 17f, Ui.inkSoft).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dpi(c, 6f), 0, Ui.dpi(c, 8f))
        }
        rightCol.addView(questionText)
        rightCol.addView(Ui.divider(c))
        answerText = Ui.label(c, "", 26f, Ui.ink, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dpi(c, 22f), 0, Ui.dpi(c, 22f))
        }
        rightCol.addView(answerText)
        rightCol.addView(Ui.divider(c))
        inkCard = FrameLayout(c).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFFFFFFFF.toInt())
                setStroke(Ui.dpi(c, 1f), Ui.line)
            }
            setPadding(Ui.dpi(c, 6f), Ui.dpi(c, 6f), Ui.dpi(c, 6f), Ui.dpi(c, 6f))
        }
        inkImage = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        inkCard.addView(inkImage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(c, 150f)
        ))
        rightCol.addView(inkCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = Ui.dpi(c, 18f) })
        deleteBtn = Ui.plaque(c, "擦除这一页", R.drawable.ic_broom) { onDelete() }
        rightCol.addView(deleteBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = Ui.dpi(c, 22f)
            gravity = Gravity.CENTER_HORIZONTAL
        })
        rightScroll.addView(rightCol)
        right.addView(rightScroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        emptyView = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        emptyView.addView(ImageView(c).apply {
            setImageDrawable(Ui.art(c, R.drawable.leaf_flourish))
            alpha = 0.8f
        }, LinearLayout.LayoutParams(Ui.dpi(c, 200f), Ui.dpi(c, 66f)))
        emptyView.addView(Ui.label(c, "书里还没有一页问答", 20f, Ui.inkSoft).apply {
            setPadding(0, Ui.dpi(c, 14f), 0, 0)
        })
        emptyView.addView(Ui.label(c, "回到主页，写下第一个问题吧", 15f, Ui.inkSoft).apply {
            setPadding(0, Ui.dpi(c, 6f), 0, 0)
        })
        right.addView(emptyView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        spread.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.2f))
    }

    private fun reload() {
        entries = Store.history()
        countText.text = "共 ${entries.size} 页"
        listCol.removeAllViews()
        for (e in entries) {
            listCol.addView(row(e))
        }
        if (entries.isEmpty()) {
            selected = -1
            rightScroll.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
        } else {
            rightScroll.visibility = View.VISIBLE
            emptyView.visibility = View.GONE
            select(entries.firstOrNull { it.id == selected } ?: entries.first())
        }
        settle()
    }

    private fun row(e: HistoryEntry): LinearLayout {
        val c = this
        val isSel = e.id == selected
        return LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dpi(c, 12f), Ui.dpi(c, 9f), Ui.dpi(c, 12f), Ui.dpi(c, 9f))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(c, 2f)
                setColor(if (isSel) Ui.paperDeep else 0x00000000)
                if (isSel) setStroke(Ui.dpi(c, 1f), Ui.line)
            }
            addView(Ui.label(c, dateFmt.format(Date(e.createdAt)), 12f, Ui.inkSoft))
            addView(Ui.label(c, e.question, 16f).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, Ui.dpi(c, 3f), 0, 0)
            })
            setOnClickListener { select(e) }
        }
    }

    private fun select(e: HistoryEntry) {
        selected = e.id
        confirmDelete = false
        deleteBtn.text = "擦除这一页"
        questionText.text = e.question
        answerText.text = e.answer
        val f = Store.inkFile(e)
        val bmp = f?.let { BitmapFactory.decodeFile(it.absolutePath) }
        if (bmp != null) {
            inkImage.setImageBitmap(bmp)
            inkCard.visibility = View.VISIBLE
        } else {
            inkCard.visibility = View.GONE
        }
        // 目录高亮跟着走
        for (i in 0 until listCol.childCount) {
            val child = listCol.getChildAt(i)
            child.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(this@HistoryActivity, 2f)
                val sel = entries[i].id == selected
                setColor(if (sel) Ui.paperDeep else 0x00000000)
                if (sel) setStroke(Ui.dpi(this@HistoryActivity, 1f), Ui.line)
            }
        }
        rightScroll.post { rightScroll.scrollTo(0, 0) }
        settle()
    }

    private fun onDelete() {
        if (selected < 0) return
        if (!confirmDelete) {
            confirmDelete = true
            deleteBtn.text = "再点一次，确认擦除"
            return
        }
        Store.deleteHistory(selected)
        selected = -1
        reload()
    }
}
