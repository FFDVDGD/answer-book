package com.oracle.answerbook.ui

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.oracle.answerbook.ApiClient
import com.oracle.answerbook.AppTheme
import com.oracle.answerbook.Messages
import com.oracle.answerbook.Settings
import com.oracle.answerbook.Store
import com.oracle.probe.ProbeActivity
import com.oracle.probe.R

/**
 * 设置：API、手写、外观，都写在一张莎草纸上。
 *
 * 红线：Key 永不显示明文 —— 输入框走密码变换，已存的 Key 只报长度，
 * 留空保存表示沿用旧钥匙。
 */
class SettingsActivity : BookActivity() {

    private lateinit var baseUrl: EditText
    private lateinit var apiKey: EditText
    private lateinit var modelBox: LinearLayout
    private lateinit var unifiedName: EditText
    private lateinit var visionName: EditText
    private lateinit var answerName: EditText
    private lateinit var timeout: EditText
    private lateinit var testResult: TextView
    private lateinit var status: TextView
    private var unified = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = Store.settings
        unified = s.unifiedModel
        buildUi(s)
    }

    private fun buildUi(s: Settings) {
        val c = this
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        page.addView(col, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        val header = FrameLayout(c)
        header.addView(Ui.plaque(c, "返回", null) { finish() }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.START or Gravity.CENTER_VERTICAL
        ))
        header.addView(Ui.title(c, "设置"), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        col.addView(header)
        col.addView(Ui.divider(c))

        val body = FrameLayout(c)
        col.addView(body, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        body.addView(Ui.PanelView(c), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        val scroll = ScrollView(c)
        val form = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dpi(c, 26f), Ui.dpi(c, 8f), Ui.dpi(c, 26f), Ui.dpi(c, 22f))
        }
        scroll.addView(form)
        body.addView(scroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // ---- API ----
        form.addView(Ui.section(c, "API"))
        baseUrl = Ui.field(c, "https://api.openai.com/v1", s.baseUrl)
        form.addView(Ui.fieldRow(c, "地址", baseUrl))
        apiKey = Ui.field(
            c,
            if (s.apiKey.isEmpty()) "未设置" else "已设置（长度 ${s.apiKey.length}），留空沿用",
            "", password = true
        )
        form.addView(Ui.fieldRow(c, "钥匙", apiKey))
        form.addView(Ui.checkRow(c, "转写与回答用同一个模型（须支持图片）", unified) { on ->
            unified = on
            rebuildModelFields()
        })
        modelBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        form.addView(modelBox)
        unifiedName = Ui.field(c, "模型名", s.unifiedModelName)
        visionName = Ui.field(c, "转写模型名（接受图片）", s.visionModel)
        answerName = Ui.field(c, "回答模型名", s.answerModel)
        rebuildModelFields()
        timeout = Ui.field(c, "90", s.timeoutSeconds.toString(), numeric = true)
        form.addView(Ui.fieldRow(c, "超时（秒）", timeout))

        val testRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dpi(c, 10f), 0, 0)
        }
        testRow.addView(Ui.plaque(c, "测试连接", R.drawable.ic_flask) { test() })
        testResult = Ui.label(c, "", 15f, Ui.inkSoft).apply {
            setPadding(Ui.dpi(c, 14f), 0, 0, 0)
        }
        testRow.addView(testResult, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ))
        form.addView(testRow)

        // ---- 手写 ----
        form.addView(Ui.section(c, "手写"))
        form.addView(Ui.sliderRow(c, "笔尖预测", s.prediction, 0f, 1.2f, { "%.1f".format(it) }) { v ->
            Store.saveSettings(Store.settings.copy(prediction = v))
        })
        form.addView(Ui.checkRow(c, "只认手写笔（手指不写字）", s.stylusOnly) { on ->
            Store.saveSettings(Store.settings.copy(stylusOnly = on))
        })

        // ---- 外观 ----
        form.addView(Ui.section(c, "外观"))
        val themeRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dpi(c, 6f), 0, 0)
        }
        themeRow.addView(Ui.plaque(c, "昼 · 莎草纸", null) { setTheme(AppTheme.LIGHT) })
        themeRow.addView(Ui.plaque(c, "夜 · 灯下抄本", null) { setTheme(AppTheme.DARK) },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dpi(c, 18f) })
        form.addView(themeRow)
        form.addView(Ui.label(c, "墨水屏上颜色落成灰阶；夜间主题纸面反相，黑底少残影。", 13f, Ui.inkSoft).apply {
            setPadding(0, Ui.dpi(c, 8f), 0, 0)
        })

        // ---- 关于 ----
        form.addView(Ui.section(c, "关于"))
        form.addView(Ui.label(c, "字体：霞鹜文楷（SIL OFL 1.1），许可全文随包附于 assets/licenses。", 14f, Ui.inkSoft))
        val aboutRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dpi(c, 10f), 0, 0)
        }
        aboutRow.addView(Ui.plaque(c, "设备诊断", R.drawable.ic_gear) {
            startActivity(Intent(c, ProbeActivity::class.java))
        })
        status = Ui.label(c, "", 15f, Ui.inkSoft).apply {
            setPadding(Ui.dpi(c, 14f), 0, 0, 0)
        }
        aboutRow.addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        form.addView(aboutRow)

        form.addView(Ui.plaque(c, "保存设置", R.drawable.ic_quill) { save() }.apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = Ui.dpi(c, 22f)
            gravity = Gravity.CENTER_HORIZONTAL
        })
    }

    private fun rebuildModelFields() {
        modelBox.removeAllViews()
        if (unified) {
            modelBox.addView(Ui.fieldRow(this, "模型", unifiedName))
        } else {
            modelBox.addView(Ui.fieldRow(this, "转写模型", visionName))
            modelBox.addView(Ui.fieldRow(this, "回答模型", answerName))
        }
    }

    /** 读当前输入，拼一份 Settings；Key 留空沿用旧的 */
    private fun readForm(): Settings {
        val old = Store.settings
        return old.copy(
            baseUrl = baseUrl.text.toString().trim(),
            apiKey = apiKey.text.toString().trim().ifEmpty { old.apiKey },
            unifiedModel = unified,
            unifiedModelName = unifiedName.text.toString().trim(),
            visionModel = visionName.text.toString().trim(),
            answerModel = answerName.text.toString().trim(),
            timeoutSeconds = timeout.text.toString().toIntOrNull()?.coerceIn(10, 600) ?: old.timeoutSeconds
        )
    }

    private fun save() {
        Store.saveSettings(readForm())
        status.text = "已保存"
        settle()
    }

    private fun setTheme(t: AppTheme) {
        if (Store.settings.theme == t) return
        Store.saveSettings(Store.settings.copy(theme = t))
        recreate()
    }

    private fun test() {
        val settings = readForm()
        testResult.text = "正在叩门…"
        Thread {
            val msg = try {
                "正常：" + ApiClient.ping(settings).take(40)
            } catch (t: Throwable) {
                Messages.forError(t).first + "　" + Messages.forError(t).second
            }
            runOnUiThread { testResult.text = msg }
        }.start()
    }
}
