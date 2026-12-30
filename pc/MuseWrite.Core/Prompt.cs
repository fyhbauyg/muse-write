using System.IO.Compression;
using System.Net;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace MuseWrite.Core;

public sealed class PromptPack
{
    public Dictionary<string, string> Meta { get; } = new();
    public Dictionary<string, string> Sections { get; } = new();

    public IEnumerable<string> StyleNames() =>
        Sections.Keys.Where(k => k.StartsWith("style.", StringComparison.Ordinal)).Select(k => k[6..]);

    public string? StyleText(string? name) =>
        Sections.TryGetValue("style." + (name ?? "default"), out var text) ? text : null;
}

public sealed class PromptOptions
{
    public string Context { get; set; } = "";
    public string Style { get; set; } = "default";
    public int N { get; set; } = AppInfo.CandidateCount;
    public bool Single { get; set; }
    public string SystemExtra { get; set; } = "";
    public List<string> Avoid { get; set; } = new();
    public string CustomPrompt { get; set; } = "";
}

public sealed class RenderedPrompt
{
    public string System { get; set; } = "";
    public string User { get; set; } = "";
    public string Style { get; set; } = "default";
}

public static class Prompt
{
    public static readonly Dictionary<string, string> PersonLabels = new()
    {
        ["auto"] = "自动（跟随文风预设）",
        ["third_objective"] = "第三人称客观（只写外部动作，不写任何人的心理）",
        ["third_limited"] = "第三人称限知（只写主角看到听到的）",
        ["third_omniscient"] = "第三人称全知（其他人物的心思也能写）",
        ["first"] = "第一人称「我」",
        ["second"] = "第二人称「你」",
    };
    public static readonly Dictionary<string, string> PsychLabels = new()
    {
        ["auto"] = "自动（跟随文风预设）",
        ["none"] = "不写心理（只用动作、环境、对话推进）",
        ["light"] = "少量心理（点到为止）",
        ["free"] = "心理自由（可以大段内心独白）",
    };
    public static readonly Dictionary<string, string> ContextSourceLabels = new()
    {
        ["auto"] = "自动：按优先级顺序取第一个有文字的来源",
        ["accessibility"] = "只要输入框（选区或整段文字）",
        ["screen"] = "只要屏幕文字（无障碍整屏，Android）",
        ["clipboard"] = "只要剪贴板（先复制再生成）",
        ["file"] = "只要文件（下面选的那个）",
        ["vision"] = "只要图片识别（视觉模型 OCR，Android）",
    };
    public static readonly string[] PcContextSources = { "auto", "accessibility", "clipboard", "file" };
    public static readonly Dictionary<string, string> ThinkingEffortLabels = new()
    {
        ["off"] = "关闭（默认，不思考）",
        ["low"] = "低（思考预算 1024）",
        ["medium"] = "中（思考预算 4096）",
        ["high"] = "高（思考预算 8192）",
    };
    public static readonly Dictionary<string, string> ThinkingApiLabels = new()
    {
        ["auto"] = "自动（按模型名识别）",
        ["qwen"] = "Qwen3.x / Qwen3.5（enable_thinking + thinking_budget）",
        ["openai"] = "OpenAI 系（reasoning_effort）",
        ["deepseek"] = "DeepSeek（thinking；V4 加 reasoning_effort）",
        ["openrouter"] = "OpenRouter（reasoning）",
        ["none"] = "不发送思考参数",
    };
    public static readonly Dictionary<string, Dictionary<string, string>> EnumLabels = new()
    {
        ["person_view"] = PersonLabels,
        ["psych"] = PsychLabels,
        ["context_source"] = ContextSourceLabels,
        ["thinking_effort"] = ThinkingEffortLabels,
        ["thinking_api"] = ThinkingApiLabels,
    };
    public static readonly Dictionary<string, string> StyleLabelsZh = new()
    {
        ["default"] = "默认文风", ["action"] = "动作", ["atmosphere"] = "氛围",
        ["dialogue"] = "对话", ["suspense"] = "悬疑", ["ancient"] = "古风",
    };
    public static readonly Dictionary<string, string> StyleKeyByLabel =
        StyleLabelsZh.ToDictionary(kv => kv.Value, kv => kv.Key);

    private static readonly string[] StylePsychWords =
    {
        "心想", "觉得", "感到", "意识到", "心里", "情绪", "思绪", "记得", "似乎", "仿佛",
        "难过", "开心", "愤怒", "害怕", "犹豫", "沉默", "怔", "恍惚",
    };
    private static readonly string[] StyleDialogueMarks = { "“", "「", "『", "\"" };

