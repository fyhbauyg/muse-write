package com.congge.musewrite.contract

// MuseWrite 契约参考实现（Kotlin 版）—— 与 spec/CONTRACT.md §2/§3/§6 一一对应。
// android-dev 直接拷进 app 模块，包名可改，逻辑不得改；改逻辑必须同时改 CONTRACT.md。

object Contract {
    const val CANDIDATE_COUNT = 3

    // ---------- §2 提示词包 ----------
    data class Pack(val meta: Map<String, String>, val sections: Map<String, String>) {
        fun style(name: String): String = sections["style.$name"] ?: error("MW-E100 unknown style: $name")
        val styles: List<String> get() = sections.keys.filter { it.startsWith("style.") }.map { it.removePrefix("style.") }
    }

    fun parsePack(text: String): Pack {
        val meta = mutableMapOf<String, String>()
        val sections = mutableMapOf<String, String>()
        var cur: String? = null
        val buf = StringBuilder()
        fun flush() {
            val c = cur ?: return
            val body = buf.toString().trim('\n').trimEnd()
            if (c == "meta") {
                body.lineSequence().forEach { line ->
                    val i = line.indexOf('=')
                    if (i > 0) meta[line.substring(0, i).trim()] = line.substring(i + 1).trim()
                }
            } else sections[c] = body
            buf.setLength(0)
        }
        text.lineSequence().forEach { raw ->
            val line = raw.trimEnd('\r')
            if (line.trimStart().startsWith("#")) return@forEach
            val m = Regex("^\\[([^\\]]+)\\]\\s*$").find(line)
            if (m != null) { flush(); cur = m.groupValues[1].trim(); return@forEach }
            if (cur != null) buf.append(line).append('\n')
        }
        flush()
        return Pack(meta, sections)
    }

    data class Messages(val system: String, val user: String, val style: String)

    fun renderMessages(
        pack: Pack,
        context: String,
        style: String = "default",
        n: Int = CANDIDATE_COUNT,
        single: Boolean = false,
        avoid: List<String> = emptyList(),
        systemExtra: String = "",
        customPrompt: String = "",
    ): Messages {
        val styleText = pack.style(style)
        var system = pack.sections[if (single) "system_single" else "system"] ?: error("MW-E100 缺少 system 段")
        if (systemExtra.isNotBlank()) system += "\n【作者偏好】\n" + systemExtra.trim()
        var user = (pack.sections[if (single) "user_single" else "user"] ?: error("MW-E100 缺少 user 段"))
            .replace("{{CONTEXT}}", context)
            .replace("{{STYLE}}", styleText)
            .replace("{{N}}", n.toString())
        if (user.contains("{{AVOID}}")) user = user.replace("{{AVOID}}", if (avoid.isEmpty()) "（无）" else avoid.joinToString(" / "))
        if (customPrompt.isNotBlank()) user += "\n【这次想写】\n" + customPrompt.take(120)
        require(!system.contains("{{") && !user.contains("{{")) { "MW-E100 模板占位符未渲染干净" }
        return Messages(system, user, style)
    }

