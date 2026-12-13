package com.congge.musewrite.core

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * CONTRACT §1：49 个配置字段，键名与 PC 端 config.json 完全一致（不变量 I3）。
 * SharedPreferences 键名 = 字段名；导出的 config.json 与 PC 端可互相拷。
 */
class MwConfig(val values: MutableMap<String, Any> = LinkedHashMap()) {

    fun str(key: String): String = values[key]?.toString() ?: (DEFAULTS[key]?.toString() ?: "")

    fun int(key: String): Int = (values[key] as? Number)?.toInt() ?: (DEFAULTS[key] as? Number)?.toInt() ?: 0

    fun bool(key: String): Boolean = values[key] as? Boolean ?: (DEFAULTS[key] as? Boolean ?: false)

    fun float(key: String): Float = (values[key] as? Number)?.toFloat() ?: (DEFAULTS[key] as? Number)?.toFloat() ?: 0f

    fun put(key: String, value: Any?) {
        if (value == null) values.remove(key) else values[key] = value
    }

    val endpoint: String get() = str("endpoint")
    val model: String get() = str("model")
    val stylePreset: String get() = str("style_preset")
    val appendAtCursor: Boolean get() = bool("insert_append_at_cursor")
    val contextChars: Int get() = int("context_chars")
    val floatBallEnabled: Boolean get() = bool("float_ball_enabled")
    val notificationEnabled: Boolean get() = bool("notification_enabled")
    val tapAction: String get() = str("float_ball_tap_action")
    val longPressAction: String get() = str("float_ball_long_press_action")
    val logLevel: String get() = str("log_level")

    fun copyOf(): MwConfig = MwConfig(LinkedHashMap(values))

    fun toJson(): JSONObject {
        val o = JSONObject()
        for ((k, v) in values) o.put(k, v)
        return o
    }

    companion object {
        val DEFAULTS: Map<String, Any> = linkedMapOf(
            // 1.1 连接
            "schema_version" to 1,
            "endpoint" to "http://127.0.0.1:8080/v1/chat/completions",
            "model" to "Qwen3.5",
            "api_key" to "",
            "api_key_source" to "config",
            "api_key_env" to "MUSEWRITE_API_KEY",
            "request_extra_headers" to "{}",
            "allow_insecure_http" to true,
            // 1.2 采样与生成
            "temperature" to 0.9f,
            "top_p" to 0.95f,
            "max_tokens" to 220,
            "candidate_count" to 3,
            "context_chars" to 1200,
            "context_mode" to "cursor_prefix",
            "style_preset" to "default",
            "system_extra" to "",
            "min_chars" to 8,
            "max_chars" to 160,
            "sentences_min" to 1,
            "sentences_max" to 3,
            "dedupe" to true,
            // 1.3 超时与降级
            "connect_timeout_ms" to 5000,
            "request_timeout_ms" to 20000,
            "retry_max" to 1,
            "degrade_retry_n" to 1,
            "degrade_parallel_fill" to true,
            "degrade_parallel_attempts" to 2,
            "local_fallback" to false,
            // 1.4 回填
            "insert_mode" to "clipboard_paste",
            "insert_restore_focus" to true,
            "insert_paste_delay_ms" to 60,
            "insert_clipboard_restore" to true,
            "insert_append_at_cursor" to true,
            // 1.5 触发
            "hotkey_generate" to "Ctrl+Alt+Space",
            "hotkey_insert_1" to "Ctrl+Alt+1",
            "hotkey_insert_2" to "Ctrl+Alt+2",
            "hotkey_insert_3" to "Ctrl+Alt+3",
            "overlay_enabled" to true,
            "overlay_anchor" to "cursor",
            "float_ball_enabled" to true,
            "float_ball_tap_action" to "generate",
            "float_ball_long_press_action" to "custom_prompt",
            "notification_enabled" to true,
            // 1.6 日志
            "log_enabled" to true,
            "log_dir" to "",
            "log_level" to "info",
            "log_keep_days" to 7,
            "log_context" to false,
            "log_redact" to true,
        )

        fun default(): MwConfig = MwConfig(LinkedHashMap(DEFAULTS))

        fun fromJson(o: JSONObject): Pair<MwConfig, List<String>> {
            val cfg = default()
            val unknown = ArrayList<String>()
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (!DEFAULTS.containsKey(k)) {
                    unknown.add(k)
                    continue
                }
                val v = o.opt(k)
                if (v != null && v != JSONObject.NULL) cfg.put(k, v)
            }
            return cfg to unknown
        }
    }
}

object MwConfigStore {
    const val PREFS = "musewrite"

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context): MwConfig {
        val p = prefs(ctx)
        val cfg = MwConfig()
        for ((k, d) in MwConfig.DEFAULTS) {
            val v: Any = when (d) {
                is Boolean -> p.getBoolean(k, d)
                is Int -> p.getInt(k, d)
                is Float -> p.getFloat(k, d)
                else -> p.getString(k, d.toString()) ?: d.toString()
            }
            cfg.put(k, v)
        }
        return cfg
    }

    fun save(ctx: Context, cfg: MwConfig) {
        val e = prefs(ctx).edit()
        for ((k, v) in cfg.values) {
            when (v) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Float -> e.putFloat(k, v)
                is Long -> e.putLong(k, v)
                else -> e.putString(k, v.toString())
            }
        }
        e.apply()
    }

    /** 密钥来源：config / env / none（I4：只在内存里用，不落日志）。 */
    fun apiKey(cfg: MwConfig): String = when (cfg.str("api_key_source")) {
        "config" -> cfg.str("api_key").trim()
        "env" -> (System.getenv(cfg.str("api_key_env")) ?: "").trim()
        .ifEmpty { cfg.str("api_key").trim() }
        else -> ""
    }

    /** 导出到 App 外部文件目录，格式与 PC 端一致，可直接互拷。 */
    fun exportJson(ctx: Context, cfg: MwConfig): File {
        val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "")
        if (!dir.exists()) dir.mkdirs()
        val f = File(dir, "config.json")
        f.writeText(cfg.toJson().toString(2), Charsets.UTF_8)
        return f
    }

    fun importJson(ctx: Context, file: File): Pair<MwConfig, List<String>> {
        val text = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        return MwConfig.fromJson(JSONObject(text))
    }

    fun exportFile(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "config.json")
}

object ConfigValidator {
    private const val LOOPBACK = "127.0.0.1"

    fun loopback(host: String): Boolean =
        host == LOOPBACK || host == "localhost" || host == "::1" || host == "[::1]"

    /** 返回 null 表示通过；否则返回错误码（MW-E100 / MW-E105）。 */
    fun validate(cfg: MwConfig): String? {
        if (cfg.int("schema_version") != 1) return "MW-E100"
        if (cfg.str("endpoint").isBlank()) return "MW-E100"
        if (cfg.str("model").isBlank()) return "MW-E100"
        val uri = runCatching { java.net.URI(cfg.str("endpoint")) }.getOrNull() ?: return "MW-E105"
        val scheme = uri.scheme?.lowercase() ?: return "MW-E105"
        if (scheme != "http" && scheme != "https") return "MW-E105"
        val host = uri.host ?: return "MW-E105"
        if (host.isBlank()) return "MW-E105"
        if (scheme == "http" && !cfg.bool("allow_insecure_http") && !loopback(host)) return "MW-E105"
        val src = cfg.str("api_key_source")
        if (src != "config" && src != "env" && src != "none") return "MW-E100"
        return null
    }
}
