package com.congge.musewrite.core

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * CONTRACT §1：59 个配置字段，键名与 PC 端 config.json 完全一致（不变量 I3）。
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
            // 自定义默认：API 主机 / 路径 / 地址均留空，由用户输入或厂商预设填入
            "endpoint" to "",
            "api_host" to "",
            "api_path" to "",
            "model" to "Qwen3.5",
            "vendor_preset" to "custom",
            "api_key" to "",
            "api_key_by_vendor" to "{}",
            "api_key_source" to "config",
            "api_key_env" to "MUSEWRITE_API_KEY",
            "request_extra_headers" to "{}",
            "allow_insecure_http" to true,
            // 1.2 采样与生成
            "temperature" to 0.9f,
            "top_p" to 0.95f,
            "max_tokens" to 220,
            "thinking_effort" to "off",
            "thinking_api" to "auto",
            "candidate_count" to 3,
            "context_chars" to 1200,
            "context_mode" to "cursor_prefix",
            "style_preset" to "default",
            "hotkeys_enabled" to true,
            "ball_enabled" to true,
            "hotkey_settings" to "Ctrl+Alt+S",
            "hotkey_hide" to "Ctrl+Alt+X",
            "person_view" to "auto",
            "context_source" to "auto",
            "context_order" to "input,screen,clipboard,file,vision",
            "context_file" to "",
            "vision_enabled" to false,
            "vision_api_host" to "",
            "vision_api_path" to "",
            "vision_api_key" to "",
            "vision_model" to "",
            "psych" to "auto",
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
                if (v != null && v != JSONObject.NULL) cfg.put(k, MwConfigStore.coerce(DEFAULTS.getValue(k), v))
            }
            return cfg to unknown
        }
    }
}

object MwConfigStore {
    const val PREFS = "musewrite"

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 按默认值的类型强转；SharedPreferences 里存错类型（导入过别人的配置）也不会抛。 */
    fun coerce(d: Any, raw: Any?): Any {
        if (raw == null) return d
        return when (d) {
            is Boolean -> when (raw) {
                is Boolean -> raw
                is String -> raw.equals("true", true) || raw == "1"
                is Number -> raw.toInt() != 0
                else -> d
            }
            is Int -> when (raw) {
                is Int -> raw
                is Number -> raw.toInt()
                is String -> raw.trim().toIntOrNull() ?: (raw.trim().toFloatOrNull()?.toInt() ?: d)
                is Boolean -> if (raw) 1 else 0
                else -> d
            }
            is Float -> when (raw) {
                is Float -> raw
                is Number -> raw.toFloat()
                is String -> raw.trim().toFloatOrNull() ?: d
                else -> d
            }
            else -> raw.toString()
        }
    }

    fun load(ctx: Context): MwConfig {
        val p = prefs(ctx)
        val all = runCatching { p.all }.getOrDefault(emptyMap())
        val cfg = MwConfig()
        for ((k, d) in MwConfig.DEFAULTS) {
            cfg.put(k, coerce(d, all[k]))
        }
        // 旧配置迁移：没有 api_host/api_path 时从 endpoint 拆出；有旧 key 时归到当前厂商
        val hasHostPath = all.containsKey("api_host") || all.containsKey("api_path")
        if (!hasHostPath && cfg.str("endpoint").isNotBlank()) {
            val sp = ApiUrl.split(cfg.str("endpoint")); cfg.put("api_host", sp.first); cfg.put("api_path", sp.second)
        }
        if ((cfg.str("api_host").isNotBlank() || cfg.str("api_path").isNotBlank())) {
            cfg.put("endpoint", ApiUrl.compose(cfg.str("api_host"), cfg.str("api_path")))
        }
        // 多 Key：空/旧单 key 映射统一规范为 {vendor: [{key, remark, active}]}
        val vid0 = cfg.str("vendor_preset").ifBlank { "custom" }
        val normalized = KeyVault.normalize(if (all.containsKey("api_key_by_vendor")) cfg.str("api_key_by_vendor") else null, vid0, cfg.str("api_key").trim())
        cfg.put("api_key_by_vendor", normalized)
        if (all.containsKey("api_key_by_vendor") && cfg.str("api_key").isBlank()) {
            cfg.put("api_key", KeyVault.activeKey(org.json.JSONObject(normalized), vid0))
        }
        return cfg
    }

    fun save(ctx: Context, cfg: MwConfig) {
        // 只要存在 api_host / api_path，就把 endpoint 同步为两者拼接结果
        if (cfg.values.containsKey("api_host") || cfg.values.containsKey("api_path")) {
            val host = cfg.str("api_host").trim()
            if (host.isNotEmpty()) cfg.put("endpoint", ApiUrl.compose(host, cfg.str("api_path")))
        }
        val e = prefs(ctx).edit()
        for ((k, v) in cfg.values) {
            // 一律按默认值声明的类型落盘，避免出现「温度存成字符串」这类脏数据
            val d = MwConfig.DEFAULTS[k]
            val coerced = if (d != null) coerce(d, v) else v
            when (coerced) {
                is Boolean -> e.putBoolean(k, coerced)
                is Int -> e.putInt(k, coerced)
                is Float -> e.putFloat(k, coerced)
                is Long -> e.putLong(k, coerced)
                else -> e.putString(k, coerced.toString())
            }
        }
        e.apply()
    }

    /** 只有一把钥匙：设置里填的那个；空着就不发（I4：只在内存里用，不落日志）。 */
    fun apiKey(cfg: MwConfig): String = cfg.str("api_key").trim()

    /** 导出到 App 外部文件目录，格式与 PC 端一致，可直接互拷。 */
    fun exportJson(ctx: Context, cfg: MwConfig): File {
        val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "")
        if (!dir.exists()) dir.mkdirs()
        val f = File(dir, "config.json")
        f.writeText(cfg.toJson().toString(2), Charsets.UTF_8)
        return f
    }

    /** 导出到用户自选的 Uri（SAF，不需要存储权限）。 */
    fun exportToUri(ctx: Context, uri: android.net.Uri, cfg: MwConfig) {
        val out = ctx.contentResolver.openOutputStream(uri) ?: throw IllegalStateException("打不开目标文件")
        out.use { it.write(cfg.toJson().toString(2).toByteArray(Charsets.UTF_8)) }
    }

    /** 从用户自选的 Uri 读入（SAF）。 */
    fun importFromUri(ctx: Context, uri: android.net.Uri): Pair<MwConfig, List<String>> {
        val text = ctx.contentResolver.openInputStream(uri)?.use {
            it.readBytes().toString(Charsets.UTF_8)
        } ?: throw IllegalStateException("读不到文件")
        val clean = text.removePrefix("\uFEFF").trim()
        if (clean.isEmpty()) throw IllegalStateException("文件是空的")
        return MwConfig.fromJson(JSONObject(clean))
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
        return null
    }
}