    private static readonly Regex SectionRe = new(@"^\[([^\]]+)\]\s*$", RegexOptions.Compiled);
    private static readonly Regex MetaRe = new(@"^([a-z_]+)\s*=\s*(.*)$", RegexOptions.Compiled);
    private static readonly Regex CommentRe = new(@"^\s*#", RegexOptions.Compiled);
    private static readonly Regex SentenceRe = new(@"[。！？…\n]", RegexOptions.Compiled);
    private static readonly Regex TabRe = new(@"<w:tab[^>]*/>", RegexOptions.Compiled);
    private static readonly Regex TagRe = new(@"<[^>]+>", RegexOptions.Compiled);

    public static PromptPack ParsePack(string text)
    {
        var pack = new PromptPack();
        string? cur = null;
        var buf = new List<string>();

        void Flush()
        {
            if (cur is null) return;
            var body = string.Join("\n", buf).TrimStart('\n').TrimEnd();
            if (cur == "meta")
            {
                foreach (var line in body.Split('\n'))
                {
                    var m = MetaRe.Match(line.Trim());
                    if (m.Success) pack.Meta[m.Groups[1].Value] = m.Groups[2].Value;
                }
            }
            else pack.Sections[cur] = body;
            buf.Clear();
        }

        foreach (var raw in (text ?? "").Split('\n'))
        {
            var line = raw.TrimEnd('\r');
            if (CommentRe.IsMatch(line)) continue;
            var m = SectionRe.Match(line);
            if (m.Success)
            {
                Flush();
                cur = m.Groups[1].Value.Trim();
                continue;
            }
            if (cur is not null) buf.Add(line);
        }
        Flush();
        return pack;
    }

    public static PromptPack LoadPack(string path = "")
    {
        if (!string.IsNullOrWhiteSpace(path) && File.Exists(path))
            return ParsePack(File.ReadAllText(path));
        var text = AppInfo.ReadResourceText("prompt", "continue_v1.txt");
        if (text is null)
            throw new FileNotFoundException("找不到提示词包 continue_v1.txt（应在 pc/resources/prompt/ 或 spec/prompt/）");
        return ParsePack(text);
    }

    public static string StyleLabelZh(string? key)
    {
        var k = string.IsNullOrWhiteSpace(key) ? "default" : key!;
        return StyleLabelsZh.TryGetValue(k, out var v) ? v : k;
    }

    public static string PersonHint(string? v) => (v ?? "auto") switch
    {
        "third_objective" => "第三人称客观（摄像机视角）：像摄影机一样只写外部可观察的动作、表情、场景和对话；不进入任何人物（包括主角）的内心，不写「他想」「他感到」「他知道」这类句子。",
        "third_limited" => "第三人称限知：只写主角能看到听到感知到的，不越界写别人心里想什么。",
        "third_omniscient" => "第三人称全知：可以写其他人物的内心和全局状况。",
        "first" => "第一人称：用「我」来叙述。",
        "second" => "第二人称：用「你」来叙述。",
        _ => "",
    };

    public static string PsychHint(string? v) => (v ?? "auto") switch
    {
        "none" => "不写心理描写：只用动作、环境、对话推进，不要「他想」「他觉得」这类内心句。",
        "light" => "心理描写点到为止：最多一句，不展开。",
        "free" => "心理描写自由：可以写内心活动和情绪流动。",
        _ => "",
    };

    public static string PreferenceHints(JsonObject cfg)
    {
        var parts = new List<string>();
        var h1 = PersonHint(cfg.Str("person_view"));
        var h2 = PsychHint(cfg.Str("psych"));
        if (h1.Length > 0) parts.Add(h1);
        if (h2.Length > 0) parts.Add(h2);
        var user = cfg.Str("system_extra").Trim();
        if (user.Length > 0) parts.Add(user);
        return string.Join("\n", parts);
    }

    public static Dictionary<string, double> StyleAnalyze(string text)
    {
        var clean = (text ?? "").Trim();
        var sentences = SentenceRe.Split(clean).Select(x => x.Trim()).Where(x => x.Length > 0).ToList();
        var avg = sentences.Count > 0 ? sentences.Average(x => x.Length) : 0.0;
        var shortRatio = sentences.Count > 0 ? (double)sentences.Count(x => x.Length <= 12) / sentences.Count : 0.0;
        var lines = clean.Split('\n');
        var dialogueLines = lines.Count(l => StyleDialogueMarks.Any(m => l.Contains(m)));
        var dialogueRatio = lines.Length > 0 ? (double)dialogueLines / lines.Length : 0.0;
        var psych = StylePsychWords.Sum(w => CountOccurrences(clean, w));
        var psychRatio = clean.Length > 0 ? psych * 100.0 / clean.Length : 0.0;
        var n = Math.Max(clean.Length, 1);
        var first = (CountOccurrences(clean, "我") + CountOccurrences(clean, "我们")) / (double)n;
        var second = (CountOccurrences(clean, "你") + CountOccurrences(clean, "你们")) / (double)n;
        var third = (CountOccurrences(clean, "他") + CountOccurrences(clean, "她") + CountOccurrences(clean, "他们")) / (double)n;
        var quotes = StyleDialogueMarks.Sum(m => CountOccurrences(clean, m)) / (double)n;
        var ellipsis = CountOccurrences(clean, "…") / (double)n;
        return new Dictionary<string, double>
        {
            ["avg"] = avg, ["short"] = shortRatio, ["dialogue"] = dialogueRatio, ["psych"] = psychRatio,
            ["first"] = first, ["second"] = second, ["third"] = third, ["quotes"] = quotes,
            ["ellipsis"] = ellipsis, ["length"] = clean.Length,
        };
    }

