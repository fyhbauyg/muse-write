package com.congge.musewrite.core

import org.json.JSONObject
import java.util.Locale

/**
 * 思考控制（与 PC 端 pc/muse_write.py 的 build_thinking_fields 保持同一套映射）。
 * 参数设计参考 Chatbox（reasoning-control.ts）与 DSH 的推理强度：
 *  - Qwen3.x / Qwen3.5：enable_thinking + thinking_budget（低 1024 / 中 4096 / 高 8192）
 *  - OpenAI 系：reasoning_effort（关闭用 none / minimal；o 系列不能关闭则不发）
 *  - DeepSeek：thinking.type；V4 另加 reasoning_effort（low/high/max）
 *  - OpenRouter：reasoning.effort / reasoning.enabled=false
 * 默认 off：发关闭参数；模型无法识别且协议为 auto 时不发任何参数，保持兼容。
 */
object Thinking {
    val EFFORTS = listOf("off", "low", "medium", "high")
    val APIS = listOf("auto", "qwen", "openai", "deepseek", "openrouter", "none")
    private val QWEN_BUDGET = mapOf("low" to 1024, "medium" to 4096, "high" to 8192)
    private val DEEPSEEK_EFFORT = mapOf("low" to "low", "medium" to "high", "high" to "max")

    fun effort(cfg: MwConfig): String {
        val e = cfg.str("thinking_effort").trim().lowercase(Locale.ROOT)
        return if (e in EFFORTS) e else "off"
    }

    fun resolveApi(cfg: MwConfig): String {
        val api = cfg.str("thinking_api").trim().lowercase(Locale.ROOT)
        if (api in APIS && api != "auto") return api
        if (api !in APIS && api != "auto") return "none"
        val model = cfg.str("model").trim().lowercase(Locale.ROOT)
        val endpoint = cfg.str("endpoint").trim().lowercase(Locale.ROOT)
        if (endpoint.contains("openrouter")) return "openrouter"
        if (model.contains("qwen3") || model.startsWith("qwq")) return "qwen"
        if (model.contains("deepseek")) return "deepseek"
        if (Regex("""(?:^|[/_:-])(?:gpt-5(?:[.\-]|$)|gpt-6|gpt-oss|o[1-9](?:[.\-]|$))""").containsMatchIn(model)) return "openai"
        return "none"
    }

    fun fields(cfg: MwConfig): JSONObject {
        val level = effort(cfg)
        val api = resolveApi(cfg)
        val model = cfg.str("model").trim().lowercase(Locale.ROOT)
        val out = JSONObject()
        when (api) {
            "none" -> {}
            "qwen" -> {
                out.put("enable_thinking", level != "off")
                if (level != "off") out.put("thinking_budget", QWEN_BUDGET.getValue(level))
            }
            "openai" -> {
                if (level != "off") {
                    out.put("reasoning_effort", level)
                } else if (!Regex("""(?:^|[/_:-])o[1-9](?:[.\-]|$)""").containsMatchIn(model)) {
                    out.put("reasoning_effort", if (Regex("""gpt-5\.[1-9]|gpt-6""").containsMatchIn(model)) "none" else "minimal")
                }
            }
            "deepseek" -> {
                if (level == "off") {
                    out.put("thinking", JSONObject().put("type", "disabled"))
                } else {
                    out.put("thinking", JSONObject().put("type", "enabled"))
                    if (Regex("""deepseek[-_]?v?4(?:[.\-]|$)""").containsMatchIn(model)) out.put("reasoning_effort", DEEPSEEK_EFFORT.getValue(level))
                }
            }
            "openrouter" -> {
                if (level == "off") out.put("reasoning", JSONObject().put("enabled", false).put("exclude", true))
                else out.put("reasoning", JSONObject().put("effort", level).put("exclude", false))
            }
        }
        return out
    }

    fun describe(cfg: MwConfig): String {
        val f = fields(cfg)
        val keys = f.keys()
        val pairs = ArrayList<String>()
        while (keys.hasNext()) { val k = keys.next(); pairs.add(k + "=" + f.get(k).toString()) }
        return "effort=" + effort(cfg) + " api=" + resolveApi(cfg) + " fields={" + pairs.joinToString(", ") + "}"
    }
}
