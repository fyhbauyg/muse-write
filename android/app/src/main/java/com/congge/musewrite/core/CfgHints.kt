package com.congge.musewrite.core

/**
 * 把「人称与视角 / 心理描写」这两个自由度翻译成给模型的中文约束，
 * 与用户自己写的 system_extra 拼在一起，作为【作者偏好】注入系统消息。
 */
object CfgHints {

    val PERSON_VALUES = listOf("auto", "third_objective", "third_limited", "third_omniscient", "first", "second")
    val PERSON_LABELS = listOf(
        "自动（跟随风格预设）",
        "第三人称客观（摄像机视角，谁的心理都不写）",
        "第三人称限知（只写主角看到听到的）",
        "第三人称全知（其他人物的心思也能写）",
        "第一人称「我」",
        "第二人称「你」"
    )

    val PSYCH_VALUES = listOf("auto", "none", "light", "free")
    val PSYCH_LABELS = listOf(
        "自动（跟随风格预设）",
        "不写心理（只用动作、环境、对话推进）",
        "少量心理（点到为止）",
        "心理自由（可以大段内心独白）"
    )

    private fun personText(v: String): String = when (v) {
        "third_objective" -> "第三人称客观（摄像机视角）：像摄影机一样只写外部可观察的动作、表情、场景和对话；" +
            "不进入任何人物（包括主角）的内心，不写「他想」「他感到」「他知道」这类句子。"
        "third_limited" -> "第三人称限知：只写主角能看到听到感知到的，不越界写别人心里想什么。"
        "third_omniscient" -> "第三人称全知：可以写其他人物的内心和全局状况。"
        "first" -> "第一人称：用「我」来叙述。"
        "second" -> "第二人称：用「你」来叙述。"
        else -> ""
    }

    private fun psychText(v: String): String = when (v) {
        "none" -> "不写心理描写：只用动作、环境、对话推进，不要「他想」「他觉得」这类内心句。"
        "light" -> "心理描写点到为止：最多一句，不展开。"
        "free" -> "心理描写自由：可以写内心活动和情绪流动。"
        else -> ""
    }

    /** 生成注入用的作者偏好文本；没有设置就返回用户原文。 */
    fun authorExtra(cfg: MwConfig): String {
        val parts = ArrayList<String>()
        personText(cfg.str("person_view")).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        psychText(cfg.str("psych")).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        val user = cfg.str("system_extra").trim()
        if (user.isNotEmpty()) parts.add(user)
        return parts.joinToString("\n")
    }
}
