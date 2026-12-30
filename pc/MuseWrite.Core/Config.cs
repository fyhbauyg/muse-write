using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace MuseWrite.Core;

public sealed class KeyEntry
{
    public string Key { get; set; } = "";
    public string Remark { get; set; } = "";
    public bool Active { get; set; }

    public JsonObject ToJson() => new()
    {
        ["key"] = Key,
        ["remark"] = Remark,
        ["active"] = Active,
    };
}

/// <summary>配置默认值 / 校验 / 迁移 / 读写（对应 muse_write.py 前 500 行）。</summary>
public static class Config
{
    public const string DefaultApiHost = "http://127.0.0.1:8080/v1";
    public const string DefaultApiPath = "/chat/completions";

    private static readonly string[] HeaderForbidden = { "authorization", "content-type" };

    private static readonly string[] IntKeys =
    {
        "max_tokens", "context_chars", "min_chars", "max_chars", "sentences_min",
        "sentences_max", "connect_timeout_ms", "request_timeout_ms", "retry_max",
        "degrade_retry_n", "degrade_parallel_attempts", "insert_paste_delay_ms",
        "log_keep_days", "schema_version", "candidate_count",
    };
    private static readonly string[] FloatKeys = { "temperature", "top_p" };

    public static JsonObject DefaultConfig() => new()
    {
        ["schema_version"] = 1,
        ["endpoint"] = "",
        ["api_host"] = "",
        ["api_path"] = "",
        ["model"] = "Qwen3.5",
        ["vendor_preset"] = "custom",
        ["api_key"] = "",
        ["api_key_by_vendor"] = "{}",
        ["api_key_source"] = "env",
        ["api_key_env"] = "MUSEWRITE_API_KEY",
        ["request_extra_headers"] = new JsonObject(),
        ["allow_insecure_http"] = true,
        ["temperature"] = 0.9,
        ["top_p"] = 0.95,
        ["max_tokens"] = 220,
        ["thinking_effort"] = "off",
        ["thinking_api"] = "auto",
        ["candidate_count"] = 3,
        ["context_chars"] = 1200,
        ["context_mode"] = "cursor_prefix",
        ["style_preset"] = "default",
        ["person_view"] = "auto",
        ["psych"] = "auto",
        ["context_source"] = "auto",
        ["context_order"] = "input,screen,clipboard,file,vision",
        ["context_file"] = "",
        ["vision_enabled"] = false,
        ["vision_api_host"] = "",
        ["vision_api_path"] = "",
        ["vision_api_key"] = "",
        ["vision_model"] = "",
        ["system_extra"] = "",
        ["min_chars"] = 8,
        ["max_chars"] = 160,
        ["sentences_min"] = 1,
        ["sentences_max"] = 3,
        ["dedupe"] = true,
        ["connect_timeout_ms"] = 5000,
        ["request_timeout_ms"] = 20000,
        ["retry_max"] = 1,
        ["degrade_retry_n"] = 1,
        ["degrade_parallel_fill"] = true,
        ["degrade_parallel_attempts"] = 2,
        ["local_fallback"] = false,
        ["insert_mode"] = "clipboard_paste",
        ["insert_restore_focus"] = true,
        ["insert_paste_delay_ms"] = 60,
        ["insert_clipboard_restore"] = true,
        ["insert_append_at_cursor"] = true,
        ["hotkeys_enabled"] = true,
        ["ball_enabled"] = true,
        ["hotkey_settings"] = "Ctrl+Alt+S",
        ["hotkey_hide"] = "Ctrl+Alt+X",
        ["hotkey_generate"] = "Ctrl+Alt+Space",
        ["hotkey_insert_1"] = "Ctrl+Alt+1",
        ["hotkey_insert_2"] = "Ctrl+Alt+2",
        ["hotkey_insert_3"] = "Ctrl+Alt+3",
        ["overlay_enabled"] = true,
        ["overlay_anchor"] = "cursor",
        ["float_ball_enabled"] = true,
        ["float_ball_tap_action"] = "generate",
        ["float_ball_long_press_action"] = "custom_prompt",
        ["notification_enabled"] = true,
        ["log_enabled"] = true,
        ["log_dir"] = "%APPDATA%\\MuseWrite\\logs",
        ["log_level"] = "info",
        ["log_keep_days"] = 7,
        ["log_context"] = false,
        ["log_redact"] = true,
    };