    private static int CountOccurrences(string text, string sub)
    {
        if (string.IsNullOrEmpty(sub)) return 0;
        int count = 0, idx = 0;
        while ((idx = text.IndexOf(sub, idx, StringComparison.Ordinal)) >= 0) { count++; idx += sub.Length; }
        return count;
    }

    public sealed class StylePickResult
    {
        public string Profile { get; set; } = "";
        public string Label { get; set; } = "";
        public string StyleId { get; set; } = "default";
        public string StyleLabel { get; set; } = "";
        public string PersonView { get; set; } = "auto";
        public string Psych { get; set; } = "auto";
        public string Reason { get; set; } = "";
        public int Length { get; set; }
    }

    public static readonly Dictionary<string, string> StyleProfileLabels = new()
    {
        ["third_limited_baimiao"] = "第三人称限知 · 白描", ["third_limited_wangwen"] = "第三人称限知 · 网文",
        ["third_limited_lenglie"] = "第三人称限知 · 冷冽", ["third_limited_xuanyi"] = "第三人称限知 · 悬疑",
        ["third_limited_gudian"] = "第三人称限知 · 古风", ["third_limited_yishi"] = "第三人称限知 · 意识流",
        ["third_omniscient_classic"] = "第三人称全知 · 白描", ["first_baimiao"] = "第一人称 · 白描",
        ["first_inner"] = "第一人称 · 心理自由", ["second_person"] = "第二人称 · 白描",
        ["third_limited_action"] = "第三人称限知 · 动作", ["third_limited_romance"] = "第三人称限知 · 情感",
    };

    public static StylePickResult? StylePick(string text)
    {
        var fp = StyleAnalyze(text ?? "");
        if (fp["length"] < 40) return null;
        var person = (fp["second"] > fp["first"] && fp["second"] > fp["third"])
            ? "second"
            : (fp["first"] > fp["third"] ? "first" : "third");
        var slow = fp["avg"] >= 26;
        var fast = fp["avg"] <= 16;
        var talkative = fp["dialogue"] >= 0.35 || fp["quotes"] >= 0.004;
        var quiet = fp["dialogue"] <= 0.12;
        var inner = fp["psych"] >= 0.30;
        string profile;
        if (person == "second") profile = "second_person";
        else if (person == "first") profile = inner ? "first_inner" : "first_baimiao";
        else if (inner && slow) profile = "third_limited_yishi";
        else if (inner) profile = "third_limited_romance";
        else if (fast && quiet) profile = "third_limited_lenglie";
        else if (fast && talkative) profile = "third_limited_wangwen";
        else if (fast) profile = "third_limited_action";
        else if (slow) profile = "third_limited_xuanyi";
        else if (talkative) profile = "third_limited_romance";
        else if (fp["avg"] >= 30) profile = "third_omniscient_classic";
        else profile = "third_limited_baimiao";

        var styleMap = new Dictionary<string, string>
        {
            ["third_limited_lenglie"] = "action", ["third_limited_action"] = "action", ["third_limited_wangwen"] = "action",
            ["third_limited_xuanyi"] = "suspense", ["third_limited_gudian"] = "ancient", ["third_limited_romance"] = "dialogue",
            ["third_limited_yishi"] = "atmosphere", ["third_limited_baimiao"] = "atmosphere",
            ["third_omniscient_classic"] = "atmosphere", ["first_baimiao"] = "atmosphere", ["second_person"] = "atmosphere",
            ["first_inner"] = "atmosphere",
        };
        var sid = styleMap.TryGetValue(profile, out var s1) ? s1 : "default";
        var pvMap = new Dictionary<string, string>
        {
            ["first_baimiao"] = "first", ["first_inner"] = "first", ["second_person"] = "second",
            ["third_omniscient_classic"] = "third_omniscient",
            ["third_limited_baimiao"] = "third_objective", ["third_limited_lenglie"] = "third_objective",
            ["third_limited_action"] = "third_objective",
        };
        var psMap = new Dictionary<string, string>
        {
            ["first_inner"] = "free", ["third_limited_yishi"] = "free", ["third_limited_romance"] = "free",
            ["third_limited_xuanyi"] = "light", ["second_person"] = "light",
        };
        var pv = pvMap.TryGetValue(profile, out var p1) ? p1 : "third_limited";
        var ps = psMap.TryGetValue(profile, out var p2) ? p2 : "none";
        var reason = string.Format(System.Globalization.CultureInfo.InvariantCulture,
            "人称={0} 平均句长={1:F1} 短句率={2:F0}% 对话行比={3:F0}% 心理词密度={4:F2}",
            person, fp["avg"], fp["short"] * 100, fp["dialogue"] * 100, fp["psych"]);
        return new StylePickResult
        {
            Profile = profile,
            Label = StyleProfileLabels.TryGetValue(profile, out var l) ? l : profile,
            StyleId = sid,
            StyleLabel = StyleLabelZh(sid),
            PersonView = pv,
            Psych = ps,
            Reason = reason,
            Length = (int)fp["length"],
        };
    }

