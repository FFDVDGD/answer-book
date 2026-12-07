package com.oracle.answerbook

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

enum class AppTheme { LIGHT, DARK }

/**
 * 全局设置。
 *
 * [unifiedModel] 为 true 时转写和回答用同一个模型（必须是支持图片输入的），
 * 为 false 时分别用 [visionModel] 和 [answerModel]。
 */
data class Settings(
    var baseUrl: String = DEFAULT_BASE_URL,
    var apiKey: String = "",
    var unifiedModel: Boolean = true,
    var unifiedModelName: String = "",
    var visionModel: String = "",
    var answerModel: String = "",
    var theme: AppTheme = AppTheme.LIGHT,
    var font: FontChoice = FontChoice.KAI,
    var prediction: Float = 0.6f,
    var stylusOnly: Boolean = true,
    var hardwareInk: Boolean = true,
    var timeoutSeconds: Int = 90
) {
    /** 转写用的模型名 */
    val transcribeModel: String
        get() = if (unifiedModel) unifiedModelName else visionModel

    /** 回答用的模型名 */
    val answerModelName: String
        get() = if (unifiedModel) unifiedModelName else answerModel

    val configured: Boolean
        get() = baseUrl.isNotBlank() && transcribeModel.isNotBlank() && answerModelName.isNotBlank()

    companion object {
        const val DEFAULT_BASE_URL = "https://api.openai.com/v1"
    }
}

/** 一条问答记录。历史里可以离线重放渐显动画。 */
data class HistoryEntry(
    val id: Long,
    val createdAt: Long,
    val question: String,
    val answer: String,
    /** 手写原图在 filesDir 下的相对路径，可能为 null（当时没存） */
    val inkPath: String?
)

object Store {

    private const val PREFS = "answerbook"
    private lateinit var prefs: SharedPreferences
    private lateinit var root: File
    private lateinit var historyDir: File

    var settings: Settings = Settings()
        private set

    fun init(context: Context) {
        val app = context.applicationContext
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        root = app.filesDir
        historyDir = File(root, "history").apply { mkdirs() }
        settings = loadSettings()
    }

    // ---------------- 设置 ----------------

    private fun loadSettings(): Settings = Settings(
        baseUrl = prefs.getString("baseUrl", Settings.DEFAULT_BASE_URL) ?: Settings.DEFAULT_BASE_URL,
        apiKey = prefs.getString("apiKey", "") ?: "",
        unifiedModel = prefs.getBoolean("unifiedModel", true),
        unifiedModelName = prefs.getString("unifiedModelName", "") ?: "",
        visionModel = prefs.getString("visionModel", "") ?: "",
        answerModel = prefs.getString("answerModel", "") ?: "",
        theme = if (prefs.getString("theme", "LIGHT") == "DARK") AppTheme.DARK else AppTheme.LIGHT,
        font = FontChoice.from(prefs.getString("font", null)),
        prediction = prefs.getFloat("prediction", 0.6f),
        stylusOnly = prefs.getBoolean("stylusOnly", true),
        hardwareInk = prefs.getBoolean("hardwareInk", true),
        timeoutSeconds = prefs.getInt("timeoutSeconds", 90)
    )

    fun saveSettings(s: Settings) {
        settings = s
        prefs.edit()
            .putString("baseUrl", s.baseUrl)
            .putString("apiKey", s.apiKey)
            .putBoolean("unifiedModel", s.unifiedModel)
            .putString("unifiedModelName", s.unifiedModelName)
            .putString("visionModel", s.visionModel)
            .putString("answerModel", s.answerModel)
            .putString("theme", s.theme.name)
            .putString("font", s.font.name)
            .putFloat("prediction", s.prediction)
            .putBoolean("stylusOnly", s.stylusOnly)
            .putBoolean("hardwareInk", s.hardwareInk)
            .putInt("timeoutSeconds", s.timeoutSeconds)
            .apply()
    }

    // ---------------- 历史 ----------------

    fun history(): List<HistoryEntry> {
        val raw = prefs.getString("history", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                HistoryEntry(
                    id = o.optLong("id"),
                    createdAt = o.optLong("createdAt"),
                    question = o.optString("question"),
                    answer = o.optString("answer"),
                    inkPath = o.optString("inkPath").takeIf { it.isNotBlank() }
                )
            }.sortedByDescending { it.createdAt }
        } catch (t: Throwable) {
            emptyList()
        }
    }

    private fun writeHistory(list: List<HistoryEntry>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("createdAt", e.createdAt)
                    put("question", e.question)
                    put("answer", e.answer)
                    put("inkPath", e.inkPath ?: "")
                }
            )
        }
        prefs.edit().putString("history", arr.toString()).apply()
    }

    /**
     * 追加一条记录。[ink] 会被存成缩略图 —— 历史里只需要能看清写了什么，
     * 不需要原分辨率，原图太占空间。
     */
    fun addHistory(
        question: String,
        answer: String,
        ink: Bitmap?
    ): HistoryEntry {
        val id = System.currentTimeMillis()
        var rel: String? = null
        if (ink != null) {
            rel = saveInk(id, ink)
        }
        val entry = HistoryEntry(id, id, question, answer, rel)
        writeHistory(listOf(entry) + history())
        return entry
    }

    private fun saveInk(id: Long, bmp: Bitmap): String? = try {
        val dir = File(historyDir, id.toString()).apply { mkdirs() }
        val f = File(dir, "ink.png")
        FileOutputStream(f).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        "history/$id/ink.png"
    } catch (t: Throwable) {
        null
    }

    fun inkFile(entry: HistoryEntry): File? {
        val rel = entry.inkPath ?: return null
        val f = File(root, rel)
        return if (f.exists()) f else null
    }

    fun deleteHistory(id: Long) {
        writeHistory(history().filterNot { it.id == id })
        File(historyDir, id.toString()).deleteRecursively()
    }

    fun clearHistory() {
        historyDir.listFiles()?.forEach { it.deleteRecursively() }
        writeHistory(emptyList())
    }
}