    public static JsonObject? LoadSchema(string path = "")
    {
        try
        {
            if (!string.IsNullOrWhiteSpace(path) && File.Exists(path))
                return JsonNode.Parse(File.ReadAllText(path)) as JsonObject;
            var text = AppInfo.ReadResourceText("config.schema.json");
            if (text is null) return null;
            return JsonNode.Parse(text) as JsonObject;
        }
        catch { return null; }
    }

    public static JsonArray LoadVendors()
    {
        try
        {
            var text = AppInfo.ReadResourceText("vendors.json");
            if (text is null) return new JsonArray();
            var root = JsonNode.Parse(text) as JsonObject;
            var arr = root?["vendors"] as JsonArray;
            return arr ?? new JsonArray();
        }
        catch { return new JsonArray(); }
    }

    public static string ApiCompose(string host, string path)
    {
        var h = (host ?? "").Trim().TrimEnd('/');
        var p = (path ?? "").Trim();
        if (h.Length == 0) return "";
        if (p.Length == 0) p = DefaultApiPath;
        if (!p.StartsWith('/')) p = "/" + p;
        return h + p;
    }

    public static (string host, string path) ApiSplit(string endpoint)
    {
        var ep = (endpoint ?? "").Trim();
        if (ep.Length == 0) return ("", "");
        var i = ep.IndexOf("/chat/completions", StringComparison.Ordinal);
        if (i >= 0) return (ep[..i].TrimEnd('/'), ep[i..]);
        return (ep.TrimEnd('/'), "");
    }

    public static string ApiEndpoint(JsonObject cfg)
    {
        var host = cfg.Str("api_host").Trim();
        var path = cfg.Str("api_path").Trim();
        if (host.Length > 0 || path.Length > 0) return ApiCompose(host, path);
        return cfg.Str("endpoint").Trim();
    }

    private static bool TypeOk(string? kind, JsonNode? value)
    {
        switch (kind)
        {
            case "integer":
                return value is JsonValue iv && (iv.TryGetValue<int>(out _) || iv.TryGetValue<long>(out _))
                    && !(iv.TryGetValue<bool>(out _));
            case "number":
                return value is JsonValue nv && (nv.TryGetValue<int>(out _) || nv.TryGetValue<long>(out _) || nv.TryGetValue<double>(out _))
                    && !(nv.TryGetValue<bool>(out _));
            case "string":
                return value is JsonValue sv && sv.TryGetValue<string>(out _);
            case "boolean":
                return value is JsonValue bv && bv.TryGetValue<bool>(out _);
            case "object":
                return value is JsonObject;
            case "array":
                return value is JsonArray;
            default:
                return true;
        }
    }

