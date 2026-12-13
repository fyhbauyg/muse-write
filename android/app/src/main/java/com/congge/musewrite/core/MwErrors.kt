package com.congge.musewrite.core

import android.content.Context
import org.json.JSONObject

/** CONTRACT §7：错误码与中文 UI 文案，真源是 assets/errors.json（由 sync_prompt.mjs 从 spec/errors.json 拷来）。 */
object MwErrors {

    data class Entry(val code: String, val status: Int, val retryable: Boolean, val zh: String, val next: String)

    private val map = HashMap<String, Entry>()

    @Volatile
    private var loaded = false

    fun ensure(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            runCatching { loadFrom(ctx) }
            loaded = true
        }
    }

    private fun loadFrom(ctx: Context) {
        val text = ctx.assets.open("errors.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = JSONObject(text)
        val arr = root.optJSONArray("errors") ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val code = o.optString("code")
            if (code.isEmpty()) continue
            map[code] = Entry(
                code = code,
                status = o.optInt("status", 0),
                retryable = o.optBoolean("retryable", true),
                zh = o.optString("zh"),
                next = o.optString("next"),
            )
        }
    }

    fun get(code: String): Entry =
        map[code] ?: Entry(code, 0, true, "出了点问题：$code", "重试一次，或导出日志看看")

    /** 用 {{xxx}} 变量渲染 zh / next。 */
    fun render(code: String, vars: Map<String, String> = emptyMap()): Pair<String, String> {
        val e = get(code)
        var zh = e.zh
        var next = e.next
        for ((k, v) in vars) {
            zh = zh.replace("{{" + k + "}}", v)
            next = next.replace("{{" + k + "}}", v)
        }
        return zh to next
    }

    fun zh(code: String, vars: Map<String, String> = emptyMap()): String = render(code, vars).first

    fun next(code: String, vars: Map<String, String> = emptyMap()): String = render(code, vars).second
}
