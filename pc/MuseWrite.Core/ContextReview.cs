using System.Text.Json.Nodes;

namespace MuseWrite.Core;

public sealed class ProofIssue
{
    public string Type { get; set; } = "typo"; // typo / logic
    public string Quote { get; set; } = "";
    public string Suggest { get; set; } = "";
    public string Reason { get; set; } = "";
}

public sealed class LastContextSnapshot
{
    public string Text { get; set; } = "";
    public string Source { get; set; } = "";
    public long SavedAt { get; set; }
    public List<ProofIssue> Issues { get; set; } = new();
    public long CheckedAt { get; set; }
}

/// <summary>最近一次取到的上文 + 查错结果，持久化到 %LOCALAPPDATA%\MuseWrite\last_context.json。</summary>
public static class LastContextStore
{
    public static string FilePath => Path.Combine(AppInfo.ConfigDir, "last_context.json");

    public static LastContextSnapshot Load()
    {
        var snap = new LastContextSnapshot();
        try
        {
            if (!File.Exists(FilePath)) return snap;
            var o = JsonNode.Parse(File.ReadAllText(FilePath)) as JsonObject;
            if (o is null) return snap;
            snap.Text = o.Str("text");
            snap.Source = o.Str("source");
            snap.SavedAt = Long(o, "saved_at");
            snap.CheckedAt = Long(o, "checked_at");
            if (o["issues"] is JsonArray arr)
            {
                foreach (var it in arr)
                {
                    if (it is not JsonObject io) continue;
                    var quote = io.Str("quote").Trim();
                    if (quote.Length == 0) continue;
                    snap.Issues.Add(new ProofIssue
                    {
                        Type = Proofreader.NormalizeType(io.Str("type")),
                        Quote = quote,
                        Suggest = io.Str("suggest").Trim(),
                        Reason = io.Str("reason").Trim(),
                    });
                }
            }
        }
        catch { }
        return snap;
    }

    private static long Long(JsonObject o, string key)
    {
        try
        {
            if (o[key] is JsonValue v)
            {
                if (v.TryGetValue<long>(out var l)) return l;
                if (v.TryGetValue<int>(out var i)) return i;
                if (v.TryGetValue<double>(out var d)) return (long)d;
            }
        }
        catch { }
        return 0;
    }

    private static void Write(JsonObject o)
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
            var tmp = FilePath + ".tmp";
            File.WriteAllText(tmp, o.ToJsonString(AppInfo.Pretty));
            File.Move(tmp, FilePath, true);
        }
        catch { }
    }

    public static void Save(string text, string source)
    {
        if (string.IsNullOrWhiteSpace(text)) return;
        var o = new JsonObject
        {
            ["text"] = text,
            ["source"] = source,
            ["saved_at"] = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
        };
        Write(o);
    }

    public static void SaveIssues(List<ProofIssue> issues)
    {
        var cur = Load();
        var arr = new JsonArray();
        foreach (var i in issues)
            arr.Add(new JsonObject
            {
                ["type"] = i.Type,
                ["quote"] = i.Quote,
                ["suggest"] = i.Suggest,
                ["reason"] = i.Reason,
            });
        var o = new JsonObject
        {
            ["text"] = cur.Text,
            ["source"] = cur.Source,
            ["saved_at"] = cur.SavedAt,
            ["issues"] = arr,
            ["checked_at"] = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
        };
        Write(o);
    }

    public static void ClearIssues()
    {
        var cur = Load();
        Write(new JsonObject
        {
            ["text"] = cur.Text,
            ["source"] = cur.Source,
            ["saved_at"] = cur.SavedAt,
        });
    }
}

public sealed class ProofreadOutcome
{
    public bool Ok { get; set; }
    public List<ProofIssue> Issues { get; set; } = new();
    public string ErrorText { get; set; } = "";
    public string Raw { get; set; } = "";
}