    public static List<string> ValidateConfig(JsonObject cfg, JsonObject? schema = null)
    {
        var problems = new List<string>();
        schema ??= LoadSchema();
        var props = schema?["properties"] as JsonObject ?? new JsonObject();
        var required = schema?["required"] as JsonArray;
        IEnumerable<string> reqKeys = required is not null
            ? required.Select(x => x?.GetValue<string>() ?? "").Where(x => x.Length > 0)
            : DefaultConfig().Select(kv => kv.Key);
        foreach (var key in reqKeys)
            if (!cfg.ContainsKey(key)) problems.Add("缺少必填字段 " + key);

        foreach (var kv in cfg)
        {
            if (props[kv.Key] is not JsonObject spec) continue;
            var kind = spec["type"]?.GetValue<string>();
            var value = kv.Value;
            if (!TypeOk(kind, value))
            {
                problems.Add(kv.Key + " 类型应为 " + kind);
                continue;
            }
            if (spec.ContainsKey("const") && !JsonNode.DeepEquals(spec["const"], value))
                problems.Add(kv.Key + " 必须等于 " + spec["const"]?.ToJsonString());
            if (spec["enum"] is JsonArray enumArr && !enumArr.Any(e => JsonNode.DeepEquals(e, value)))
                problems.Add(kv.Key + " 只能是 " + string.Join(" / ", enumArr.Select(x => x?.ToString() ?? "")));
            if (kind is "integer" or "number")
            {
                var okNum = TryGetDouble(value, out var d);
                if (!okNum) { problems.Add(kv.Key + " 不是有效数字"); continue; }
                if (spec["minimum"] is JsonValue minv && minv.TryGetValue<double>(out var min) && d < min)
                    problems.Add(kv.Key + " 不能小于 " + min);
                if (spec["maximum"] is JsonValue maxv && maxv.TryGetValue<double>(out var max) && d > max)
                    problems.Add(kv.Key + " 不能大于 " + max);
            }
            if (kind == "string" && value is JsonValue sval && sval.TryGetValue<string>(out var s))
            {
                if (spec["minLength"] is JsonValue minlv && minlv.TryGetValue<int>(out var minl) && s.Length < minl)
                    problems.Add(kv.Key + " 长度不足 " + minl);
                if (spec["maxLength"] is JsonValue maxlv && maxlv.TryGetValue<int>(out var maxl) && s.Length > maxl)
                    problems.Add(kv.Key + " 长度超过 " + maxl);
            }
            if (kind == "object" && value is JsonObject obj)
            {
                var extra = spec["additionalProperties"] as JsonObject;
                if (extra?["type"]?.GetValue<string>() == "string")
                {
                    foreach (var p in obj)
                        if (p.Value is not JsonValue pv || !pv.TryGetValue<string>(out _))
                            problems.Add(kv.Key + "." + p.Key + " 必须是字符串");
                }
                foreach (var p in obj)
                    if (HeaderForbidden.Contains(p.Key.Trim().ToLowerInvariant()))
                        problems.Add(kv.Key + " 里不允许出现 " + p.Key + "（契约 §1.1）");
            }
        }

        var host = cfg.Str("api_host").Trim();
        var path = cfg.Str("api_path").Trim();
        if (host.Length > 0 && !Regex.IsMatch(host, @"^https?://[^/\s]+"))
            problems.Add("api_host 应为 http:// 或 https:// 开头的主机地址");
        if (path.Length > 0 && (path.Contains(' ') || !path.StartsWith('/')))
            problems.Add("api_path 应以 / 开头且不含空格");
        if (host.Length > 0 && path.Length == 0)
            problems.Add("api_host 已填但 api_path 为空（OpenAI 兼容一般为 /chat/completions）");
        if (cfg["min_chars"] is not null && cfg["max_chars"] is not null)
        {
            var minC = cfg.Int("min_chars", -1);
            var maxC = cfg.Int("max_chars", -1);
            if (minC >= maxC) problems.Add("min_chars 必须小于 max_chars");
        }
        return problems;
    }

    private static bool TryGetDouble(JsonNode? node, out double d)
    {
        d = 0;
        if (node is not JsonValue v) return false;
        if (v.TryGetValue<double>(out d)) return true;
        if (v.TryGetValue<int>(out var i)) { d = i; return true; }
        if (v.TryGetValue<long>(out var l)) { d = l; return true; }
        return false;
    }

    public static string MaskKey(string? key)
    {
        var k = (key ?? "").Trim();
        if (k.Length == 0) return "";
        if (k.Length <= 8) return k[..Math.Min(2, k.Length)] + "******" + k[^1..];
        return k[..6] + "******" + k[^4..];
    }

