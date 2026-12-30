using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace MuseWrite.Core;

/// <summary>按天切文件 + 密钥打码。对应 muse_write.py 的 Logger。</summary>
public sealed class MwLogger
{
    private static readonly Dictionary<string, int> Levels = new()
    {
        ["error"] = 0, ["warn"] = 1, ["info"] = 2, ["debug"] = 3,
    };

    private static readonly Regex SecretRe = new(
        @"(?i)(api[-_]?key|token|secret|password|authorization|x-api-key)\s*[:=]\s*([^\s,;""']+)",
        RegexOptions.Compiled);
    private static readonly Regex BearerRe = new(@"(?i)(bearer)\s+[A-Za-z0-9._\-]{6,}", RegexOptions.Compiled);

    private readonly HashSet<string> _secrets = new();
    private readonly object _gate = new();
    private double _lastPurge;

    public JsonObject Cfg { get; }
    public bool Enabled { get; private set; }
    public string Level { get; }
    public string Dir { get; }
    public int KeepDays { get; }
    public bool LogContext { get; }

    public MwLogger(JsonObject cfg)
    {
        Cfg = cfg;
        Enabled = cfg.Bool("log_enabled", true);
        Level = cfg.Str("log_level", "info");
        var d = cfg.Str("log_dir");
        if (string.IsNullOrWhiteSpace(d)) d = Path.Combine(AppInfo.LocalAppData, AppInfo.AppId, "logs");
        Dir = AppInfo.ExpandPath(d);
        KeepDays = cfg.Int("log_keep_days", 7) > 0 ? cfg.Int("log_keep_days", 7) : 7;
        LogContext = cfg.Bool("log_context", false);
        if (Enabled)
        {
            try { Directory.CreateDirectory(Dir); }
            catch { Enabled = false; }
        }
    }

    private int Rank(string level) => Levels.TryGetValue(level, out var r) ? r : 2;

    public void AddSecret(string? value)
    {
        if (!string.IsNullOrEmpty(value)) _secrets.Add(value);
    }

    public string Redact(string? text)
    {
        var s = text ?? "";
        foreach (var secret in _secrets.OrderByDescending(x => x.Length))
        {
            if (secret.Length > 0) s = s.Replace(secret, "***");
        }
        s = SecretRe.Replace(s, m => m.Groups[1].Value + ": ***");
        s = BearerRe.Replace(s, "$1 ***");
        return s;
    }

    public string ContextBrief(string? text)
    {
        var t = text ?? "";
        if (LogContext) return "ctx_chars=" + t.Length + " head=" + Redact(t[..Math.Min(80, t.Length)]);
        return "ctx_chars=" + t.Length + " head=" + Redact(t[..Math.Min(20, t.Length)]);
    }

    public void Log(string level, string tag, string message)
    {
        if (!Enabled) return;
        if (Rank(level) > Rank(Level)) return;
        var now = DateTimeOffset.Now;
        var line = now.ToString("yyyy-MM-ddTHH:mm:ss.fffzzz") + " " + level.ToUpperInvariant().PadRight(5) + " [" + tag + "] " + Redact(message);
        lock (_gate)
        {
            try
            {
                var path = Path.Combine(Dir, "musewrite-" + now.ToString("yyyyMMdd") + ".log");
                if (File.Exists(path) && new FileInfo(path).Length > 10 * 1024 * 1024)
                {
                    try { File.Move(path, path + ".1", true); } catch { }
                }
                File.AppendAllText(path, line + "\n");
                Purge(path);
            }
            catch { }
        }
    }

    private void Purge(string current)
    {
        var now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        if (now - _lastPurge < 3600) return;
        _lastPurge = now;
        var cutoff = now - Math.Max(1, KeepDays) * 86400;
        try
        {
            foreach (var name in Directory.EnumerateFiles(Dir))
            {
                var fn = Path.GetFileName(name);
                if (!fn.StartsWith("musewrite-") || !fn.EndsWith(".log")) continue;
                if (string.Equals(name, current, StringComparison.OrdinalIgnoreCase)) continue;
                try
                {
                    var mtime = ((DateTimeOffset)File.GetLastWriteTimeUtc(name)).ToUnixTimeSeconds();
                    if (mtime < cutoff) File.Delete(name);
                }
                catch { }
            }
        }
        catch { }
    }

    public void Error(string tag, string message) => Log("error", tag, message);
    public void Warn(string tag, string message) => Log("warn", tag, message);
    public void Info(string tag, string message) => Log("info", tag, message);
    public void Debug(string tag, string message) => Log("debug", tag, message);

    public void Exception(string tag, Exception exc, string message = "异常")
        => Log("error", tag, message + " " + exc.GetType().Name + ": " + exc.Message);
}
