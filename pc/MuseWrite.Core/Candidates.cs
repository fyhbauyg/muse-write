using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace MuseWrite.Core;

public sealed class CandidateItem
{
    public int Id { get; set; }
    public string Text { get; set; } = "";
    public string Source { get; set; } = "model";

    public JsonObject ToJson() => new()
    {
        ["id"] = Id,
        ["text"] = Text,
        ["source"] = Source,
    };
}

/// <summary>候选协议：解析 / C1..C9 清洗 / 去重 / 组装（对应 muse_write.py 候选段）。</summary>
public static class Candidates
{
    private static readonly Regex ZeroWidth = new("[\u200b-\u200d\ufeff]", RegexOptions.Compiled);
    private static readonly Regex Fence = new("```[a-zA-Z]*\\s*|```", RegexOptions.Compiled);
    private static readonly Regex Numbering = new(
        @"^\s*(?:候选\s*\d{1,2}\s*[:：.、]?\s*|\d{1,2}\s*[.、)）:：]\s*|[（(]\s*\d{1,2}\s*[）)]\s*|[①②③④⑤⑥⑦⑧⑨]\s*|[-*•]\s+)",
        RegexOptions.Compiled);
    private static readonly Regex ExplainPrefix = new(@"^(?:续写|候选|以下是|好的|可以|当然|这是)\s*[:：,，]\s*", RegexOptions.Compiled);
    private static readonly Regex TailNote = new(@"[（(]\s*(?:完|待续|未完待续|\.\.\.|…)\s*[）)]\s*$", RegexOptions.Compiled);
    private static readonly Regex DupPunct = new(@"([。！？…，,])\1+", RegexOptions.Compiled);
    private static readonly Regex PurePunct = new(@"^[。！？…，、；：""'“”‘’（）【】《》「」\-\s]*$", RegexOptions.Compiled);
    private static readonly Regex DedupeStrip = new(@"[，。！？…、；：""'“”‘’（）【】《》「」\-,.!?;:""'()\[\]]", RegexOptions.Compiled);
    private static readonly Regex TrailJunk = new(@"[，,、；;：:\s]+$", RegexOptions.Compiled);
    private static readonly Regex ThinkBlock = new(@"(?is)<think(?:ing)?>.*?</think(?:ing)?>", RegexOptions.Compiled);
    private static readonly Regex ThinkTag = new(@"(?i)</?think(?:ing)?>", RegexOptions.Compiled);
    private static readonly Regex JsonStr = new("\"((?:[^\"\\\\]|\\\\.)*)\"", RegexOptions.Compiled);
    private static readonly Regex LooksSkipFull = new(@"^(?:</?think(?:ing)?>|\*\*/|```\w*|json|js|\[\]?)$", RegexOptions.Compiled | RegexOptions.IgnoreCase);
    private static readonly Regex FenceStart = new("^```[a-zA-Z]*\\s*", RegexOptions.Compiled);
    private static readonly Regex FenceEnd = new("```\\s*$", RegexOptions.Compiled);
    private static readonly Regex TailFence1 = new(@"\s*\*\*/\s*```(?:json|js|javascript)?\s*$", RegexOptions.Compiled | RegexOptions.IgnoreCase);
    private static readonly Regex TailFence2 = new(@"\s*```(?:json|js|javascript)?\s*$", RegexOptions.Compiled | RegexOptions.IgnoreCase);
    private static readonly Regex HeadFence = new("^```(?:json|js|javascript)?\\s*", RegexOptions.Compiled | RegexOptions.IgnoreCase);
    private static readonly Regex HeadStar = new(@"^\*\*/\s*", RegexOptions.Compiled);
    private static readonly Regex NumberingTwice = Numbering;

    private static readonly (string left, string right)[] QuotePairs =
    {
        ("\"", "\""), ("“", "”"), ("‘", "’"), ("《", "》"), ("【", "】"), ("「", "」"), ("'", "'"), ("[", "]"),
    };

    private static readonly string SentEnd = "。！？…";

    public static string StripThinkMarkup(string? text)
    {
        var s = ZeroWidth.Replace(text ?? "", "");
        if (Regex.IsMatch(s, @"(?i)<think(?:ing)?>"))
        {
            s = ThinkBlock.Replace(s, "");
            if (Regex.IsMatch(s, @"(?i)<think(?:ing)?>"))
            {
                if (Regex.IsMatch(s, @"(?i)</think(?:ing)?>"))
                {
                    var parts = Regex.Split(s, @"(?i)</think(?:ing)?>");
                    s = parts[^1];
                }
                else
                {
                    var parts = Regex.Split(s, @"(?i)<think(?:ing)?>");
                    s = parts[0];
                }
            }
        }
        s = ThinkTag.Replace(s, "");
        return s;
    }