    public static Dictionary<string, List<KeyEntry>> NormalizeKeyVault(string? raw, string vendor = "custom", string fallbackKey = "")
    {
        var outMap = new Dictionary<string, List<KeyEntry>>();
        JsonNode? parsed = null;
        if (!string.IsNullOrWhiteSpace(raw))
        {
            try { parsed = JsonNode.Parse(raw); } catch { parsed = null; }
        }
        if (parsed is JsonObject obj)
        {
            foreach (var kv in obj)
            {
                var items = new List<KeyEntry>();
                if (kv.Value is JsonValue sv && sv.TryGetValue<string>(out var single))
                {
                    if (!string.IsNullOrWhiteSpace(single)) items.Add(new KeyEntry { Key = single, Active = true });
                }
                else if (kv.Value is JsonArray arr)
                {
                    foreach (var it in arr)
                    {
                        if (it is JsonValue iv && iv.TryGetValue<string>(out var s))
                        {
                            if (!string.IsNullOrWhiteSpace(s)) items.Add(new KeyEntry { Key = s });
                        }
                        else if (it is JsonObject io)
                        {
                            var k = io.Str("key");
                            if (!string.IsNullOrWhiteSpace(k))
                            {
                                items.Add(new KeyEntry
                                {
                                    Key = k,
                                    Remark = io.Str("remark"),
                                    Active = io.Bool("active"),
                                });
                            }
                        }
                    }
                }
                if (items.Count > 0) outMap[kv.Key] = items;
            }
        }
        var vid = string.IsNullOrWhiteSpace(vendor) ? "custom" : vendor;
        if (!outMap.ContainsKey(vid) && !string.IsNullOrWhiteSpace(fallbackKey))
            outMap[vid] = new List<KeyEntry> { new() { Key = fallbackKey.Trim(), Active = true } };
        foreach (var items in outMap.Values)
        {
            var act = items.FindIndex(x => x.Active);
            var keep = act >= 0 ? act : 0;
            for (int i = 0; i < items.Count; i++) items[i].Active = i == keep;
        }
        return outMap;
    }

    public static string VaultToJsonString(Dictionary<string, List<KeyEntry>> vault)
    {
        var root = new JsonObject();
        foreach (var kv in vault)
        {
            var arr = new JsonArray();
            foreach (var e in kv.Value) arr.Add(e.ToJson());
            root[kv.Key] = arr;
        }
        return JsonSerializer.Serialize(root, AppInfo.Compact);
    }

    public static (JsonObject cfg, List<string> dropped) SanitizeConfig(JsonObject? raw, Action<string>? warn = null)
    {
        var cfg = DefaultConfig();
        var dropped = new List<string>();
        if (raw is not null)
        {
            foreach (var kv in raw)
            {
                if (cfg.ContainsKey(kv.Key)) cfg[kv.Key] = kv.Value?.DeepClone();
                else dropped.Add(kv.Key);
            }
        }
        if (dropped.Count > 0) warn?.Invoke("unknown_config_key " + string.Join(",", dropped));

        if (raw is not null && !raw.ContainsKey("api_host") && !raw.ContainsKey("api_path"))
        {
            var (h0, p0) = ApiSplit(raw.Str("endpoint"));
            cfg["api_host"] = h0;
            cfg["api_path"] = p0;
        }
        if (raw is not null && !raw.ContainsKey("endpoint") && (raw.ContainsKey("api_host") || raw.ContainsKey("api_path")))
            cfg["endpoint"] = ApiCompose(cfg.Str("api_host"), cfg.Str("api_path"));

        var oldKey = cfg.Str("api_key").Trim();
        var vid = cfg.Str("vendor_preset").Trim();
        if (vid.Length == 0) vid = "custom";
        var vaultRaw = raw is not null && raw.ContainsKey("api_key_by_vendor")
            ? cfg.Str("api_key_by_vendor")
            : "{}";
        var vault = NormalizeKeyVault(vaultRaw, vid, oldKey);
        cfg["api_key_by_vendor"] = VaultToJsonString(vault);

        if (cfg.Str("api_host").Trim().Length > 0 || cfg.Str("api_path").Trim().Length > 0)
            cfg["endpoint"] = ApiCompose(cfg.Str("api_host"), cfg.Str("api_path"));
        cfg["candidate_count"] = AppInfo.CandidateCount;
        cfg["schema_version"] = AppInfo.ContractVersion;
        return (cfg, dropped);
    }