    // ---------- §3.2 解析 ----------
    fun extractCandidateTexts(content: String): List<String> {
        var s = content.replace(Regex("[\\u200B-\\u200D\\uFEFF]"), "").trim()
        s = s.replace(Regex("^\u0060\u0060\u0060[a-zA-Z]*\\s*"), "").replace(Regex("\u0060\u0060\u0060"), "").trim()
        val from = s.indexOf('[')
        val to = s.lastIndexOf(']')
        if (from in 0 until to) {
            runCatching { org.json.JSONArray(s.substring(from, to + 1)) }.getOrNull()?.let { arr ->
                val out = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    when (val v = arr.opt(i)) {
                        is String -> out += v
                        is org.json.JSONObject -> v.optString("text").takeIf { it.isNotEmpty() }?.let { out += it }
                    }
                }
                if (out.isNotEmpty()) return out
            }
        }
        val lines = s.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        return if (lines.size > 1) lines else if (s.isEmpty()) emptyList() else listOf(s)
    }

    // ---------- §3.3 清洗 ----------
    private val ZERO_WIDTH = Regex("[\\u200B-\\u200D\\uFEFF]")
    private val FENCE = Regex("\u0060\u0060\u0060[a-zA-Z]*\\s*|\u0060\u0060\u0060")
    private val NUMBERING = Regex(
        "^\\s*(?:候选\\s*\\d{1,2}\\s*[:：.、]?\\s*|\\d{1,2}\\s*[.、)）:：]\\s*|[（(]\\s*\\d{1,2}\\s*[）)]\\s*|[①②③④⑤⑥⑦⑧⑨]\\s*|[-*•]\\s+)"
    )
    private val EXPLAIN_PREFIX = Regex("^(?:续写|候选|以下是|好的|可以|当然|这是)\\s*[:：,，]\\s*")
    private val TAIL_NOTE = Regex("[（(]\\s*(?:完|待续|未完待续|\\.\\.\\.|…)\\s*[）)]\\s*$")
    private val DUP_PUNCT = Regex("([。！？…，,])\\1+")
    private val PURE_PUNCT = Regex("^[。！？…，、；：\"'“”‘’（）【】《》「」\\-\\s]*$")
    private val QUOTE_PAIRS = listOf('"' to '"', '“' to '”', '‘' to '’', '《' to '》', '【' to '】', '「' to '」', '\'' to '\'')

    fun sentences(s: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        for (ch in s) {
            cur.append(ch)
            if (ch == '。' || ch == '！' || ch == '？' || ch == '…') { out += cur.toString(); cur.setLength(0) }
        }
        if (cur.isNotBlank()) out += cur.toString()
        return out.filter { it.isNotBlank() }
    }

    fun cleanCandidate(raw: String, minChars: Int = 8, maxChars: Int = 160, maxSentences: Int = 3): String? {
        var s = raw.replace(ZERO_WIDTH, "").replace(Regex("\\r\\n?"), "\n")
        s = s.replace(Regex("\\s+"), " ").trim()
        s = s.replace(FENCE, "").trim()
        repeat(2) { s = s.replace(NUMBERING, "").trim() }
        repeat(2) {
            var changed = false
            for ((l, r) in QUOTE_PAIRS) {
                if (s.length > 1 && s.first() == l && s.last() == r) { s = s.substring(1, s.length - 1).trim(); changed = true }
            }
            if (!changed) return@repeat
        }
        s = s.replace(EXPLAIN_PREFIX, "").trim()
        s = s.replace(TAIL_NOTE, "").trim()
        s = s.replace(DUP_PUNCT, "$1").trim()
        if (s.isEmpty() || PURE_PUNCT.matches(s)) return null
        val ss = sentences(s)
        if (ss.size > maxSentences) s = ss.take(maxSentences).joinToString("")
        if (s.length < minChars) return null
        if (s.length > maxChars) {
            val cut = s.take(maxChars)
            val lastStop = listOf('。', '！', '？', '…').map { cut.lastIndexOf(it) }.max()
            s = if (lastStop >= minChars - 1) cut.substring(0, lastStop + 1)
                else cut.trimEnd('，', ',', '、', '；', ';', '：', ':', ' ') + "。"
            if (s.length < minChars) return null
        }
        return s
    }

    fun stripContextOverlap(text: String, contextTail: String): String {
        if (contextTail.isEmpty() || text.isEmpty()) return text
        val maxN = minOf(text.length, contextTail.length)
        for (n in maxN downTo 8) {
            if (text.substring(0, n) == contextTail.substring(contextTail.length - n)) return text.substring(n)
        }
        return text
    }

    // ---------- §3.4 去重 ----------
    fun dedupeKey(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
        .lowercase()
        .replace(Regex("\\s+"), "")
        .replace(Regex("[，。！？…、；：\"'“”‘’（）【】《》「」\\-.,!?;:'\"()\\[\\]]"), "")

    fun dedupeList(texts: List<String>): List<String> {
        val out = mutableListOf<String>()
        for (t in texts) {
            val k = dedupeKey(t)
            if (k.isEmpty()) continue
            var skip = false
            for (i in out.indices) {
                val ok = dedupeKey(out[i])
                if (ok == k) { skip = true; break }
                val need = maxOf(8, (minOf(ok.length, k.length) * 0.6).toInt())
                if (ok.startsWith(k) && k.length >= need) { skip = true; break }
                if (k.startsWith(ok) && ok.length >= need) { out[i] = t; skip = true; break }
            }
            if (!skip) out += t
        }
        return out
    }

    fun buildCandidates(raw: List<String>, contextTail: String, minChars: Int = 8, maxChars: Int = 160, dedupe: Boolean = true): List<String> {
        val cleaned = raw.mapNotNull { cleanCandidate(it, minChars, maxChars) }
            .map { stripContextOverlap(it, contextTail).trim() }
            .filter { it.isNotEmpty() }
        return if (dedupe) dedupeList(cleaned) else cleaned
    }

    // ---------- §3.6 结果对象 ----------
    data class Candidate(val id: Int, val text: String, val source: String)
    sealed interface GenerateResult {
        data class Ok(val candidates: List<Candidate>, val degraded: Boolean, val degradeLevel: Int, val elapsedMs: Long, val style: String, val reqId: String) : GenerateResult
        data class Fail(val code: String, val messageZh: String, val nextZh: String, val partial: List<Candidate> = emptyList()) : GenerateResult
    }
}

// ---------- §6.4 特权通道统一接口 ----------
enum class Channel { SHIZUKU, SU, NONE }
data class BridgeStatus(val channel: Channel, val uid: Int, val detail: String)
data class ExecResult(val exitCode: Int, val stdout: String, val stderr: String)

interface PrivilegedBridge {
    suspend fun probe(): BridgeStatus
    suspend fun exec(cmd: String, timeoutMs: Long = 8000L): ExecResult
    fun availableChannels(): List<Channel>
}
