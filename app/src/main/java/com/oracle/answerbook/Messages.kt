package com.oracle.answerbook

/**
 * 给用户看的说法。[ApiClient] 的错误只携带技术事实，
 * 这里把它翻成一句人话 + 一行可以照做的引导。
 */
object Messages {

    fun forError(t: Throwable): Pair<String, String> = when (t) {
        is AskFlow.TooFaint ->
            "书看不清这一页" to "字迹太淡或太小。请写大一些、下笔重一些，再问一次。"
        is ApiClient.ApiError.NotConfigured ->
            "书还没有开光" to "先在设置里填写 API 地址与模型名，书才能作答。"
        is ApiClient.ApiError.Network ->
            "信使没有回来" to "网络请求失败：${t.detail}。检查网络，或核对设置里的地址。"
        is ApiClient.ApiError.Http -> when (t.code) {
            401, 403 -> "钥匙不对" to "API Key 无效或没有权限（HTTP ${t.code}）。去设置里换一把钥匙。"
            404 -> "路走错了" to "地址或模型名不存在（HTTP 404）。核对设置里的 API 地址与模型名。"
            429 -> "问得太急了" to "请求被限流（HTTP 429）。稍等片刻再问。"
            else -> "书答不上来" to "服务返回 HTTP ${t.code}：${t.body.take(120)}"
        }
        is ApiClient.ApiError.ThinkingOnly ->
            "书只顾沉思" to "模型只返回了思考内容。请换一个不带思考模式的模型，或在服务端关掉它。"
        is ApiClient.ApiError.Empty ->
            "书沉默了" to "响应里没有正文。稍后再问，或换一个模型。"
        else ->
            "出了点意外" to (t.message ?: t.javaClass.simpleName)
    }
}