/// <summary>小说查错：只找错字/用字/标点（typo）与逻辑/前后矛盾（logic），不改写正文。</summary>
public static class Proofreader
{
    private const string SystemPrompt =
        "你是一名严谨的中文小说校对编辑。只根据用户给出的正文找出两类问题：\n" +
        "1) typo：错别字、明显用字不当、标点或重复字错误；\n" +
        "2) logic：前后矛盾、事实/时间/人物/地点/因果逻辑错误。\n" +
        "不要润色，不要改写正文，不要提出风格建议。只输出一个 JSON 数组，不要 markdown 代码块和解释。每个元素格式：\n" +
        "{\"type\":\"typo\"或\"logic\",\"quote\":\"正文中逐字出现的连续片段（尽量短，不超过20字）\",\"suggest\":\"建议修改为（typo 时给出改后的词/句；logic 时写建议如何处理）\",\"reason\":\"简短原因\"}\n" +
        "没有问题时输出 []。最多 8 条，按严重程度排序。";

    public static ProofreadOutcome Check(JsonObject cfg, MwLogger? log, string text, CancellationToken cancel = default)
    {
        text = (text ?? "").Trim();
        if (text.Length == 0)
            return new ProofreadOutcome { Ok = false, ErrorText = "还没有获取到上文。先在编辑器里触发一次续写取材，或在设置里选择上文文件后再试。" };
        var messages = new JsonArray
        {
            new JsonObject { ["role"] = "system", ["content"] = SystemPrompt },
            new JsonObject { ["role"] = "user", ["content"] = "请校对下面这段小说正文：\n\n" + text },
        };
        try
        {
            var raw = ApiClient.ChatCompletion(cfg, messages, 0.2, log, "proof-" + Guid.NewGuid().ToString("N")[..8], cancel, 1024);
            var issues = ParseIssues(raw);
            if (issues is null)
            {
                var head = System.Text.RegularExpressions.Regex.Replace(raw, @"\s+", " ");
                if (head.Length > 160) head = head[..160];
                return new ProofreadOutcome { Ok = false, ErrorText = "模型返回的查错结果无法解析：" + head, Raw = raw };
            }
            LastContextStore.SaveIssues(issues);
            log?.Info("proof", "check ok issues=" + issues.Count + " raw_len=" + raw.Length);
            return new ProofreadOutcome { Ok = true, Issues = issues, Raw = raw };
        }
        catch (MWException exc)
        {
            log?.Warn("proof", "check fail code=" + exc.Code);
            return new ProofreadOutcome { Ok = false, ErrorText = ErrorCatalog.ErrorText(exc.Code, exc.Fmt) };
        }
        catch (Exception exc)
        {
            log?.Warn("proof", "check error " + exc.Message);
            return new ProofreadOutcome { Ok = false, ErrorText = "查错失败：" + exc.Message };
        }
    }

    public static List<ProofIssue>? ParseIssues(string raw)
    {
        var s = Candidates.StripThinkMarkup(raw ?? "").Trim();
        var start = s.IndexOf('[');
        var end = s.LastIndexOf(']');
        if (start < 0 || end <= start) return null;
        JsonArray? arr;
        try { arr = JsonNode.Parse(s.Substring(start, end - start + 1)) as JsonArray; }
        catch { return null; }
        if (arr is null) return null;
        var outList = new List<ProofIssue>();
        var seen = new HashSet<string>();
        foreach (var it in arr)
        {
            if (it is not JsonObject o) continue;
            var quote = o.Str("quote").Trim();
            if (quote.Length == 0) continue;
            var type = NormalizeType(o.Str("type"));
            var suggest = o.Str("suggest").Trim();
            if (suggest.Length == 0) suggest = o.Str("fix").Trim();
            var reason = o.Str("reason").Trim();
            if (reason.Length == 0) reason = o.Str("why").Trim();
            if (!seen.Add(type + "|" + quote)) continue;
            outList.Add(new ProofIssue { Type = type, Quote = quote, Suggest = suggest, Reason = reason });
            if (outList.Count >= 12) break;
        }
        return outList;
    }

    public static string NormalizeType(string? raw)
    {
        var r = raw ?? "";
        var lower = r.ToLowerInvariant();
        if (lower.Contains("logic") || r.Contains("逻辑") || r.Contains("矛盾") || r.Contains("事实") || r.Contains("因果"))
            return "logic";
        if (lower.Contains("typo") || r.Contains("错") || r.Contains("字") || r.Contains("标点") || r.Contains("重复"))
            return "typo";
        return "typo";
    }
}
