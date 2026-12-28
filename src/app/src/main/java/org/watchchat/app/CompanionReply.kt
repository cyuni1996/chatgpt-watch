package org.watchchat.app

import org.json.JSONObject

internal data class CompanionReply(val text: String, val actions: List<String>) {
    companion object {
        private val allowed = setOf("wave", "talk", "joy", "comfort")

        fun prompt(message: String, requestId: String): String = """
            你是陪伴手表用户的银紫 GPT 娘。直接回应用户的内容，语气亲切简短。只进行陪伴对话。
            只输出 JSON 对象，格式为 {"text":"一句中文回复","actions":["wave","talk"]}。
            text 最多 52 字，actions 最多三个，只能是 wave（挥手）、talk（说话）、joy（开心跳）、comfort（安慰），按执行先后填写。
            用户请求表演时按描述顺序执行支持的动作。
            回合编号（仅用于配对，请勿输出）：$requestId
            用户的话：${JSONObject.quote(message)}
        """.trimIndent()

        fun decode(raw: String): CompanionReply {
            val body = raw.trim().removePrefix("\u0060\u0060\u0060json").removePrefix("\u0060\u0060\u0060")
                .removeSuffix("\u0060\u0060\u0060").trim()
            val packet = runCatching { JSONObject(body) }.getOrNull()
                ?: return CompanionReply(raw.trim().take(160), emptyList())
            val text = (packet.opt("text") as? String).orEmpty().trim().take(160)
            val actions = packet.optJSONArray("actions")
            val sequence = if (actions != null && actions.length() <= 3) (0 until actions.length()).map { actions.opt(it) } else emptyList()
            val supported = if (sequence.all { it is String && it in allowed }) sequence.filterIsInstance<String>() else emptyList()
            return CompanionReply(text.ifEmpty { "我在这里。" }, supported)
        }
    }
}
