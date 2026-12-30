using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using MuseWrite.Core;

namespace MuseWrite.SelfTest;

public static class Program
{
    private static readonly List<(string name, bool? ok, string detail)> Checks = new();

    public static int Main(string[] args)
    {
        bool verbose = args.Contains("--verbose");
        try { Console.OutputEncoding = Encoding.UTF8; } catch { }
        if (args.Contains("--version"))
        {
            Console.WriteLine(AppInfo.AppName + " " + AppInfo.Version + "（契约 v" + AppInfo.ContractVersion + "）");
            return 0;
        }
        return Run(verbose);
    }

    private static JsonObject Default()
    {
        var d = Config.DefaultConfig();
        Config.CoerceNumbers(d);
        return d;
    }

    private static JsonObject Clone(JsonObject src) => (JsonObject)src.DeepClone();

    private static void Check(string name, bool ok, string detail = "") => Checks.Add((name, ok, detail));
    private static void Skip(string name, string detail = "") => Checks.Add((name, null, "SKIP: " + detail));

    private static string? Clean(string? text, params (string key, JsonNode? value)[] over)
    {
        var cfg = Default();
        foreach (var (key, value) in over) cfg[key] = value?.DeepClone();
        return Candidates.CleanCandidate(text, cfg);
    }

    private static JsonObject With(JsonObject src, params (string key, JsonNode? value)[] over)
    {
        var c = Clone(src);
        foreach (var (k, v) in over) c[k] = v?.DeepClone();
        return c;
    }

    private static string? FindRepoRoot()
    {
        var cur = AppContext.BaseDirectory;
        for (int i = 0; i < 10 && !string.IsNullOrEmpty(cur); i++)
        {
            if (File.Exists(Path.Combine(cur, "spec", "prompt", "continue_v1.txt"))) return cur;
            var parent = Path.GetDirectoryName(cur);
            if (parent == cur) break;
            cur = parent;
        }
        return null;
    }

