package com.congge.musewrite.core

/** Chatbox 风格 API 主机 + 路径：默认自定义留空；主机填好后自动补全 /chat/completions。 */
object ApiUrl {
    const val DEFAULT_PATH = "/chat/completions"
    const val PLACEHOLDER_HOST = "http://127.0.0.1:8080/v1"
    const val PLACEHOLDER_PATH = "/chat/completions"

    fun compose(host: String?, path: String?): String {
        val h = (host ?: "").trim().trimEnd('/')
        if (h.isEmpty()) return ""
        var p = (path ?: "").trim()
        if (p.isEmpty()) p = DEFAULT_PATH
        if (!p.startsWith("/")) p = "/$p"
        return h + p
    }

    fun split(endpoint: String?): Pair<String, String> {
        val ep = (endpoint ?: "").trim()
        if (ep.isEmpty()) return "" to ""
        val i = ep.indexOf("/chat/completions")
        if (i >= 0) return ep.substring(0, i).trimEnd('/') to ep.substring(i)
        return ep.trimEnd('/') to ""
    }

    /** 统一归一化：主机里若粘进完整接口，自动拆成主机 + 路径；主机非空、路径为空时补 /chat/completions。 */
    fun normalize(host: String?, path: String?): Pair<String, String> {
        // 注意：输入过程中绝不改写主机的尾部（如 "http:/" 的 /），否则 setText 会把光标弹回句首。
        var h = host ?: ""
        var p = path ?: ""
        val ht = h.trim()
        if (ht.contains("/chat/completions")) {
            val sp = split(ht); h = sp.first; p = sp.second
        } else {
            // 只有主机已成形（scheme://host）且路径为空时才自动补全；输入 "http:"/"http:/" 中途不动
            val validHost = Regex("^https?://[^/\\s]+").containsMatchIn(ht)
            if (validHost && p.isBlank()) p = DEFAULT_PATH
            else if (p.isNotEmpty() && !p.startsWith("/")) p = "/$p"
        }
        return h to p
    }
}
