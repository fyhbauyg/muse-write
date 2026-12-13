package com.congge.musewrite.core

import android.content.Context
import com.congge.musewrite.contract.Contract

/** CONTRACT §2：提示词包只有一份真源，Android 只读 assets/prompt/continue_v1.txt 的构建产物。 */
class PromptPack(private val pack: Contract.Pack) {

    fun styleNames(): List<String> {
        val known = STYLE_ORDER.filter { pack.styles.contains(it) }
        val extra = pack.styles.filter { !STYLE_ORDER.contains(it) }.sorted()
        return known + extra
    }

    fun styleLabel(name: String): String = STYLE_LABELS[name] ?: name

    /** 悬浮窗提示面板里用的短标签（长解释会把手柄挤成竖排）。 */
    fun styleShortLabel(name: String): String = STYLE_SHORT[name] ?: name

    fun render(context: String, style: String, systemExtra: String, customPrompt: String): Contract.Messages =
        Contract.renderMessages(
            pack = pack,
            context = context,
            style = style,
            n = Contract.CANDIDATE_COUNT,
            single = false,
            avoid = emptyList(),
            systemExtra = systemExtra,
            customPrompt = customPrompt,
        )

    fun renderSingle(context: String, style: String, avoid: List<String>, systemExtra: String): Contract.Messages =
        Contract.renderMessages(
            pack = pack,
            context = context,
            style = style,
            n = 1,
            single = true,
            avoid = avoid,
            systemExtra = systemExtra,
            customPrompt = "",
        )

    companion object {
        val STYLE_ORDER = listOf("default", "action", "atmosphere", "dialogue", "suspense", "ancient")
        val STYLE_SHORT = mapOf(
            "default" to "默认",
            "action" to "动作",
            "atmosphere" to "氛围",
            "dialogue" to "对话",
            "suspense" to "悬疑",
            "ancient" to "古风",
        )

        // 下拉里直接带解释，避免只看到一个笼统的词
        val STYLE_LABELS = mapOf(
            "default" to "默认（不限风格）",
            "action" to "动作（短句、快节奏，靠行为推进）",
            "atmosphere" to "氛围（画面感、环境与细节铺陈）",
            "dialogue" to "对话（人物对白为主）",
            "suspense" to "悬疑（慢铺陈、留钩子）",
            "ancient" to "古风（文言韵味、古典意象）",
        )

        fun load(ctx: Context): PromptPack {
            val text = ctx.assets.open("prompt/continue_v1.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
            return PromptPack(Contract.parsePack(text))
        }
    }
}
