package com.congge.musewrite.core

import android.content.Context
import org.json.JSONArray

data class ProofreadOutcome(
    val ok: Boolean,
    val issues: List<ProofIssue>,
    val errorCode: String = "",
    val errorText: String = "",
    val raw: String = "",
)

/** 小说查错：只找错字/用字/标点（typo）与逻辑/前后矛盾（logic），不改写正文。 */
object Proofreader {
    private const val SYSTEM_PROMPT = """你是一名严谨的中文小说校对编辑。只根据用户给出的正文找出两类问题：
1) typo：错别字、明显用字不当、标点或重复字错误；
2) logic：前后矛盾、事实/时间/人物/地点/因果逻辑错误。
不要润色，不要改写正文，不要提出风格建议。只输出一个 JSON 数组，不要 markdown 代码块和解释。每个元素格式：
{"type":"typo"或"logic","quote":"正文中逐字出现的连续片段（尽量短，不超过20字）","suggest":"建议修改为（typo 时给出改后的词/句；logic 时写建议如何处理）","reason":"简短原因"}
没有问题时输出 []。最多 8 条，按严重程度排序。"""

    suspend fun check(
        ctx: Context,
        cfg: MwConfig,
        log: MwLog,
        textOverride: String? = null,
    ): ProofreadOutcome {
        val text = (textOverride ?: LastContext.load(ctx).text).trim()
        if (text.isEmpty()) {
            return ProofreadOutcome(false, emptyList(), errorText = "还没有获取到上文。先在阅读页点一次悬浮球取材，或在设置里选上文文件后再试。")
        }
        val user = "请校对下面这段小说正文：\n\n" + text
        return try {
            val client = HttpLlmClient(ctx, cfg, log)
            val raw = client.chat(SYSTEM_PROMPT, user, 0.2f, 1024)
            val issues = parseIssues(raw)
            if (issues == null) {
                val head = raw.replace(Regex("\\s+"), " ").take(160)
                ProofreadOutcome(false, emptyList(), errorText = "模型返回的查错结果无法解析：" + head, raw = raw)
            } else {
                LastContext.saveIssues(ctx, issues)
                log.i("proof", "check ok issues=" + issues.size + " raw_len=" + raw.length)
                ProofreadOutcome(true, issues, raw = raw)
            }
        } catch (e: LlmException) {
            val msg = MwErrors.zh(e.code, e.vars)
            log.w("proof", "check fail code=" + e.code)
            ProofreadOutcome(false, emptyList(), errorCode = e.code, errorText = msg)
        } catch (e: Exception) {
            val msg = "查错失败：" + (e.message ?: e.javaClass.simpleName)
            log.w("proof", "check error " + msg)
            ProofreadOutcome(false, emptyList(), errorText = msg)
        }
    }

    /** 解析模型输出的 JSON 数组；无法解析返回 null（不能当成「没有问题」）。 */
    fun parseIssues(raw: String): List<ProofIssue>? {
        var s = raw
        runCatching { s = s.replace(Regex("(?is)<think(?:ing)?>.*?</think(?:ing)?>"), "") }
        s = s.trim()
        val start = s.indexOf('[')
        val end = s.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        val arr = runCatching { JSONArray(s.substring(start, end + 1)) }.getOrNull() ?: return null
        val out = ArrayList<ProofIssue>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val quote = o.optString("quote", "").trim()
            if (quote.isEmpty()) continue
            val type = normalizeType(o.optString("type", ""))
            val suggest = o.optString("suggest", o.optString("fix", "")).trim()
            val reason = o.optString("reason", o.optString("why", "")).trim()
            val key = type + "|" + quote
            if (!seen.add(key)) continue
            out.add(ProofIssue(type, quote, suggest, reason))
            if (out.size >= 12) break
        }
        return out
    }

    fun normalizeType(raw: String): String {
        val lower = raw.lowercase()
        return when {
            lower.contains("logic") || raw.contains("逻辑") || raw.contains("矛盾") ||
                raw.contains("事实") || raw.contains("因果") -> "logic"
            lower.contains("typo") || raw.contains("错") || raw.contains("字") ||
                raw.contains("标点") || raw.contains("重复") -> "typo"
            else -> "typo"
        }
    }
}
