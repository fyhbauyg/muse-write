package com.congge.musewrite.core

/**
 * 文风自适应：拿一段用户自己的文章，算出简单指纹，挑最接近的写作档案（style_preset）。
 * 指标与 tools/style_fingerprint.py 同源（句长/短句率/对话比/心理词/人称/引号/省略号），
 * 但这里只做「够用就行的就近匹配」，12 个档案的判别条件来自 assets/prompt/profiles/INDEX.md。
 */
object StylePicker {

    data class Fingerprint(
        val avgSentence: Double,
        val shortRatio: Double,
        val dialogueRatio: Double,
        val psychRatio: Double,
        val firstPerson: Double,
        val secondPerson: Double,
        val thirdPerson: Double,
        val quoteRatio: Double,
        val ellipsisRatio: Double,
        val length: Int,
    )

    data class Pick(
        val profile: String,
        val label: String,
        val styleId: String,
        val styleLabel: String,
        val personView: String,
        val psych: String,
        val reason: String,
        val fp: Fingerprint,
    )

    private val PSYCH = listOf(
        "心想", "觉得", "感到", "意识到", "心里", "情绪", "思绪", "记得", "似乎", "仿佛",
        "难过", "开心", "愤怒", "害怕", "犹豫", "沉默", "怔", "恍惚"
    )
    private val DIALOGUE_MARKS = listOf("“", "「", "『", "\"")

    fun analyze(text: String): Fingerprint {
        val clean = text.trim()
        val sentences = clean.split('。', '！', '？', '…', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        val avg = if (sentences.isEmpty()) 0.0 else sentences.sumOf { it.length }.toDouble() / sentences.size
        val shortRatio = if (sentences.isEmpty()) 0.0 else sentences.count { it.length <= 12 }.toDouble() / sentences.size
        val lines = clean.split('\n')
        val dialogueLines = lines.count { l -> DIALOGUE_MARKS.any { l.contains(it) } }
        val dialogueRatio = if (lines.isEmpty()) 0.0 else dialogueLines.toDouble() / lines.size
        val psych = PSYCH.sumOf { w -> countOf(clean, w) }
        val psychRatio = if (clean.isEmpty()) 0.0 else psych * 100.0 / clean.length
        val n = clean.length.coerceAtLeast(1)
        val first = (countOf(clean, "我") + countOf(clean, "我们")).toDouble() / n
        val second = (countOf(clean, "你") + countOf(clean, "你们")).toDouble() / n
        val third = (countOf(clean, "他") + countOf(clean, "她") + countOf(clean, "他们")).toDouble() / n
        val quotes = DIALOGUE_MARKS.sumOf { countOf(clean, it) }.toDouble() / n
        val ellipsis = countOf(clean, "…").toDouble() / n
        return Fingerprint(avg, shortRatio, dialogueRatio, psychRatio, first, second, third, quotes, ellipsis, clean.length)
    }

    private fun countOf(s: String, sub: String): Int {
        if (sub.isEmpty()) return 0
        var i = 0
        var c = 0
        while (true) {
            val k = s.indexOf(sub, i)
            if (k < 0) break
            c++
            i = k + sub.length
        }
        return c
    }

    fun pick(text: String): Pick? {
        val fp = analyze(text)
        if (fp.length < 40) return null
        // 人称优先
        val person = when {
            fp.secondPerson > fp.firstPerson && fp.secondPerson > fp.thirdPerson -> "second"
            fp.firstPerson > fp.thirdPerson -> "first"
            else -> "third"
        }
        val slow = fp.avgSentence >= 26
        val fast = fp.avgSentence <= 16
        val talkative = fp.dialogueRatio >= 0.35 || fp.quoteRatio >= 0.004
        val quiet = fp.dialogueRatio <= 0.12
        val inner = fp.psychRatio >= 0.30
        val profile = when (person) {
            "second" -> "second_person"
            "first" -> if (inner) "first_inner" else "first_baimiao"
            else -> when {
                inner && slow -> "third_limited_yishi"
                inner -> "third_limited_romance"
                fast && quiet -> "third_limited_lenglie"
                fast && talkative -> "third_limited_wangwen"
                fast -> "third_limited_action"
                slow -> "third_limited_xuanyi"
                talkative -> "third_limited_romance"
                fp.avgSentence >= 30 -> "third_omniscient_classic"
                else -> "third_limited_baimiao"
            }
        }
        val reason = "人称=" + person + " 平均句长=" + String.format("%.1f", fp.avgSentence) +
            " 短句率=" + pct(fp.shortRatio) + " 对话行比=" + pct(fp.dialogueRatio) +
            " 心理词密度=" + String.format("%.2f", fp.psychRatio)
        val sid = styleIdOf(profile)
        return Pick(profile, labelOf(profile), sid, styleLabelOf(sid), personOf(profile), psychOf(profile), reason, fp)
    }

    private fun pct(v: Double): String = String.format("%.0f%%", v * 100)

    /**
     * 预设里真正的「风格」只有 6 个（default/action/atmosphere/dialogue/suspense/ancient），
     * 12 个写作档案只是判别用的细分口味。这里把档案折叠到最近的那个风格 id，
     * 否则写进 style_preset 的档案 id 在设置页下拉里根本不存在（会回落成「默认」）。
     */
    fun styleIdOf(profile: String): String = when (profile) {
        "third_limited_lenglie", "third_limited_action", "third_limited_wangwen" -> "action"
        "third_limited_xuanyi" -> "suspense"
        "third_limited_gudian" -> "ancient"
        "third_limited_romance" -> "dialogue"
        "third_limited_yishi", "third_limited_baimiao", "third_omniscient_classic", "first_baimiao", "second_person" -> "atmosphere"
        "first_inner" -> "atmosphere"
        else -> "default"
    }

    fun personOf(profile: String): String = when (profile) {
        "first_baimiao", "first_inner" -> "first"
        "second_person" -> "second"
        "third_omniscient_classic" -> "third_omniscient"
        // 白描/冷冽/动作档本来就是「禁心理 + 只写外部动作」，最贴合客观视角
        "third_limited_baimiao", "third_limited_lenglie", "third_limited_action" -> "third_objective"
        else -> "third_limited"
    }

    fun psychOf(profile: String): String = when (profile) {
        "first_inner", "third_limited_yishi", "third_limited_romance" -> "free"
        "third_limited_xuanyi", "second_person" -> "light"
        else -> "none"
    }

    fun styleLabelOf(id: String): String = when (id) {
        "action" -> "动作"
        "atmosphere" -> "氛围"
        "dialogue" -> "对话"
        "suspense" -> "悬疑"
        "ancient" -> "古风"
        else -> "默认"
    }

    private fun labelOf(profile: String): String = when (profile) {
        "third_limited_baimiao" -> "第三人称限知 · 白描"
        "third_limited_wangwen" -> "第三人称限知 · 网文"
        "third_limited_lenglie" -> "第三人称限知 · 冷冽"
        "third_limited_xuanyi" -> "第三人称限知 · 悬疑"
        "third_limited_gudian" -> "第三人称限知 · 古风"
        "third_limited_yishi" -> "第三人称限知 · 意识流"
        "third_omniscient_classic" -> "第三人称全知 · 白描"
        "first_baimiao" -> "第一人称 · 白描"
        "first_inner" -> "第一人称 · 心理自由"
        "second_person" -> "第二人称 · 白描"
        "third_limited_action" -> "第三人称限知 · 动作"
        "third_limited_romance" -> "第三人称限知 · 情感"
        else -> profile
    }
}
