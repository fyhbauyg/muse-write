using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Encodings.Web;
using System.Text;
using System.Reflection;

namespace MuseWrite.Core;

/// <summary>应用级常量与资源定位（对应 muse_write.py 顶部常量与路径函数）。</summary>
public static class AppInfo
{
    public const string RepoUrl = "https://github.com/fyhbauyg/muse-write";
    public const string AppName = "灵感续";
    public const string AppId = "MuseWrite";
    public const string Version = "1.0.85";
    public const int ContractVersion = 1;
    public const int CandidateCount = 3;
    public const string UserAgent = "MuseWrite/1.0 (pc)";

    public static readonly JsonSerializerOptions Pretty = new()
    {
        WriteIndented = true,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
    };

    public static readonly JsonSerializerOptions Compact = new()
    {
        WriteIndented = false,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
    };

    public static string BaseDir => AppContext.BaseDirectory.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);

    public static IEnumerable<string> ResourceRoots()
    {
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        void Add(List<string> list, string? dir)
        {
            if (string.IsNullOrWhiteSpace(dir)) return;
            try
            {
                var full = Path.GetFullPath(dir);
                if (seen.Add(full)) list.Add(full);
            }
            catch { }
        }

        var roots = new List<string>();
        Add(roots, Path.Combine(BaseDir, "resources"));
        Add(roots, BaseDir);
        Add(roots, Path.Combine(Environment.CurrentDirectory, "resources"));
        // 开发态（dotnet run / bin\Debug\net8.0-windows\...）向上找 pc\resources 与 spec\
        var cur = BaseDir;
        for (int i = 0; i < 8 && !string.IsNullOrEmpty(cur); i++)
        {
            Add(roots, Path.Combine(cur, "resources"));
            Add(roots, Path.Combine(cur, "spec"));
            var parent = Path.GetDirectoryName(cur);
            if (parent == cur) break;
            cur = parent;
        }
        return roots;
    }

    public static string? FindResource(params string[] parts)
    {
        var rel = Path.Combine(parts);
        foreach (var root in ResourceRoots())
        {
            var path = Path.Combine(root, rel);
            if (File.Exists(path)) return path;
        }
        return null;
    }

    /// <summary>读取资源文本：先读 Core 内嵌资源（单文件 exe 也能用），再回退磁盘 resources/spec。</summary>
    public static string? ReadResourceText(params string[] parts)
    {
        var rel = string.Join("/", parts);
        try
        {
            using var stream = typeof(AppInfo).Assembly.GetManifestResourceStream(rel);
            if (stream is not null)
            {
                using var reader = new StreamReader(stream, Encoding.UTF8);
                return reader.ReadToEnd().TrimStart('\uFEFF');
            }
        }
        catch { }
        var found = FindResource(parts);
        if (found is null) return null;
        return File.ReadAllText(found).TrimStart('\uFEFF');
    }

    public static string LocalAppData =>
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);

    public static string RoamingAppData =>
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData);

    public static string ConfigDir => Path.Combine(LocalAppData, AppId);
    public static string ConfigPath => Path.Combine(ConfigDir, "config.json");
    public static string LegacyConfigPath => Path.Combine(RoamingAppData, AppId, "config.json");

    public static string ExpandPath(string value)
    {
        if (string.IsNullOrEmpty(value)) return value;
        var s = Environment.ExpandEnvironmentVariables(value);
        if (s.StartsWith("~"))
        {
            var home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            s = home + s[1..];
        }
        return s;
    }
}

/// <summary>JsonObject 读写辅助，避免到处写 TryGetPropertyValue。</summary>
public static class Cfg
{
    public static string Str(this JsonObject cfg, string key, string def = "")
    {
        if (cfg.TryGetPropertyValue(key, out var node) && node is not null)
        {
            if (node is JsonValue v)
            {
                if (v.TryGetValue<string>(out var s)) return s;
                return node.ToJsonString().Trim('"');
            }
            return node.ToJsonString();
        }
        return def;
    }

    public static bool Bool(this JsonObject cfg, string key, bool def = false)
    {
        if (cfg.TryGetPropertyValue(key, out var node) && node is JsonValue v)
        {
            if (v.TryGetValue<bool>(out var b)) return b;
            if (v.TryGetValue<string>(out var s) && bool.TryParse(s, out var sb)) return sb;
        }
        return def;
    }

    public static int Int(this JsonObject cfg, string key, int def = 0)
    {
        if (cfg.TryGetPropertyValue(key, out var node) && node is JsonValue v)
        {
            if (v.TryGetValue<int>(out var i)) return i;
            if (v.TryGetValue<long>(out var l)) return (int)l;
            if (v.TryGetValue<double>(out var d)) return (int)d;
            if (v.TryGetValue<string>(out var s) && int.TryParse(s.Trim(), out var si)) return si;
        }
        return def;
    }

    public static double Dbl(this JsonObject cfg, string key, double def = 0)
    {
        if (cfg.TryGetPropertyValue(key, out var node) && node is JsonValue v)
        {
            if (v.TryGetValue<double>(out var d)) return d;
            if (v.TryGetValue<int>(out var i)) return i;
            if (v.TryGetValue<long>(out var l)) return l;
            if (v.TryGetValue<string>(out var s) && double.TryParse(s.Trim(), System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var sd)) return sd;
        }
        return def;
    }

    public static JsonObject? Obj(this JsonObject cfg, string key)
    {
        if (cfg.TryGetPropertyValue(key, out var node) && node is JsonObject o) return o;
        return null;
    }

    public static JsonArray? Arr(this JsonObject cfg, string key)
    {
        if (cfg.TryGetPropertyValue(key, out var node) && node is JsonArray a) return a;
        return null;
    }

    public static void Set(this JsonObject cfg, string key, JsonNode? value) => cfg[key] = value;
}
