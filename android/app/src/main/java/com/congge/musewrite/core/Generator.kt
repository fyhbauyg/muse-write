package com.congge.musewrite.core

import android.content.Context
import com.congge.musewrite.contract.Contract
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.util.Locale
import kotlin.random.Random

/**
 * CONTRACT §3.5 降级链：① 主请求 → ② 整包重试 × degrade_retry_n → ③ 并发单条补足 → ④ local_fallback。
 * 硬错误（网络/鉴权/超时）只按 retry_max 原样重试，不进入 ②③。
 */
class Generator(private val ctx: Context, private val cfg: MwConfig, private val log: MwLog) {

    private val pack: PromptPack = PromptPack.load(ctx)

    /** 供 UI 读风格列表 */
    fun styles(): List<String> = pack.styleNames()

    fun styleLabel(name: String): String = pack.styleLabel(name)

    fun styleShortLabel(name: String): String = pack.styleShortLabel(name)

    suspend fun generate(context: String, style: String, customPrompt: String): Contract.GenerateResult {
        val started = System.currentTimeMillis()
        val reqId = newReqId()
        val budget = cfg.int("request_timeout_ms").toLong() * 3L
        val minChars = cfg.int("min_chars")
        val maxChars = cfg.int("max_chars")
        val contextTail = ContextWindow.tail(context, context.length, 24)
        val temperature = cfg.float("temperature")
        val retryMax = cfg.int("retry_max").coerceIn(0, 3)
        val client = HttpLlmClient(ctx, cfg, log)

        var hardError: LlmException? = null
        var attempt = 0
        while (attempt <= retryMax) {
            attempt++
            if (System.currentTimeMillis() - started > budget) {
                return fail("MW-E110", mapOf("timeout" to (cfg.int("request_timeout_ms") / 1000).toString()), emptyList())
            }
            try {
                val messages = pack.render(context, style, CfgHints.authorExtra(cfg), customPrompt)
                val raw = client.chat(messages.system, messages.user, temperature, cfg.int("max_tokens"))
                val cleaned = Contract.buildCandidates(
                    Contract.extractCandidateTexts(raw), contextTail, minChars, maxChars, cfg.bool("dedupe"),
                )
                log.i(
                    "gen",
                    "req_id=" + reqId + " attempt=" + attempt + " style=" + style +
                        " ctx_chars=" + context.length + " n=" + cleaned.size + " raw_len=" + raw.length,
                )
                if (cleaned.size >= 3) {
                    return ok(cleaned.take(3), false, 0, started, style, reqId)
                }
                return degrade(cleaned, client, context, style, customPrompt, contextTail, minChars, maxChars, temperature, started, style, reqId, budget)
            } catch (e: LlmException) {
                hardError = e
                log.w("gen", "req_id=" + reqId + " attempt=" + attempt + " error=" + e.code)
                if (!e.retryable) return fail(e.code, e.vars, emptyList())
                if (System.currentTimeMillis() - started > budget) break
            }
        }
        val he = hardError
        if (he != null) return fail(he.code, he.vars, emptyList())
        return fail("MW-E999", mapOf("detail" to "unknown"), emptyList())
    }

