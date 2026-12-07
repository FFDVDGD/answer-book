package com.oracle.answerbook

import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * OpenAI 兼容 API 客户端。
 *
 * 只用 `HttpURLConnection`，不引第三方 HTTP 库 —— 这个 App 只有两个请求，
 * 没必要为它拉一整套依赖进来。
 *
 * 两个请求都是阻塞的，调用方自己放到后台线程。
 */
object ApiClient {

    private const val TAG = "ApiClient"

    sealed class ApiError(message: String) : Exception(message) {
        class NotConfigured : ApiError("还没配置 API 地址和模型，去设置页填一下")
        class Network(detail: String) : ApiError("网络请求失败：$detail")
        class Http(val code: Int, val body: String) :
            ApiError("服务返回 $code：${body.take(300)}")
        class Empty : ApiError("模型没有返回内容")
        class NoContent(detail: String) : ApiError(detail)
    }

    // ---------------- 转写 ----------------

    private const val TRANSCRIBE_PROMPT =
        "这是一张手写内容的图片。请把图中的手写文字准确地转写成文本。\n" +
            "要求：\n" +
            "- 只输出转写出来的文字本身，不要任何解释、标题、引号或代码块\n" +
            "- 保持原文的语言，不要翻译\n" +
            "- 如果有多行，按原来的换行输出\n" +
            "- 如果图里没有可辨认的文字，只输出四个字：无法辨认"

    fun transcribe(settings: Settings, ink: Bitmap): String {
        if (!settings.configured) throw ApiError.NotConfigured()
        val b64 = ink.toBase64Png()
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", TRANSCRIBE_PROMPT))
            .put(
                JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/png;base64,$b64"))
            )
        val body = chatBody(
            baseUrl = settings.baseUrl,
            model = settings.transcribeModel,
            content = content,
            maxTokens = 1200,
            temperature = 0.0
        )
        val text = post(settings, body)
        return text.trim().removeSurrounding("```").trim()
    }

    // ---------------- 回答 ----------------

    private const val ANSWER_PROMPT =
        "你是一本「答案之书」。用户向你提出一个问题，你只回一句箴言。\n" +
            "要求：\n" +
            "- 只输出一句，最多 20 个字，越短越好，一个字也可以\n" +
            "- 富有哲理、耐人寻味，像一位智者的回答\n" +
            "- 不要解释、不要复述问题、不要加引号或书名号、不要任何前后缀\n" +
            "- 用和问题相同的语言回答\n" +
            "- 即使问题看不懂或不完整，也要给出一句普适的箴言"

    fun ask(settings: Settings, question: String): String {
        if (!settings.configured) throw ApiError.NotConfigured()
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", ANSWER_PROMPT))
            .put(
                JSONObject().put("type", "text")
                    .put("text", "用户的问题：\n$question")
            )
        val body = chatBody(
            baseUrl = settings.baseUrl,
            model = settings.answerModelName,
            content = content,
            maxTokens = 300,
            temperature = 1.0
        )
        return sanitizeAnswer(post(settings, body))
    }

    /** 模型偶尔会自作主张加引号、加"答案："前缀、或者多给几句，这里统一削掉 */
    fun sanitizeAnswer(raw: String): String {
        var s = raw.trim()
        s = s.removeSurrounding("```").trim()
        // 去掉常见的标签前缀
        for (prefix in listOf("答案：", "答案:", "回答：", "回答:", "Answer:", "答：", "答:")) {
            if (s.startsWith(prefix)) s = s.removePrefix(prefix).trim()
        }
        // 只取第一段非空内容
        s = s.split('\n').firstOrNull { it.isNotBlank() }?.trim() ?: s
        // 去掉包裹的引号
        for (q in charArrayOf('"', '\'', '「', '」', '“', '”', '《', '》')) {
            s = s.trim(q)
        }
        return s.trim()
    }

    // ---------------- 连通性测试 ----------------

    /** 设置页的「测试连接」用：发一个最小的文本请求，确认地址、密钥、模型名都对得上 */
    fun ping(settings: Settings): String {
        if (settings.baseUrl.isBlank()) throw ApiError.NotConfigured()
        val model = settings.answerModelName.ifBlank { settings.transcribeModel }
        if (model.isBlank()) throw ApiError.NotConfigured()
        val content = JSONArray().put(
            JSONObject().put("type", "text").put("text", "回复两个字：正常")
        )
        val body = chatBody(
            baseUrl = settings.baseUrl,
            model = model,
            content = content,
            maxTokens = 64,
            temperature = 0.0
        )
        return post(settings, body).trim()
    }

    // ---------------- HTTP ----------------

