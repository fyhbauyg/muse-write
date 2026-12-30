using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace MuseWrite.Core;

public class MWException : Exception
{
    public string Code { get; }
    public string Detail { get; }
    public Dictionary<string, string> Fmt { get; } = new();

    public MWException(string code, string detail = "", Dictionary<string, string>? fmt = null)
        : base(code + (string.IsNullOrEmpty(detail) ? "" : ": " + detail))
    {
        Code = code;
        Detail = detail;
        if (fmt is not null) foreach (var kv in fmt) Fmt[kv.Key] = kv.Value;
        if (!string.IsNullOrEmpty(detail)) Fmt.TryAdd("detail", detail);
    }

    public static MWException With(string code, params (string key, string value)[] fmt)
    {
        var d = new Dictionary<string, string>();
        foreach (var (k, v) in fmt) d[k] = v;
        return new MWException(code, d.TryGetValue("detail", out var detail) ? detail : "", d);
    }
}

public static class ErrorCatalog
{
    private static Dictionary<string, JsonObject>? _table;
    private static readonly object Gate = new();

    public static Dictionary<string, JsonObject> Load(string path = "")
    {
        lock (Gate)
        {
            if (_table is not null && string.IsNullOrEmpty(path)) return _table;
            string? text = null;
            if (!string.IsNullOrEmpty(path) && File.Exists(path)) text = File.ReadAllText(path);
            else text = AppInfo.ReadResourceText("errors.json");
            var table = new Dictionary<string, JsonObject>();
            if (text is not null)
            {
                try
                {
                    var root = JsonNode.Parse(text) as JsonObject;
                    if (root?["errors"] is JsonArray arr)
                    {
                        foreach (var item in arr)
                        {
                            if (item is JsonObject o)
                            {
                                var code = o.Str("code");
                                if (!string.IsNullOrEmpty(code)) table[code] = o;
                            }
                        }
                    }
                }
                catch { }
            }
            _table = table;
            return table;
        }
    }

    private static readonly Regex Placeholder = new(@"\{\{\s*([A-Za-z0-9_]+)\s*\}\}", RegexOptions.Compiled);

    public static string Fill(string? tpl, Dictionary<string, string>? mapping)
    {
        if (string.IsNullOrEmpty(tpl)) return "";
        if (mapping is null || mapping.Count == 0) return tpl;
        return Placeholder.Replace(tpl, m => mapping.TryGetValue(m.Groups[1].Value, out var v) ? v : "");
    }

    public static string ErrorText(string code, Dictionary<string, string>? fmt = null)
    {
        var table = Load();
        if (!table.TryGetValue(code, out var item)) return "出了点问题：" + code;
        return Fill(item.Str("zh", code), fmt);
    }

    public static string ErrorNext(string code, Dictionary<string, string>? fmt = null)
    {
        var table = Load();
        if (!table.TryGetValue(code, out var item)) return "重试一次；仍失败请导出日志。";
        return Fill(item.Str("next"), fmt);
    }

    public static bool Retryable(string code)
    {
        var table = Load();
        return table.TryGetValue(code, out var item) && item.Bool("retryable");
    }

    public static string Text(MWException exc) => ErrorText(exc.Code, exc.Fmt);
    public static string Next(MWException exc) => ErrorNext(exc.Code, exc.Fmt);
}