    public static string ReadContextFile(string? path)
    {
        var p = AppInfo.ExpandPath(path ?? "");
        if (string.IsNullOrWhiteSpace(p) || !File.Exists(p))
            throw new FileNotFoundException("找不到上文文件：" + p);
        if (p.EndsWith(".docx", StringComparison.OrdinalIgnoreCase))
        {
            using var z = ZipFile.OpenRead(p);
            var entry = z.GetEntry("word/document.xml") ?? throw new InvalidOperationException("这个 docx 里没有 word/document.xml");
            using var reader = new StreamReader(entry.Open(), Encoding.UTF8);
            var xml = reader.ReadToEnd();
            xml = xml.Replace("</w:p>", "\n");
            xml = TabRe.Replace(xml, "\t");
            xml = TagRe.Replace(xml, "");
            return WebUtility.HtmlDecode(xml).Trim();
        }
        return File.ReadAllText(p, Encoding.UTF8).TrimStart('\uFEFF');
    }

    public static RenderedPrompt RenderMessages(PromptPack pack, PromptOptions opts)
    {
        var styleName = string.IsNullOrWhiteSpace(opts.Style) ? "default" : opts.Style;
        var style = pack.StyleText(styleName);
        if (style is null) throw new MWException("MW-E100", detail: "未知风格 " + styleName);
        var n = opts.N <= 0 ? AppInfo.CandidateCount : opts.N;
        var sysTpl = opts.Single ? pack.Sections.GetValueOrDefault("system_single") : pack.Sections.GetValueOrDefault("system");
        var userTpl = opts.Single ? pack.Sections.GetValueOrDefault("user_single") : pack.Sections.GetValueOrDefault("user");
        if (string.IsNullOrEmpty(sysTpl) || string.IsNullOrEmpty(userTpl))
            throw new MWException("MW-E100", detail: "提示词包缺少 system/user 段");
        var context = opts.Context ?? "";
        var system = sysTpl;
        var extra = (opts.SystemExtra ?? "").Trim();
        if (extra.Length > 0) system = system + "\n【作者偏好】\n" + extra;
        var user = userTpl.Replace("{{CONTEXT}}", context).Replace("{{STYLE}}", style).Replace("{{N}}", n.ToString());
        if (user.Contains("{{AVOID}}"))
        {
            var avoid = opts.Avoid is { Count: > 0 } ? string.Join(" / ", opts.Avoid) : "（无）";
            user = user.Replace("{{AVOID}}", avoid);
        }
        var custom = opts.CustomPrompt;
        if (!string.IsNullOrEmpty(custom))
        {
            var clipped = custom.Length > 120 ? custom[..120] : custom;
            user = user + "\n【这次想写】\n" + clipped;
        }
        if (system.Contains("{{") || user.Contains("{{"))
            throw new MWException("MW-E100", detail: "模板占位符未渲染干净");
        return new RenderedPrompt { System = system, User = user, Style = styleName };
    }

    public static JsonArray BuildMessages(RenderedPrompt rendered) => new()
    {
        new JsonObject { ["role"] = "system", ["content"] = rendered.System },
        new JsonObject { ["role"] = "user", ["content"] = rendered.User },
    };

    public static string TrimContext(string? text, int limit)
    {
        var t = text ?? "";
        if (limit > 0 && t.Length > limit)
        {
            var start = t.Length - limit;
            var previous = start > 0 ? t[start - 1] : '\0';
            t = t[start..];
            if (previous != '\0' && "。！？…\n".IndexOf(previous) < 0)
            {
                for (int i = 0; i < t.Length; i++)
                {
                    if ("。！？…\n".IndexOf(t[i]) >= 0)
                    {
                        if (i + 1 < t.Length) t = t[(i + 1)..];
                        break;
                    }
                }
            }
        }
        return t.Trim();
    }
}