    private fun chatBody(
        baseUrl: String,
        model: String,
        content: JSONArray,
        maxTokens: Int,
        temperature: Double
    ): JSONObject = JSONObject().apply {
        put("model", model)
        put(
            "messages",
            JSONArray().put(
                JSONObject().put("role", "user").put("content", content)
            )
        )
        put("max_tokens", maxTokens)
        put("temperature", temperature)
        put("stream", false)
        // DeepSeek 的 flash 模型默认开思考模式（thinking.type 默认 enabled、effort 默认 high），
        // 思考内容会先把 max_tokens 吃光，content 就空了 —— 表现是"模型没有返回内容"。
        // 我们要的只是一句箴言，明确关掉。只对 DeepSeek 发这个字段，
        // 因为 OpenAI 等端点对不认识的参数可能直接 400。
        if (looksLikeDeepSeek(baseUrl)) {
            put("thinking", JSONObject().put("type", "disabled"))
        }
    }

    private fun looksLikeDeepSeek(baseUrl: String): Boolean =
        baseUrl.contains("deepseek", ignoreCase = true)

    private fun post(settings: Settings, body: JSONObject): String {
        val url = normalizeEndpoint(settings.baseUrl)
        val conn = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = settings.timeoutSeconds * 1000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (settings.apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${settings.apiKey}")
                }
            }
        } catch (t: Throwable) {
            throw ApiError.Network(t.message ?: t.javaClass.simpleName)
        }

        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        } catch (t: Throwable) {
            conn.disconnect()
            throw ApiError.Network(t.message ?: t.javaClass.simpleName)
        }

        val code = try {
            conn.responseCode
        } catch (t: Throwable) {
            conn.disconnect()
            throw ApiError.Network(t.message ?: t.javaClass.simpleName)
        }

        val stream: InputStream? = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = try {
            stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        } catch (t: Throwable) {
            ""
        } finally {
            conn.disconnect()
        }

        if (code !in 200..299) throw ApiError.Http(code, text)
        return extractContent(text)
    }

    /**
     * 从 chat completions 响应里取正文。
     *
     * `content` 可能是字符串，也可能是分块数组（部分厂商的多模态响应这么给），两种都兼容。
     */
    private fun extractContent(raw: String): String {
        val root = try {
            JSONObject(raw)
        } catch (t: Throwable) {
            Log.w(TAG, "响应不是 JSON：${raw.take(200)}")
            throw ApiError.Empty()
        }
        // 有些服务把错误塞在 200 响应里
        root.optJSONObject("error")?.let {
            throw ApiError.Http(200, it.optString("message", it.toString()))
        }
        val choices = root.optJSONArray("choices")
        if (choices == null || choices.length() == 0) throw ApiError.Empty()
        val msg = choices.getJSONObject(0).optJSONObject("message") ?: throw ApiError.Empty()
        val content = msg.opt("content")
        val text = when (content) {
            is String -> content
            is JSONArray -> buildString {
                for (i in 0 until content.length()) {
                    val part = content.optJSONObject(i) ?: continue
                    append(part.optString("text"))
                }
            }
            else -> ""
        }
        if (text.isBlank()) {
            // 思考模式没关掉时，正文会被 reasoning 挤没，这时 content 是空的但 reasoning_content 有货
            val reasoning = msg.optString("reasoning_content")
            if (reasoning.isNotBlank()) {
                Log.w(TAG, "content 为空、但有 reasoning_content：${reasoning.take(200)}")
                throw ApiError.NoContent(
                    "模型只返回了思考过程，没有正文。\n\n" +
                        "这通常是模型默认开启「思考模式」，把输出额度全用在推理上了。" +
                        "换一个不开思考的模型，或者把 API 地址填成服务商支持关闭思考的端点。"
                )
            }
            Log.w(TAG, "响应里没有正文：${raw.take(300)}")
            throw ApiError.Empty()
        }
        return text
    }

    /**
     * 把用户填的地址补成完整的 chat/completions 地址。
     *
     * 用户可能填 `https://x.com`、`https://x.com/v1`、或者完整地址，都接受。
     */
    fun normalizeEndpoint(base: String): String {
        var s = base.trim().trimEnd('/')
        if (s.isEmpty()) return s
        if (s.endsWith("/chat/completions")) return s
        if (s.endsWith("/v1")) return "$s/chat/completions"
        // 既不是 /v1 也不是完整路径，按 OpenAI 惯例补 /v1/chat/completions
        return "$s/v1/chat/completions"
    }

    private fun Bitmap.toBase64Png(): String {
        val out = ByteArrayOutputStream()
        compress(Bitmap.CompressFormat.PNG, 100, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