    private static int FindArrayEnd(string s, int start)
    {
        int depth = 0;
        bool inString = false, escape = false;
        for (int i = start; i < s.Length; i++)
        {
            var ch = s[i];
            if (inString)
            {
                if (escape) escape = false;
                else if (ch == '\\') escape = true;
                else if (ch == '"') inString = false;
                continue;
            }
            if (ch == '"') { inString = true; continue; }
            if (ch == '[') depth++;
            else if (ch == ']')
            {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static List<string> FromJsonArray(JsonArray arr)
    {
        var outList = new List<string>();
        foreach (var item in arr)
        {
            if (item is JsonValue iv && iv.TryGetValue<string>(out var s) && !string.IsNullOrWhiteSpace(s))
                outList.Add(s);
            else if (item is JsonObject io && io.TryGetPropertyValue("text", out var tn) && tn is JsonValue tv
                     && tv.TryGetValue<string>(out var ts) && !string.IsNullOrWhiteSpace(ts))
                outList.Add(ts);
        }
        return outList;
    }

    private static List<List<string>> DecodeJsonArrays(string s)
    {
        var arrays = new List<List<string>>();
        int i = 0;
        while (true)
        {
            var j = s.IndexOf('[', i);
            if (j < 0) break;
            var end = FindArrayEnd(s, j);
            if (end < 0) { i = j + 1; continue; }
            List<string>? outList = null;
            try
            {
                if (JsonNode.Parse(s.Substring(j, end - j + 1)) is JsonArray arr)
                {
                    var list = FromJsonArray(arr);
                    if (list.Count > 0) outList = list;
                }
            }
            catch { }
            if (outList is not null) arrays.Add(outList);
            i = end + 1;
        }
        return arrays;
    }

    public static List<string> ExtractCandidateTexts(string? rawContent)
    {
        var s = StripThinkMarkup(rawContent).Trim();
        if (s.Length == 0) return new List<string>();
        var arrays = DecodeJsonArrays(s);
        if (arrays.Count > 0) return arrays[^1];

        foreach (Match m in Regex.Matches(s, @"\[[^\[\]]*\]", RegexOptions.Singleline))
        {
            var seg = m.Value;
            if (!seg.Contains("\"\"")) continue;
            var variant = seg.Replace("\"\"", "\"");
            try
            {
                if (JsonNode.Parse(variant) is JsonArray arr)
                {
                    var outList = new List<string>();
                    foreach (var item in arr)
                        if (item is JsonValue iv && iv.TryGetValue<string>(out var x) && !string.IsNullOrWhiteSpace(x))
                            outList.Add(x);
                    if (outList.Count > 0) arrays.Add(outList);
                }
            }
            catch { }
        }
        if (arrays.Count > 0) return arrays[^1];

        var looksJson = s.TrimStart().StartsWith('[') || s.Contains("```json") || s.Contains("]```") || s.Contains("**/");
        if (looksJson)
        {
            var quoted = new List<string>();
            var seen = new HashSet<string>();
            foreach (Match m in JsonStr.Matches(s))
            {
                var raw = m.Groups[1].Value;
                string val;
                try { val = JsonSerializer.Deserialize<string>("\"" + raw + "\"") ?? raw; }
                catch { val = raw; }
                val = val.Trim();
                if (val.Length == 0 || seen.Contains(val)) continue;
                if (Regex.IsMatch(val, @"(?i)^(?:json|js|\*\*/|```\w*)$")) continue;
                seen.Add(val);
                quoted.Add(val);
            }
            if (quoted.Count > 0) return quoted;
        }

        var noFence = FenceStart.Replace(s, "");
        noFence = FenceEnd.Replace(noFence, "");
        noFence = noFence.Replace("```", "").Trim();
        var z = noFence.IndexOf('[');
        var e = noFence.LastIndexOf(']');
        if (z >= 0 && e > z)
        {
            try
            {
                if (JsonNode.Parse(noFence.Substring(z, e - z + 1)) is JsonArray arr)
                {
                    var outList = FromJsonArray(arr);
                    if (outList.Count > 0) return outList;
                }
            }
            catch { }
        }
        var lines = new List<string>();
        foreach (var rawLine in noFence.Split('\n'))
        {
            var l = rawLine.Trim();
            if (l.Length == 0) continue;
            if (LooksSkipFull.IsMatch(l)) continue;
            lines.Add(l);
        }
        if (lines.Count > 1) return lines;
        return lines.Count == 1 ? new List<string> { lines[0] } : new List<string>();
    }

    public static List<string> SentenceSplit(string s)
    {
        var outList = new List<string>();
        var cur = new StringBuilder();
        foreach (var ch in s)
        {
            cur.Append(ch);
            if (SentEnd.IndexOf(ch) >= 0)
            {
                outList.Add(cur.ToString());
                cur.Clear();
            }
        }
        if (cur.ToString().Trim().Length > 0) outList.Add(cur.ToString());
        return outList.Where(x => x.Trim().Length > 0).ToList();
    }

    public static string? CleanCandidate(string? raw, JsonObject cfg)
    {
        var minChars = cfg.Int("min_chars", 8);
        var maxChars = cfg.Int("max_chars", 160);
        var maxSent = cfg.Int("sentences_max", 3);
        var s = raw ?? "";
        s = ZeroWidth.Replace(s, "");
        if (Regex.IsMatch(s, @"(?i)</?think(?:ing)?>"))
        {
            s = StripThinkMarkup(s);
            if (s.Trim().Length == 0) return null;
        }
        s = Regex.Replace(s, "\r\n?", "\n");
        s = Regex.Replace(s, @"\s+", " ").Trim();
        s = HeadStar.Replace(s, "");
        s = HeadFence.Replace(s, "");
        s = TailFence1.Replace(s, "");
        s = TailFence2.Replace(s, "");
        s = s.Trim();
        s = Fence.Replace(s, "").Trim();
        for (int i = 0; i < 2; i++) s = Numbering.Replace(s, "").Trim();
        for (int i = 0; i < 2; i++)
        {
            bool changed = false;
            foreach (var (left, right) in QuotePairs)
            {
                if (s.Length > 1 && s.StartsWith(left, StringComparison.Ordinal) && s.EndsWith(right, StringComparison.Ordinal))
                {
                    s = s.Substring(left.Length, s.Length - left.Length - right.Length).Trim();
                    changed = true;
                }
            }
            if (!changed) break;
        }
        s = ExplainPrefix.Replace(s, "").Trim();
        s = TailNote.Replace(s, "").Trim();
        s = DupPunct.Replace(s, "$1").Trim();
        if (s.Length == 0 || PurePunct.IsMatch(s)) return null;
        var sentences = SentenceSplit(s);
        if (sentences.Count > maxSent) s = string.Join("", sentences.Take(maxSent));
        if (s.Length < minChars) return null;
        if (s.Length > maxChars)
        {
            var baseText = string.Join("", sentences.Take(maxSent));
            var cut = baseText.Length > maxChars ? baseText[..maxChars] : baseText;
            var lastStop = Math.Max(Math.Max(cut.LastIndexOf('。'), cut.LastIndexOf('！')),
                Math.Max(cut.LastIndexOf('？'), cut.LastIndexOf('…')));
            if (lastStop >= minChars - 1)
            {
                s = cut[..(lastStop + 1)];
            }
            else
            {
                var t = TrailJunk.Replace(s.Length > maxChars ? s[..maxChars] : s, "");
                s = t + "。";
            }
            if (s.Length < minChars) return null;
        }
        return s;
    }

    public static string StripContextOverlap(string text, string? contextTail)
    {
        var tail = (contextTail ?? "").ToCharArray();
        var t = (text ?? "").ToCharArray();
        if (tail.Length == 0 || t.Length == 0) return text ?? "";
        var maxN = Math.Min(t.Length, tail.Length);
        for (int n = maxN; n > 1; n--)
        {
            bool same = true;
            for (int i = 0; i < n; i++)
            {
                if (t[i] != tail[tail.Length - n + i]) { same = false; break; }
            }
            if (same) return new string(t, n, t.Length - n).TrimStart('。', '！', '？', '…', '，', ',', '、', '；', ';', '：', ':', ' ');
        }
        return text ?? "";
    }

    public static string DedupeKey(string? s)
    {
        var t = (s ?? "").Normalize(NormalizationForm.FormKC).ToLowerInvariant();
        t = Regex.Replace(t, @"\s+", "");
        return DedupeStrip.Replace(t, "");
    }

    public static List<string> DedupeList(IEnumerable<string> texts)
    {
        var outList = new List<string>();
        foreach (var t in texts)
        {
            var key = DedupeKey(t);
            if (key.Length == 0) continue;
            bool skip = false;
            for (int i = 0; i < outList.Count; i++)
            {
                var other = DedupeKey(outList[i]);
                if (other == key) { skip = true; break; }
                var shortLen = Math.Min(other.Length, key.Length);
                var need = Math.Max(8, (int)(shortLen * 0.6));
                if (other.StartsWith(key, StringComparison.Ordinal) && key.Length >= need) { skip = true; break; }
                if (key.StartsWith(other, StringComparison.Ordinal) && other.Length >= need)
                {
                    outList[i] = t;
                    skip = true;
                    break;
                }
            }
            if (!skip) outList.Add(t);
        }
        return outList;
    }

    public static List<string> BuildCandidates(IEnumerable<string> rawTexts, JsonObject cfg, string contextTail)
    {
        var cleaned = new List<string>();
        foreach (var raw in rawTexts)
        {
            var t = CleanCandidate(raw, cfg);
            if (string.IsNullOrEmpty(t)) continue;
            t = StripContextOverlap(t, contextTail).Trim();
            if (t.Length == 0) continue;
            cleaned.Add(t);
        }
        if (!cfg.Bool("dedupe", true)) return cleaned;
        return DedupeList(cleaned);
    }
}