    public static int Run(bool verbose)
    {
        Checks.Clear();
        // ---------- 1. 配置骨架 ----------
        var schema = Config.LoadSchema();
        Check("config.schema.json 可加载", schema is not null, AppInfo.FindResource("config.schema.json") ?? "未找到");
        var required = (schema?["required"] as JsonArray)?.Select(x => x?.GetValue<string>() ?? "").Where(x => x.Length > 0).ToHashSet()
                       ?? new HashSet<string>();
        var def = Default();
        Check("配置字段数与契约一致（69）", def.Count == 69, "实际 " + def.Count);
        var defKeys = def.Select(kv => kv.Key).ToHashSet();
        Check("默认字段集合与 schema required 一致", defKeys.SetEquals(required),
            "多出 " + string.Join(",", defKeys.Except(required)) + " 缺少 " + string.Join(",", required.Except(defKeys)));
        var props = schema?["properties"] as JsonObject ?? new JsonObject();
        var mismatch = new List<string>();
        foreach (var kv in def)
        {
            if (props[kv.Key] is JsonObject spec && spec.ContainsKey("default") && !JsonNode.DeepEquals(spec["default"], kv.Value))
                mismatch.Add(kv.Key + " schema=" + spec["default"]?.ToJsonString() + " 代码=" + kv.Value?.ToJsonString());
        }
        Check("默认值与 schema default 完全一致", mismatch.Count == 0, string.Join("; ", mismatch));
        Check("默认配置通过校验", Config.ValidateConfig(def, schema).Count == 0, string.Join("; ", Config.ValidateConfig(def, schema)));

        var bad = With(def, ("temperature", 5));
        Check("温度越界被拦下", Config.ValidateConfig(bad, schema).Any(x => x.Contains("temperature")));
        var bad2 = With(def, ("endpoint", 123));
        Check("endpoint 类型错误被拦下", Config.ValidateConfig(bad2, schema).Any(x => x.Contains("endpoint")));
        var bad3 = With(def, ("request_extra_headers", new JsonObject { ["Authorization"] = "x" }));
        Check("禁止 Authorization 自定义头", Config.ValidateConfig(bad3, schema).Any(x => x.Contains("Authorization")));
        var bad4 = With(def, ("min_chars", 300));
        Check("min_chars >= max_chars 被拦下", Config.ValidateConfig(bad4, schema).Any(x => x.Contains("min_chars")));
        var warns = new List<string>();
        var rawUnknown = new JsonObject { ["schema_version"] = 1, ["unknown_key"] = 1, ["candidate_count"] = 7 };
        var (cfg2, gone) = Config.SanitizeConfig(rawUnknown, m => warns.Add(m));
        Check("未知字段被丢弃并 WARN", gone.Count == 1 && gone[0] == "unknown_key" && warns.Any(x => x.Contains("unknown_key")), string.Join("|", warns));
        Check("candidate_count 强制为 3", cfg2.Int("candidate_count") == 3, cfg2.Int("candidate_count").ToString());

        var tmpdir = Path.Combine(Path.GetTempPath(), "mw-selftest-" + Guid.NewGuid().ToString("N")[..8]);
        Directory.CreateDirectory(tmpdir);
        try
        {
            var target = Path.Combine(tmpdir, "config.json");
            Config.SaveConfig(target, Default());
            var rawBytes = File.ReadAllBytes(target);
            Check("配置写成 UTF-8 无 BOM", rawBytes.Length < 3 || !(rawBytes[0] == 0xEF && rawBytes[1] == 0xBB && rawBytes[2] == 0xBF),
                rawBytes.Length >= 3 ? rawBytes[..3].Select(b => b.ToString("x2")).Aggregate("", (a, b) => a + b) : "");
            var (loaded, used) = Config.LoadConfig(target);
            Check("配置写盘再读回一致", JsonNode.DeepEquals(loaded, Default()), used);
            Check("配置路径在 %LOCALAPPDATA%\\MuseWrite", AppInfo.ConfigPath.EndsWith(Path.Combine(AppInfo.AppId, "config.json")), AppInfo.ConfigPath);

            // ---------- 2. 提示词包 ----------
            var pack = Prompt.LoadPack();
            var styleNames = pack.StyleNames().OrderBy(x => x, StringComparer.Ordinal).ToList();
            var expected = new[] { "action", "ancient", "atmosphere", "default", "dialogue", "suspense" };
            Check("提示词包 6 个风格", styleNames.SequenceEqual(expected), string.Join(",", styleNames));
            Check("提示词包 meta.candidate_count=3", pack.Meta.TryGetValue("candidate_count", out var mcc) && mcc == "3", mcc ?? "");
            var messages = Prompt.RenderMessages(pack, new PromptOptions
            {
                Context = "他推开门，屋里的灯还亮着。", Style = "default", N = 3, SystemExtra = "别用网络流行语",
            });
            Check("渲染后没有残留占位符", !messages.System.Contains("{{") && !messages.User.Contains("{{"));
            Check("system 带上作者偏好", messages.System.Contains("【作者偏好】") && messages.System.Contains("别用网络流行语"));
            Check("user 带上上文", messages.User.Contains("他推开门，屋里的灯还亮着。") && !messages.User.Contains("{{N}}"));
            var single = Prompt.RenderMessages(pack, new PromptOptions
            {
                Context = "他推开门。", Style = "action", Single = true,
                Avoid = new List<string> { "甲", "乙" }, CustomPrompt = "这次想写打斗",
            });
            Check("single 模板替换 AVOID", single.User.Contains("甲 / 乙") && !single.User.Contains("{{AVOID}}"));
            Check("自定义提示追加到 user 末尾", single.User.TrimEnd().EndsWith("这次想写打斗"), single.User[^Math.Min(30, single.User.Length)..]);
            try
            {
                Prompt.RenderMessages(pack, new PromptOptions { Context = "x", Style = "not-exist" });
                Check("未知风格抛 MW-E100", false);
            }
            catch (MWException exc)
            {
                Check("未知风格抛 MW-E100", exc.Code == "MW-E100", exc.Code);
            }
            var resCopy = AppInfo.FindResource("prompt", "continue_v1.txt");
            var repo = FindRepoRoot();
            if (resCopy is not null && repo is not null)
            {
                var a = Convert.ToHexString(SHA256.HashData(File.ReadAllBytes(resCopy)));
                var b = Convert.ToHexString(SHA256.HashData(File.ReadAllBytes(Path.Combine(repo, "spec", "prompt", "continue_v1.txt"))));
                Check("pc/resources 提示词与 spec 真源一致", a == b, a[..12] + " vs " + b[..12]);
            }
            else Check("pc/resources 提示词与 spec 真源一致", false, "缺文件 " + resCopy);

            // ---------- 3. 响应解析 ----------
            var fenced = "```json\n[\"他推开门，屋里的灯还亮着。\", \"门外的雨声忽然大了。\", \"桌上的茶已经凉透。\"]\n```";
            var texts = Candidates.ExtractCandidateTexts(fenced);
            Check("解析去 markdown 围栏", texts.Count == 3 && texts[0].StartsWith("他推开门"), string.Join(",", texts));
            var obj = Candidates.ExtractCandidateTexts("[{\"text\":\"他推开门，屋里的灯还亮着。\"},{\"text\":\"门外的雨声忽然大了。\"}]");
            Check("解析对象数组取 text", obj.SequenceEqual(new[] { "他推开门，屋里的灯还亮着。", "门外的雨声忽然大了。" }), string.Join(",", obj));
            var byLine = Candidates.ExtractCandidateTexts("1. 他推开门，屋里的灯还亮着。\n2. 门外的雨声忽然大了。");
            Check("解析逐行兜底", byLine.Count == 2, string.Join(",", byLine));
            var singleBlock = Candidates.ExtractCandidateTexts("他推开门，屋里的灯还亮着。门外的雨声忽然大了。");
            Check("解析整段兜底", singleBlock.SequenceEqual(new[] { "他推开门，屋里的灯还亮着。门外的雨声忽然大了。" }), string.Join(",", singleBlock));

            // ---------- 4. 清洗 C1..C9 ----------
            Check("C1 去零宽与 CRLF", Clean("\u200b他推开门，屋里的灯还亮着。\r\n") == "他推开门，屋里的灯还亮着。");
            Check("C2 去序号 1.", Clean("1. 他推开门，屋里的灯还亮着。") == "他推开门，屋里的灯还亮着。");
            Check("C2 去序号 候选2：", Clean("候选2：他推开门，屋里的灯还亮着。") == "他推开门，屋里的灯还亮着。");
            Check("C2 去圈号 ②", Clean("②他推开门，屋里的灯还亮着。") == "他推开门，屋里的灯还亮着。");
            Check("C3 去成对中文引号", Clean("“他推开门，屋里的灯还亮着。”") == "他推开门，屋里的灯还亮着。");
            Check("C3 去《》", Clean("《他推开门，屋里的灯还亮着。》") == "他推开门，屋里的灯还亮着。");
            Check("C4 去解释前缀 续写：", Clean("续写：他推开门，屋里的灯还亮着。") == "他推开门，屋里的灯还亮着。");
            Check("C5 去尾部括号注", Clean("他推开门，屋里的灯还亮着。（完）") == "他推开门，屋里的灯还亮着。");
            Check("C5 去重复标点", Clean("他推开门，屋里的灯还亮着。。") == "他推开门，屋里的灯还亮着。");
            var c6 = Clean("他推门。灯亮着。雨下了。茶凉了。");
            Check("C6 超句数截断", c6 == "他推门。灯亮着。雨下了。", c6 ?? "");
            Check("C7 低于最短字数丢弃", Clean("他推门。") is null, Clean("他推门。") ?? "null");
            var longText = string.Concat(Enumerable.Repeat("他推开门，屋里的灯还亮着，桌上摊着没写完的稿子，窗外的雨把玻璃敲得噼啪响，屋角的水壶还在冒气，", 4));
            var trimmed = Clean(longText, ("max_chars", 60));
            Check("C7 超长按句截断且不超上限", trimmed is not null && trimmed.Length <= 60, (trimmed?.Length ?? -1).ToString());
            Check("C9 纯标点丢弃", Clean("。。。！！！") is null);
            Check("C9 空白丢弃", Clean("    ") is null);
            var overlap = Candidates.StripContextOverlap("屋里的灯还亮着。他抬手关掉。", "他推开门，屋里的灯还亮着。");
            Check("C8 裁掉与上文重叠的开头", overlap == "他抬手关掉。", overlap);
            var shortOverlap = Candidates.StripContextOverlap("嘿嘿。他咧嘴笑了。", "嘿嘿");
            Check("C8 短上文重叠也裁掉并清理标点", shortOverlap == "他咧嘴笑了。", shortOverlap);
            var arrayWrap = Candidates.CleanCandidate("[\"嘿，他把纸团揉得更紧了。\"]", Default());
            Check("C5 剥掉 JSON 方括号与引号", arrayWrap == "嘿，他把纸团揉得更紧了。", arrayWrap ?? "null");

            // ---------- 5. 去重 ----------
            var dl = Candidates.DedupeList(new[] { "他推开门。", "他推开门。" });
            Check("去重：完全相同只留一条", dl.SequenceEqual(new[] { "他推开门。" }), string.Join("|", dl));
            var dl2 = Candidates.DedupeList(new[] { "他推开门，屋里的灯还亮着。", "他推开门，屋里的灯还亮着。桌上的茶凉了。" });
            Check("去重：前缀更短的被替换成长句", dl2.SequenceEqual(new[] { "他推开门，屋里的灯还亮着。桌上的茶凉了。" }), string.Join("|", dl2));
            var built = Candidates.BuildCandidates(new[] { "他推开门，屋里的灯还亮着。", "他推开门，屋里的灯还亮着。" }, Default(), "");
            Check("build_candidates 去重生效", built.Count == 1, string.Join("|", built));

            // ---------- 6. 降级链 ----------
            var cfg0 = Default();
            var ctx = new GenerationContext { Context = "他推开门，屋里的灯还亮着。他站在门口没动。", Style = "default" };
            var three = "[\"他抬手把窗推开一条缝。\",\"门外的雨声忽然大了。\",\"桌上的茶已经凉透。\"]";
            JsonArray? seenMessages = null;
            double seenTemp = -1;
            var res = ApiClient.GenerateWithFallback(pack, cfg0, ctx, (msgs, temp) =>
            {
                seenMessages = msgs;
                seenTemp = temp;
                return three;
            });
            Check("发给模型的消息是 role/content 列表", seenMessages is not null &&
                seenMessages.Count == 2 &&
                seenMessages[0]?["role"]?.GetValue<string>() == "system" &&
                seenMessages[1]?["role"]?.GetValue<string>() == "user",
                seenMessages?.ToJsonString()?[..Math.Min(120, seenMessages.ToJsonString().Length)] ?? "null");
            Check("system 消息非空且含硬性要求", seenMessages is not null && seenMessages[0]?["content"]?.GetValue<string>().Contains("恰好 3 条") == true,
                seenMessages?.ToJsonString()?[..Math.Min(80, seenMessages.ToJsonString().Length)] ?? "");
            Check("user 消息带上文", seenMessages is not null && seenMessages[1]?["content"]?.GetValue<string>().Contains("他站在门口没动") == true);
            Check("请求 temperature 透传", Math.Abs(seenTemp - 0.9) < 1e-9, seenTemp.ToString());
            Check("① 一次成功 level=0", res.Ok && res.DegradeLevel == 0 && !res.Degraded, res.DegradeLevel.ToString());
            Check("① 恰好 3 条候选", res.Candidates.Count == 3, res.Candidates.Count.ToString());
            Check("① source=model", res.Candidates.All(c => c.Source == "model"));
            Check("① 候选 id 连续 0/1/2", res.Candidates.Select(c => c.Id).SequenceEqual(new[] { 0, 1, 2 }),
                string.Join("/", res.Candidates.Select(c => c.Id)));

            var seq = new[] { "[\"他抬手把窗推开一条缝。\"]", "[\"门外的雨声忽然大了。\",\"桌上的茶已经凉透。\",\"他把外套挂到椅背上。\"]" };
            int st = 0;
            res = ApiClient.GenerateWithFallback(pack, cfg0, ctx, (_, _) => seq[Math.Min(st++, seq.Length - 1)]);
            Check("② 不够 3 条触发整包重试 level=1", res.Ok && res.DegradeLevel == 1 && res.Degraded, res.DegradeLevel.ToString());
            Check("② 重试后满 3 条", res.Candidates.Count == 3);

            var seq2 = new[]
            {
                "[\"他抬手把窗推开一条缝。\",\"门外的雨声忽然大了。\"]",
                "[\"他抬手把窗推开一条缝。\",\"门外的雨声忽然大了。\"]",
                "[\"桌上的茶已经凉透。\"]",
            };
            int st2 = 0;
            res = ApiClient.GenerateWithFallback(pack, cfg0, ctx, (_, _) => seq2[Math.Min(st2++, seq2.Length - 1)]);
            Check("③ 并发补足 level=2", res.Ok && res.DegradeLevel == 2, res.DegradeLevel.ToString());
            Check("③ 补足后满 3 条", res.Candidates.Count == 3);
            Check("③ 补足来源标记 fill", res.Candidates.Any(c => c.Source == "fill"), string.Join("/", res.Candidates.Select(c => c.Source)));

            var cfgFallback = With(cfg0, ("local_fallback", true), ("degrade_parallel_fill", false), ("degrade_retry_n", 0));
            res = ApiClient.GenerateWithFallback(pack, cfgFallback, ctx, (_, _) => "[\"他抬手把窗推开一条缝。\"]");
            Check("④ 内置兜底 level=3", res.Ok && res.DegradeLevel == 3, res.DegradeLevel.ToString());
            Check("④ 兜底来源标记 local", res.Candidates.Any(c => c.Source == "local"), string.Join("/", res.Candidates.Select(c => c.Source)));
            var cfgNo = With(cfgFallback, ("local_fallback", false));
            res = ApiClient.GenerateWithFallback(pack, cfgNo, ctx, (_, _) => "[\"他抬手把窗推开一条缝。\"]");
            Check("④ 关掉兜底报 MW-E121", !res.Ok && res.Code == "MW-E121", res.Code);
            Check("④ MW-E121 带 partial", res.Partial.Count == 1, res.Partial.Count.ToString());
            Check("④ MW-E121 文案带条数", res.MessageZh.Contains("1"), res.MessageZh);

            int calls = 0;
            res = ApiClient.GenerateWithFallback(pack, cfg0, ctx, (_, _) =>
            {
                calls++;
                throw new MWException("MW-E101", "", new Dictionary<string, string> { ["endpoint"] = "http://x" });
            });
            Check("硬错误直接失败不降级", !res.Ok && res.Code == "MW-E101" && calls == 1, res.Code + " calls=" + calls);
            Check("硬错误文案是中文", res.MessageZh.Contains("连不上"), res.MessageZh);

            // ---------- 7. 错误码 ----------
            var catalog = ErrorCatalog.Load();
            var needed = new[]
            {
                "MW-E100", "MW-E101", "MW-E102", "MW-E103", "MW-E104", "MW-E105", "MW-E110",
                "MW-E111", "MW-E112", "MW-E120", "MW-E121", "MW-E122", "MW-E130", "MW-E131",
                "MW-E132", "MW-E140", "MW-E141", "MW-E142", "MW-E150", "MW-E151", "MW-E160",
                "MW-E170", "MW-E999",
            };
            var missing = needed.Where(c => !catalog.ContainsKey(c)).ToList();
            Check("错误码表齐全", missing.Count == 0, "缺 " + string.Join(",", missing));
            Check("错误码占位符可替换", ErrorCatalog.ErrorText("MW-E101", new Dictionary<string, string> { ["endpoint"] = "http://y" }).Contains("http://y"),
                ErrorCatalog.ErrorText("MW-E101", new Dictionary<string, string> { ["endpoint"] = "http://y" }));
            Check("未知错误码有兜底文案", ErrorCatalog.ErrorText("MW-E777").Contains("MW-E777"), ErrorCatalog.ErrorText("MW-E777"));

            // ---------- 8. 日志打码 ----------
            var logCfg = With(Default(), ("log_dir", Path.Combine(tmpdir, "logs")), ("log_level", "debug"));
            var logger = new MwLogger(logCfg);
            logger.AddSecret("sk-selftest-123456");
            logger.Info("selftest", "Authorization: Bearer sk-selftest-123456 api_key=sk-selftest-123456");
            logger.Warn("selftest", "token: abcdef123456");
            var logFiles = Directory.Exists(logCfg.Str("log_dir")) ? Directory.GetFiles(logCfg.Str("log_dir")) : Array.Empty<string>();
            var content = string.Concat(logFiles.Select(File.ReadAllText));
            Check("日志文件已落盘", logFiles.Length > 0, string.Join(",", logFiles));
            Check("日志里没有明文密钥", !content.Contains("sk-selftest-123456"), content[..Math.Min(120, content.Length)]);
            Check("日志密钥被替换成 ***", content.Contains("***"), content[..Math.Min(120, content.Length)]);
            var brief = new MwLogger(With(logCfg, ("log_context", false))).ContextBrief(new string('甲', 50));
            Check("log_context=false 只记前 20 字与长度", brief.Contains("ctx_chars=50") && !brief.Contains(new string('甲', 21)), brief);

            // ---------- 9. 热键解析 ----------
            var (mods, vk) = Hotkeys.ParseHotkey("Ctrl+Alt+Space");
            Check("解析 Ctrl+Alt+Space", vk == 0x20 && (mods & Hotkeys.ModControl) != 0 && (mods & Hotkeys.ModAlt) != 0 && (mods & Hotkeys.ModNoRepeat) != 0,
                mods.ToString("x") + " " + vk.ToString("x"));
            var (mods2, vk2) = Hotkeys.ParseHotkey("Ctrl+Shift+F5");
            Check("解析 Ctrl+Shift+F5", vk2 == 0x74 && (mods2 & Hotkeys.ModShift) != 0, vk2.ToString("x"));
            Check("解析 Ctrl+Alt+1", Hotkeys.ParseHotkey("Ctrl+Alt+1").vk == 0x31);
            var (m3, v3) = Hotkeys.ParseHotkey("Ctrl+Alt+1");
            Check("热键格式化回环", Hotkeys.FormatHotkey(m3, v3) == "Ctrl+Alt+1", Hotkeys.FormatHotkey(m3, v3));
            foreach (var key in new[] { "hotkey_generate", "hotkey_insert_1", "hotkey_insert_2", "hotkey_insert_3" })
            {
                bool ok;
                try { Hotkeys.ParseHotkey(Default().Str(key)); ok = true; } catch { ok = false; }
                Check("默认热键可解析：" + key, ok, Default().Str(key));
            }
            try { Hotkeys.ParseHotkey("Space"); Check("无修饰键被拒", false); }
            catch { Check("无修饰键被拒", true); }
            try { Hotkeys.ParseHotkey("Ctrl+Alt+AB"); Check("非法的键名被拒", false); }
            catch { Check("非法的键名被拒", true); }

            // ---------- 10. 端点 / 请求体 ----------
            var sampleEp = With(Default(), ("endpoint", "http://127.0.0.1:8080/v1/chat/completions"), ("api_host", ""), ("api_path", ""));
            Check("自定义默认 API 主机/路径/地址均为空",
                def.Str("vendor_preset") == "custom" && def.Str("api_host") == "" && def.Str("api_path") == "" && def.Str("endpoint") == "");
            Check("示例 endpoint 合法", ApiClient.ValidateEndpoint(sampleEp) == sampleEp.Str("endpoint"));
            Check("API 主机空路径自动补全 /chat/completions", Config.ApiCompose("https://api.deepseek.com", "") == "https://api.deepseek.com/chat/completions");
            Check("粘贴完整地址自动拆分为主机+路径", Config.ApiSplit("https://api.deepseek.com/v1/chat/completions") == ("https://api.deepseek.com/v1", "/chat/completions"));
            var (mig, _) = Config.SanitizeConfig(new JsonObject { ["endpoint"] = "https://api.deepseek.com/v1/chat/completions", ["api_key"] = "" });
            Check("旧配置迁移拆出主机与路径", mig.Str("api_host") == "https://api.deepseek.com/v1" && mig.Str("api_path") == "/chat/completions" &&
                mig.Str("endpoint") == "https://api.deepseek.com/v1/chat/completions");
            try { ApiClient.ValidateEndpoint(With(Default(), ("endpoint", "ftp://x/y"))); Check("非 http(s) 被拒 MW-E105", false); }
            catch (MWException exc) { Check("非 http(s) 被拒 MW-E105", exc.Code == "MW-E105", exc.Code); }
            try { ApiClient.ValidateEndpoint(With(Default(), ("endpoint", "http://127.0.0.1:8080/"))); Check("缺路径被拒 MW-E104", false); }
            catch (MWException exc) { Check("缺路径被拒 MW-E104", exc.Code == "MW-E104", exc.Code); }
            try
            {
                ApiClient.ValidateEndpoint(With(Default(), ("endpoint", "http://10.0.0.9/v1/chat/completions"), ("allow_insecure_http", false)));
                Check("allow_insecure_http=false 拦下非环回 http", false);
            }
            catch (MWException exc) { Check("allow_insecure_http=false 拦下非环回 http", exc.Code == "MW-E105", exc.Code); }
            Check("环回 http 永远允许", ApiClient.ValidateEndpoint(With(Default(), ("endpoint", "http://127.0.0.1:8081/v1/chat/completions"), ("allow_insecure_http", false))).EndsWith("/v1/chat/completions"));
            Check("models_url 推导", ApiClient.ModelsUrl(sampleEp) == "http://127.0.0.1:8080/v1/models", ApiClient.ModelsUrl(sampleEp));
            Check("models_url 8081 思考端口", ApiClient.ModelsUrl(With(Default(), ("endpoint", "http://127.0.0.1:8081/v1/chat/completions"))) == "http://127.0.0.1:8081/v1/models",
                ApiClient.ModelsUrl(With(Default(), ("endpoint", "http://127.0.0.1:8081/v1/chat/completions"))));
            Check("密钥直接用配置里那把", ApiClient.ResolveApiKey(With(Default(), ("api_key", "sk-cfg"))) == "sk-cfg");
            Check("密钥留空则不发送", ApiClient.ResolveApiKey(With(Default(), ("api_key", ""))) == "");
            var headers = ApiClient.BuildHeaders(With(Default(), ("request_extra_headers", new JsonObject { ["X-Api-Key"] = "abc", ["Authorization"] = "bad" })), "sk-1");
            Check("请求头带 Bearer", headers.TryGetValue("Authorization", out var authH) && authH == "Bearer sk-1", authH ?? "");
            Check("追加请求头生效", headers.TryGetValue("X-Api-Key", out var xapi) && xapi == "abc");
            Check("追加头覆盖不了 Authorization", headers.TryGetValue("Authorization", out var authH2) && !authH2.Contains("bad"), authH2 ?? "");
            var body = ApiClient.BuildBody(Default(), Prompt.BuildMessages(messages), 0.9);
            Check("请求体 n=1 stream=false", body["n"]?.GetValue<int>() == 1 && body["stream"]?.GetValue<bool>() == false);
            Check("请求体字段齐全", new[] { "model", "messages", "temperature", "top_p", "max_tokens" }.All(k => body.ContainsKey(k)),
                string.Join(",", body.Select(kv => kv.Key)));
            Check("请求体 max_tokens=220", body["max_tokens"]?.GetValue<int>() == 220, body["max_tokens"]?.ToJsonString() ?? "");
            Check("思考默认关闭：enable_thinking=false",
                body["enable_thinking"] is JsonValue ev && ev.TryGetValue<bool>(out var eb) && !eb && !body.ContainsKey("thinking_budget"),
                string.Join(",", body.Select(kv => kv.Key)));
            var low = ApiClient.BuildThinkingFields(With(def, ("thinking_effort", "low")));
            Check("思考低档预算 1024", low["enable_thinking"]?.GetValue<bool>() == true && low["thinking_budget"]?.GetValue<int>() == 1024, low.ToJsonString());
            var med = ApiClient.BuildThinkingFields(With(def, ("thinking_effort", "medium")));
            Check("思考中档预算 4096", med["enable_thinking"]?.GetValue<bool>() == true && med["thinking_budget"]?.GetValue<int>() == 4096, med.ToJsonString());
            var high = ApiClient.BuildThinkingFields(With(def, ("thinking_effort", "high")));
            Check("思考高档预算 8192", high["enable_thinking"]?.GetValue<bool>() == true && high["thinking_budget"]?.GetValue<int>() == 8192, high.ToJsonString());
            var oa = ApiClient.BuildThinkingFields(With(def, ("model", "gpt-5.1"), ("thinking_effort", "high")));
            Check("OpenAI reasoning_effort 映射", oa["reasoning_effort"]?.GetValue<string>() == "high" && oa.Count == 1, oa.ToJsonString());
            var ds = ApiClient.BuildThinkingFields(With(def, ("model", "deepseek-chat"), ("thinking_effort", "off")));
            Check("DeepSeek thinking 开关", ds["thinking"]?["type"]?.GetValue<string>() == "disabled", ds.ToJsonString());

            // ---------- 11. 上文裁剪 / 悬浮窗定位 ----------
            Check("上文按字数截断", Prompt.TrimContext("第一句。第二句。第三句。", 8).Length <= 8, Prompt.TrimContext("第一句。第二句。第三句。", 8));
            Check("上文对齐到整句开头", Prompt.TrimContext("第一句。第二句。第三句。", 8) == "第二句。第三句。", Prompt.TrimContext("第一句。第二句。第三句。", 8));
            Check("截断处半句被丢掉", Prompt.TrimContext("他推开门，屋里的灯还亮着。他抬手关掉。", 14) == "他抬手关掉。", Prompt.TrimContext("他推开门，屋里的灯还亮着。他抬手关掉。", 14));
            Check("没超长就不裁剪", Prompt.TrimContext("第三句。", 100) == "第三句。", Prompt.TrimContext("第三句。", 100));
            Check("上文不足 4 字会被判空", Prompt.TrimContext("。", 100).Length < 4);
            var area = (0, 0, 1920, 1040);
            var pos = DesktopMath.OverlayPosition("cursor", 560, 300, area, (1919, 1039));
            Check("光标贴边时悬浮窗回到屏内", 8 <= pos.x && pos.x <= 1920 - 560 - 8 && 8 <= pos.y && pos.y <= 1040 - 300 - 8, pos.ToString());
            var pos2 = DesktopMath.OverlayPosition("tray", 560, 300, area);
            Check("tray 锚点贴右下角", pos2.x == 1920 - 560 - 24 && pos2.y == 1040 - 300 - 24, pos2.ToString());
            Check("clamp 不越界", DesktopMath.ClampToWorkArea(-50, -50, 400, 200, area) == (8, 8), DesktopMath.ClampToWorkArea(-50, -50, 400, 200, area).ToString());

            // ---------- 11.5 查错结果解析 / 类型归一 ----------
            var parsed = Proofreader.ParseIssues("```json\n[{\"type\":\"typo\",\"quote\":\"屋里的灯\",\"suggest\":\"屋内的灯\",\"reason\":\"用字\"},{\"type\":\"logic\",\"quote\":\"他站在门口\",\"suggest\":\"与后文矛盾\",\"reason\":\"逻辑\"},{\"type\":\"typo\",\"quote\":\"屋里的灯\",\"suggest\":\"重复\",\"reason\":\"重复项\"},{\"type\":\"typo\",\"quote\":\"\",\"suggest\":\"空\"}]\n```");
            Check("查错 JSON 解析出 2 条", parsed is not null && parsed.Count == 2, parsed is null ? "null" : parsed.Count.ToString());
            Check("查错解析按 type|quote 去重", parsed is not null && parsed.Count(p => p.Quote == "屋里的灯") == 1);
            Check("查错解析保留 typo/logic 类型", parsed is not null && parsed[0].Type == "typo" && parsed[1].Type == "logic" && parsed[1].Quote == "他站在门口");
            var emptyParsed = Proofreader.ParseIssues("<think>x</think>[]");
            Check("查错 [] 解析为 0 条", emptyParsed is not null && emptyParsed.Count == 0);
            Check("查错非 JSON 返回 null 而不是 0 条", Proofreader.ParseIssues("我不是 JSON") is null);
            Check("查错类型归一", Proofreader.NormalizeType("逻辑矛盾") == "logic" && Proofreader.NormalizeType("错别字") == "typo" && Proofreader.NormalizeType("LOGIC") == "logic");

            // ---------- 12. Win32 结构体 / 剪贴板 / 热键 API ----------
            if (Win32.IsWindows)
            {
                var expectedInput = Environment.Is64BitProcess ? 40 : 28;
                Check("INPUT 结构体尺寸正确", Marshal.SizeOf<Win32.INPUT>() == expectedInput, Marshal.SizeOf<Win32.INPUT>().ToString());
                var original = Win32.ClipboardGetText();
                var marker = "MuseWrite自检-" + Guid.NewGuid().ToString("N")[..8];
                var okWrite = Win32.ClipboardSetText(marker);
                var readBack = Win32.ClipboardGetText();
                if (!okWrite && string.IsNullOrEmpty(readBack)) Skip("剪贴板写入/读回一致", "剪贴板被其他程序占用（OpenClipboard 失败）");
                else Check("剪贴板写入/读回一致", okWrite && readBack == marker, readBack[..Math.Min(40, readBack.Length)]);
                if (!string.IsNullOrEmpty(original)) Win32.ClipboardSetText(original);
                bool hotkeyOk = false;
                try
                {
                    var (m3h, v3h) = Hotkeys.ParseHotkey("Ctrl+Alt+Shift+F13");
                    hotkeyOk = Win32.RegisterHotKey(IntPtr.Zero, 990001, (uint)m3h, (uint)v3h);
                    var err = Marshal.GetLastWin32Error();
                    if (hotkeyOk) Win32.UnregisterHotKey(IntPtr.Zero, 990001);
                    else hotkeyOk = err == 1409;
                }
                catch { hotkeyOk = false; }
                Check("RegisterHotKey API 可用", hotkeyOk);
                var info = Win32.GetGuiThreadInfo();
                Check("GetGUIThreadInfo 可调用", info is null || info.Value.cbSize > 0);
                var wa = Win32.WorkArea();
                Check("work_area 合理", 0 <= wa.right && wa.right <= 20000, wa.ToString());
            }
            else
            {
                Check("Win32 结构体（非 Windows 跳过）", true, "skip");
            }

            // ---------- 13. 汇总 ----------
            int passed = Checks.Count(c => c.ok == true);
            int skipped = Checks.Count(c => c.ok is null);
            int failed = Checks.Count(c => c.ok == false);
            Console.WriteLine("灵感续 PC 端自检 · 契约 v" + AppInfo.ContractVersion + " · " + AppInfo.AppName + " " + AppInfo.Version);
            Console.WriteLine(new string('=', 68));
            foreach (var (name, ok, detail) in Checks)
            {
                if (ok is null) Console.WriteLine("SKIP  " + name + (detail.Length > 0 ? "    [" + detail + "]" : ""));
                else if (ok == true && !verbose) Console.WriteLine("PASS  " + name);
                else if (ok == true) Console.WriteLine("PASS  " + name + (detail.Length > 0 ? "    [" + detail + "]" : ""));
                else Console.WriteLine("FAIL  " + name + (detail.Length > 0 ? "    [" + detail + "]" : ""));
            }
            Console.WriteLine(new string('=', 68));
            Console.WriteLine("通过 " + passed + " 项 / 跳过 " + skipped + " 项 / 失败 " + failed + " 项 / 共 " + Checks.Count + " 项");
            return failed == 0 ? 0 : 1;
        }
        finally
        {
            try { Directory.Delete(tmpdir, true); } catch { }
        }
    }
}
