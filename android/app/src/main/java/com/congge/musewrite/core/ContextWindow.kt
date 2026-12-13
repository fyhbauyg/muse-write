package com.congge.musewrite.core

/** CONTRACT §2.1：从光标向前取 context_chars，再向前对齐到最近的句末（。！？… 或换行）之后。 */
object ContextWindow {
    private val STOPS = charArrayOf('。', '！', '？', '…', '\n')

    fun extract(text: String, cursor: Int, contextChars: Int): String {
        if (text.isEmpty()) return ""
        val safeCursor = cursor.coerceIn(0, text.length)
        val prefix = text.substring(0, safeCursor)
        if (prefix.length <= contextChars) return prefix.trimEnd()
        val tail = prefix.substring(prefix.length - contextChars)
        var cut = -1
        for (i in tail.indices) {
            if (tail[i] in STOPS) {
                cut = i
                break
            }
        }
        val aligned = if (cut in 0 until tail.length - 1) tail.substring(cut + 1) else tail
        return aligned.trimEnd()
    }

    /** 供 §3.3 C8 去重叠使用的上文尾部（默认取末 24 字）。 */
    fun tail(text: String, cursor: Int, n: Int = 24): String {
        val safeCursor = cursor.coerceIn(0, text.length)
        val prefix = text.substring(0, safeCursor)
        return if (prefix.length <= n) prefix else prefix.substring(prefix.length - n)
    }
}