    private suspend fun degrade(
        initial: List<String>,
        client: HttpLlmClient,
        context: String,
        style: String,
        customPrompt: String,
        contextTail: String,
        minChars: Int,
        maxChars: Int,
        temperature: Float,
        started: Long,
        styleTag: String,
        reqId: String,
        budget: Long,
    ): Contract.GenerateResult {
        var pool = ArrayList(initial)
        val retryN = cfg.int("degrade_retry_n").coerceIn(0, 2)
        for (i in 0 until retryN) {
            if (System.currentTimeMillis() - started > budget) {
                return fail("MW-E110", mapOf("timeout" to (cfg.int("request_timeout_ms") / 1000).toString()), partial(Contract.dedupeList(pool)))
            }
            runCatching {
                val extra = (cfg.str("system_extra") + "\n这次三条必须差异更大").trim()
                val messages = pack.render(context, style, CfgHints.authorExtra(cfg), customPrompt)
                val raw = client.chat(messages.system, messages.user, temperature + 0.05f, cfg.int("max_tokens"))
                pool.addAll(
                    Contract.buildCandidates(
                        Contract.extractCandidateTexts(raw), contextTail, minChars, maxChars, cfg.bool("dedupe"),
                    ),
                )
            }
            val merged = Contract.dedupeList(pool)
            log.w("gen", "req_id=" + reqId + " degrade=1 attempt=" + (i + 1) + " n=" + merged.size)
            if (merged.size >= 3) return ok(merged.take(3), true, 1, started, styleTag, reqId)
        }

        if (cfg.bool("degrade_parallel_fill")) {
            val tries = cfg.int("degrade_parallel_attempts").coerceIn(1, 4)
            var cur = Contract.dedupeList(pool)
            var round = 0
            while (cur.size < 3 && round < tries * 2) {
                round++
                val avoid = cur.toList()
                val filled: List<String> = coroutineScope {
                    val jobs = (1..tries).map { idx ->
                        async {
                            fillOne(client, context, style, avoid, contextTail, minChars, maxChars, temperature + 0.05f * idx)
                        }
                    }
                    jobs.mapNotNull { it.await() }
                }
                if (filled.isNotEmpty()) cur = Contract.dedupeList(cur + filled)
            }
            log.w("gen", "req_id=" + reqId + " degrade=2 n=" + cur.size)
            if (cur.size >= 3) return ok(cur.take(3), true, 2, started, styleTag, reqId)
            if (cfg.bool("local_fallback")) {
                var lf = cur
                for (s in LOCAL_FALLBACK) {
                    if (lf.size >= 3) break
                    lf = Contract.dedupeList(lf + s)
                }
                if (lf.size >= 3) return ok(lf.take(3), true, 3, started, styleTag, reqId)
            }
            return fail("MW-E121", mapOf("got" to cur.size.toString()), partial(cur))
        }
        val merged = Contract.dedupeList(pool)
        return fail("MW-E121", mapOf("got" to merged.size.toString()), partial(merged))
    }

    private suspend fun fillOne(
        client: HttpLlmClient,
        context: String,
        style: String,
        avoid: List<String>,
        contextTail: String,
        minChars: Int,
        maxChars: Int,
        temperature: Float,
    ): String? = try {
        val messages = pack.renderSingle(context, style, avoid, CfgHints.authorExtra(cfg))
        val raw = client.chat(messages.system, messages.user, temperature, 120)
        Contract.buildCandidates(
            Contract.extractCandidateTexts(raw), contextTail, minChars, maxChars, true,
        ).firstOrNull()
    } catch (e: LlmException) {
        null
    }

    private fun ok(
        texts: List<String>,
        degraded: Boolean,
        level: Int,
        started: Long,
        style: String,
        reqId: String,
    ): Contract.GenerateResult.Ok {
        val source = when (level) {
            0 -> "model"
            3 -> "local"
            else -> "retry"
        }
        val list = texts.take(3).mapIndexed { i, t -> Contract.Candidate(i, t, source) }
        return Contract.GenerateResult.Ok(
            candidates = list,
            degraded = degraded,
            degradeLevel = level,
            elapsedMs = System.currentTimeMillis() - started,
            style = style,
            reqId = reqId,
        )
    }

    private fun fail(code: String, vars: Map<String, String>, partialTexts: List<String>): Contract.GenerateResult.Fail {
        val pair = MwErrors.render(code, vars)
        val partial = partialTexts.mapIndexed { i, t -> Contract.Candidate(i, t, "model") }
        return Contract.GenerateResult.Fail(code, pair.first, pair.second, partial)
    }

    private fun partial(texts: List<String>): List<String> = texts

    companion object {
        /** 内置兜底句（§3.5 第 ④ 级，默认关）：只做动作/环境推进，不写心理。 */
        val LOCAL_FALLBACK = listOf(
            "门轴轻轻一响，走廊尽头的感应灯亮了又灭，脚步声停在楼梯拐角。",
            "桌上的杯子晃了一下，水面浮起一圈细纹，窗外的车灯扫过墙面。",
            "她把外套挂回椅背，抬手按了按袖口的褶皱，转身走向敞开的门口。",
        )

        fun newReqId(): String {
            val r = Random.nextInt(0x10000000, 0x7FFFFFFF)
            return String.format(Locale.US, "%08x", r)
        }
    }
}
