package com.congge.musewrite.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 查错结果的一条：type=typo（错字/用字/标点）或 logic（逻辑/前后矛盾）。 */
data class ProofIssue(
    val type: String,
    val quote: String,
    val suggest: String,
    val reason: String,
)

data class LastContextData(
    val text: String,
    val source: String,
    val savedAt: Long,
    val issues: List<ProofIssue>,
    val checkedAt: Long,
)

/** 最近一次取到的上文 + 查错结果（供「上下文与查错」合并界面显示）。 */
object LastContext {
    private const val PREFS = "musewrite_last_context"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(ctx: Context, text: String, source: String) {
        if (text.isBlank()) return
        runCatching {
            sp(ctx).edit()
                .putString("text", text)
                .putString("source", source)
                .putLong("saved_at", System.currentTimeMillis())
                .remove("issues")
                .remove("checked_at")
                .apply()
        }
    }

    fun saveIssues(ctx: Context, issues: List<ProofIssue>) {
        runCatching {
            val arr = JSONArray()
            for (i in issues) {
                arr.put(
                    JSONObject()
                        .put("type", i.type)
                        .put("quote", i.quote)
                        .put("suggest", i.suggest)
                        .put("reason", i.reason)
                )
            }
            sp(ctx).edit()
                .putString("issues", arr.toString())
                .putLong("checked_at", System.currentTimeMillis())
                .apply()
        }
    }

    fun clearIssues(ctx: Context) {
        runCatching { sp(ctx).edit().remove("issues").remove("checked_at").apply() }
    }

    fun load(ctx: Context): LastContextData {
        val p = sp(ctx)
        val text = p.getString("text", "").orEmpty()
        val source = p.getString("source", "").orEmpty()
        val savedAt = p.getLong("saved_at", 0L)
        val checkedAt = p.getLong("checked_at", 0L)
        val issues = ArrayList<ProofIssue>()
        val raw = p.getString("issues", "").orEmpty()
        if (raw.isNotBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val quote = o.optString("quote", "").trim()
                    if (quote.isEmpty()) continue
                    issues.add(
                        ProofIssue(
                            type = Proofreader.normalizeType(o.optString("type", "")),
                            quote = quote,
                            suggest = o.optString("suggest", "").trim(),
                            reason = o.optString("reason", "").trim(),
                        )
                    )
                }
            }
        }
        return LastContextData(text, source, savedAt, issues, checkedAt)
    }
}