    public static void CoerceNumbers(JsonObject cfg)
    {
        foreach (var key in IntKeys)
        {
            if (!cfg.TryGetPropertyValue(key, out var node)) continue;
            if (node is JsonValue v)
            {
                if (v.TryGetValue<bool>(out _)) continue;
                if (v.TryGetValue<double>(out var d) && d == Math.Truncate(d) && !v.TryGetValue<int>(out _))
                {
                    cfg[key] = (int)d;
                }
                else if (v.TryGetValue<string>(out var s) && Regex.IsMatch(s.Trim(), @"^-?\d+$"))
                {
                    if (int.TryParse(s.Trim(), out var i)) cfg[key] = i;
                }
            }
        }
        foreach (var key in FloatKeys)
        {
            if (cfg.TryGetPropertyValue(key, out var node) && node is JsonValue v && v.TryGetValue<string>(out var s))
            {
                if (double.TryParse(s.Trim(), System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var d))
                    cfg[key] = d;
            }
        }
    }

    public static (JsonObject cfg, string path) LoadConfig(string explicitPath = "", Action<string>? warn = null)
    {
        var candidates = new List<string>();
        if (!string.IsNullOrWhiteSpace(explicitPath)) candidates.Add(explicitPath);
        candidates.Add(AppInfo.ConfigPath);
        candidates.Add(AppInfo.LegacyConfigPath);
        foreach (var path in candidates)
        {
            if (string.IsNullOrWhiteSpace(path) || !File.Exists(path)) continue;
            JsonObject? raw;
            try
            {
                raw = JsonNode.Parse(File.ReadAllText(path)) as JsonObject;
                if (raw is null) throw new JsonException("根节点不是对象");
            }
            catch (Exception exc)
            {
                warn?.Invoke("配置文件读取失败 " + Path.GetFileName(path) + "：" + exc.Message);
                continue;
            }
            var (cfg, _) = SanitizeConfig(raw, warn);
            CoerceNumbers(cfg);
            var problems = ValidateConfig(cfg);
            foreach (var item in problems) warn?.Invoke("config_invalid " + item);
            var target = string.IsNullOrWhiteSpace(explicitPath) ? AppInfo.ConfigPath : explicitPath;
            if (!string.Equals(Path.GetFullPath(path), Path.GetFullPath(target), StringComparison.OrdinalIgnoreCase))
            {
                warn?.Invoke("从旧路径迁移配置 " + path + " -> " + target);
                try { SaveConfig(target, cfg); } catch { }
            }
            return (cfg, target);
        }
        var defaults = DefaultConfig();
        CoerceNumbers(defaults);
        return (defaults, string.IsNullOrWhiteSpace(explicitPath) ? AppInfo.ConfigPath : explicitPath);
    }

    private static JsonNode? SortNode(JsonNode? node)
    {
        switch (node)
        {
            case JsonObject obj:
            {
                var sorted = new JsonObject();
                foreach (var kv in obj.OrderBy(k => k.Key, StringComparer.Ordinal))
                    sorted[kv.Key] = SortNode(kv.Value);
                return sorted;
            }
            case JsonArray arr:
            {
                var copy = new JsonArray();
                foreach (var item in arr) copy.Add(SortNode(item));
                return copy;
            }
            default:
                return node?.DeepClone();
        }
    }

    public static string SaveConfig(string path, JsonObject cfg)
    {
        var dir = Path.GetDirectoryName(Path.GetFullPath(path));
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
        var sorted = SortNode(cfg);
        var payload = JsonSerializer.Serialize(sorted, AppInfo.Pretty) + "\n";
        var tmp = path + ".tmp";
        File.WriteAllText(tmp, payload, new UTF8Encoding(false));
        File.Move(tmp, path, true);
        return path;
    }
}
