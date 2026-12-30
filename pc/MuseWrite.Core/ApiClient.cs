using System.Diagnostics;
using System.Net.Http;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace MuseWrite.Core;

public sealed class GenerationContext
{
    public string Context { get; set; } = "";
    public string Style { get; set; } = "default";
    public string CustomPrompt { get; set; } = "";
    public string AuthorHints { get; set; } = "";
    public string SystemExtra { get; set; } = "";
}

public sealed class GenerationResult
{
    public bool Ok { get; set; }
    public string Code { get; set; } = "";
    public string MessageZh { get; set; } = "";
    public string NextZh { get; set; } = "";
    public List<CandidateItem> Candidates { get; set; } = new();
    public List<CandidateItem> Partial { get; set; } = new();
    public bool Degraded { get; set; }
    public int DegradeLevel { get; set; }
    public long ElapsedMs { get; set; }
    public string Style { get; set; } = "default";
    public string ReqId { get; set; } = "";
}

/// <summary>OpenAI 兼容请求、思考参数、模型列表与四级降级链。</summary>
public static class ApiClient
{
    public static readonly string[] ThinkingEfforts = { "off", "low", "medium", "high" };
    public static readonly string[] ThinkingApis = { "auto", "qwen", "openai", "deepseek", "openrouter", "none" };
    private static readonly Dictionary<string, int> QwenBudget = new() { ["low"] = 1024, ["medium"] = 4096, ["high"] = 8192 };
    private static readonly Dictionary<string, string> DeepSeekEffort = new() { ["low"] = "low", ["medium"] = "high", ["high"] = "max" };

    public static readonly string[] LocalFallback =
    {
        "窗外的风忽然停了，桌上的纸页还在轻轻翻动。",
        "他把手里的东西放下，转过身看向门口。",
        "远处传来一阵闷响，像什么东西塌了下去。",
    };

    private static readonly HttpClient SharedClient = CreateClient(allowInsecure: true, connectTimeoutMs: 5000);
    private static readonly HttpClient VerifiedClient = CreateClient(allowInsecure: false, connectTimeoutMs: 5000);

    private static HttpClient CreateClient(bool allowInsecure, int connectTimeoutMs)
    {
        var handler = new SocketsHttpHandler
        {
            ConnectTimeout = TimeSpan.FromMilliseconds(Math.Max(500, connectTimeoutMs)),
            AutomaticDecompression = System.Net.DecompressionMethods.All,
            PooledConnectionLifetime = TimeSpan.FromMinutes(2),
        };
        if (allowInsecure)
        {
            handler.SslOptions.RemoteCertificateValidationCallback = (_, _, _, _) => true;
        }
        return new HttpClient(handler) { Timeout = Timeout.InfiniteTimeSpan };
    }

    public static bool IsLoopback(string host)
    {
        var h = (host ?? "").Trim('[', ']').ToLowerInvariant();
        if (h == "localhost" || h == "::1") return true;
        return h.StartsWith("127.", StringComparison.Ordinal);
    }

    public static string ValidateEndpoint(JsonObject cfg)
    {
        var url = Config.ApiEndpoint(cfg);
        if (string.IsNullOrWhiteSpace(url)) throw new MWException("MW-E105", "endpoint 为空");
        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri)) throw new MWException("MW-E105", url);
        if ((uri.Scheme != "http" && uri.Scheme != "https") || string.IsNullOrEmpty(uri.Host))
            throw new MWException("MW-E105", url);
        var path = uri.AbsolutePath;
        if (string.IsNullOrEmpty(path) || path == "/") throw new MWException("MW-E104", "endpoint 缺少 /v1/chat/completions");
        if (uri.Scheme == "http" && !IsLoopback(uri.Host) && !cfg.Bool("allow_insecure_http", true))
            throw new MWException("MW-E105", "allow_insecure_http=false 且目标不是环回地址");
        return url;
    }

    public static string ModelsUrl(JsonObject cfg)
    {
        var url = Config.ApiEndpoint(cfg);
        var uri = new Uri(url);
        var path = string.IsNullOrEmpty(uri.AbsolutePath) ? "/v1/chat/completions" : uri.AbsolutePath;
        foreach (var suffix in new[] { "/chat/completions", "/completions" })
        {
            if (path.EndsWith(suffix, StringComparison.Ordinal))
            {
                path = path[..^suffix.Length];
                break;
            }
        }
        if (string.IsNullOrEmpty(path)) path = "/v1";
        return new Uri(uri.GetLeftPart(UriPartial.Authority) + path + "/models").ToString();
    }

    public static string ResolveApiKey(JsonObject cfg) => cfg.Str("api_key").Trim();

    public static Dictionary<string, string> BuildHeaders(JsonObject cfg, string apiKey)
    {
        var headers = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase)
        {
            ["Content-Type"] = "application/json",
            ["Accept"] = "application/json",
            ["User-Agent"] = AppInfo.UserAgent,
        };
        if (!string.IsNullOrEmpty(apiKey)) headers["Authorization"] = "Bearer " + apiKey;
        var extra = cfg.Obj("request_extra_headers");
        if (extra is not null)
        {
            foreach (var kv in extra)
            {
                var key = kv.Key.Trim();
                if (key.ToLowerInvariant() is "authorization" or "content-type") continue;
                headers[key] = kv.Value is JsonValue v && v.TryGetValue<string>(out var s) ? s : kv.Value?.ToJsonString() ?? "";
            }
        }
        return headers;
    }

    public static string ResolveThinkingApi(JsonObject cfg)
    {
        var api = cfg.Str("thinking_api", "auto").Trim().ToLowerInvariant();
        if (!ThinkingApis.Contains(api)) api = "auto";
        if (api != "auto") return api;
        var model = cfg.Str("model").Trim().ToLowerInvariant();
        var endpoint = Config.ApiEndpoint(cfg).ToLowerInvariant();
        if (endpoint.Contains("openrouter")) return "openrouter";
        if (model.Contains("qwen3") || model.StartsWith("qwq", StringComparison.Ordinal)) return "qwen";
        if (model.Contains("deepseek")) return "deepseek";
        if (Regex.IsMatch(model, @"(?:^|[/_:-])(?:gpt-5(?:[.\-]|$)|gpt-6|gpt-oss|o[1-9](?:[.\-]|$))")) return "openai";
        return "none";
    }

    public static JsonObject BuildThinkingFields(JsonObject cfg)
    {
        var effort = cfg.Str("thinking_effort", "off").Trim().ToLowerInvariant();
        if (!ThinkingEfforts.Contains(effort)) effort = "off";
        var api = ResolveThinkingApi(cfg);
        var model = cfg.Str("model").Trim().ToLowerInvariant();
        var fields = new JsonObject();
        if (api == "none") return fields;
        if (api == "qwen")
        {
            if (effort == "off") fields["enable_thinking"] = false;
            else
            {
                fields["enable_thinking"] = true;
                fields["thinking_budget"] = QwenBudget[effort];
            }
            return fields;
        }
        if (api == "openai")
        {
            if (effort != "off") { fields["reasoning_effort"] = effort; return fields; }
            if (Regex.IsMatch(model, @"(?:^|[/_:-])o[1-9](?:[.\-]|$)")) return fields;
            if (Regex.IsMatch(model, @"gpt-5\.[1-9]|gpt-6")) { fields["reasoning_effort"] = "none"; return fields; }
            fields["reasoning_effort"] = "minimal";
            return fields;
        }
        if (api == "deepseek")
        {
            if (effort == "off") { fields["thinking"] = new JsonObject { ["type"] = "disabled" }; return fields; }
            fields["thinking"] = new JsonObject { ["type"] = "enabled" };
            if (Regex.IsMatch(model, @"deepseek[-_]?v?4(?:[.\-]|$)")) fields["reasoning_effort"] = DeepSeekEffort[effort];
            return fields;
        }
        if (api == "openrouter")
        {
            if (effort == "off")
                fields["reasoning"] = new JsonObject { ["enabled"] = false, ["exclude"] = true };
            else
                fields["reasoning"] = new JsonObject { ["effort"] = effort, ["exclude"] = false };
            return fields;
        }
        return fields;
    }

    public static JsonObject BuildBody(JsonObject cfg, JsonArray messages, double temperature, int? maxTokens = null)
    {
        var body = new JsonObject
        {
            ["model"] = cfg.Str("model"),
            ["messages"] = messages.DeepClone(),
            ["temperature"] = Math.Round(temperature, 3),
            ["top_p"] = cfg.Dbl("top_p", 0.95),
            ["max_tokens"] = maxTokens ?? (cfg.Int("max_tokens", 220) > 0 ? cfg.Int("max_tokens", 220) : 220),
            ["stream"] = false,
            ["n"] = 1,
        };
        foreach (var kv in BuildThinkingFields(cfg)) body[kv.Key] = kv.Value?.DeepClone();
        return body;
    }

    private static HttpClient ClientFor(JsonObject cfg) => cfg.Bool("allow_insecure_http", true) ? SharedClient : VerifiedClient;

    private static MWException NetError(string code, string? endpoint = null)
    {
        var fmt = new Dictionary<string, string>();
        if (!string.IsNullOrEmpty(endpoint)) fmt["endpoint"] = endpoint;
        return new MWException(code, "", fmt);
    }

    private static string PostOnce(JsonObject cfg, string url, string payload, MwLogger? log, string reqId, CancellationToken cancel)
    {
        var apiKey = ResolveApiKey(cfg);
        var headers = BuildHeaders(cfg, apiKey);
        log?.AddSecret(apiKey);
        if (log is not null && log.Level == "debug")
        {
            var shown = new JsonObject();
            foreach (var kv in headers)
                shown[kv.Key] = kv.Key.Equals("Authorization", StringComparison.OrdinalIgnoreCase) ? "***" : kv.Value;
            log.Debug("http", "req_id=" + reqId + " POST " + url + " headers=" + JsonSerializer.Serialize(shown, AppInfo.Compact));
        }
        var requestTimeout = Math.Max(1.0, cfg.Int("request_timeout_ms", 20000) / 1000.0);
        var started = Stopwatch.StartNew();
        using var req = new HttpRequestMessage(HttpMethod.Post, url);
        req.Content = new StringContent(payload, Encoding.UTF8, "application/json");
        foreach (var kv in headers)
        {
            if (kv.Key.Equals("Content-Type", StringComparison.OrdinalIgnoreCase)) continue;
            req.Headers.TryAddWithoutValidation(kv.Key, kv.Value);
        }
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancel);
        timeout.CancelAfter(TimeSpan.FromSeconds(requestTimeout));
        int status;
        string text;
        try
        {
            using var resp = ClientFor(cfg).Send(req, HttpCompletionOption.ResponseContentRead, timeout.Token);
            status = (int)resp.StatusCode;
            using var stream = resp.Content.ReadAsStream(timeout.Token);
            using var reader = new StreamReader(stream, Encoding.UTF8);
            text = reader.ReadToEnd();
        }
        catch (OperationCanceledException)
        {
            if (cancel.IsCancellationRequested) throw new MWException("MW-E000", "已取消");
            throw NetError("MW-E110");
        }
        catch (HttpRequestException)
        {
            throw NetError("MW-E101", url);
        }

        if (status == 401) throw new MWException("MW-E102", "HTTP 401");
        if (status == 403) throw new MWException("MW-E103", "HTTP 403");
        if (status == 404) throw new MWException("MW-E104", "HTTP 404");
        if (status == 429) throw new MWException("MW-E111", "HTTP 429");
        if (status >= 500) throw new MWException("MW-E112", "HTTP " + status);
        if (status != 200) throw new MWException("MW-E999", "HTTP " + status);
        string content;
        try
        {
            var data = JsonNode.Parse(text) as JsonObject;
            var choices = data?["choices"] as JsonArray;
            JsonNode? contentNode = null;
            if (choices is { Count: > 0 } && choices[0] is JsonObject first)
            {
                if (first["message"] is JsonObject message) contentNode = message["content"];
                contentNode ??= first["text"];
            }
            if (contentNode is null) throw new MWException("MW-E120", "响应缺少 choices[0].message.content");
            content = contentNode is JsonValue cv && cv.TryGetValue<string>(out var cs) ? cs : contentNode.ToJsonString();
        }
        catch (MWException) { throw; }
        catch { throw new MWException("MW-E120", "响应不是 JSON"); }
        log?.Debug("http", "req_id=" + reqId + " status=" + status + " elapsed_ms=" + started.ElapsedMilliseconds +
                             " resp_head=" + content[..Math.Min(200, content.Length)]);
        return content;
    }

    public static string ChatCompletion(JsonObject cfg, JsonArray messages, double temperature, MwLogger? log = null,
        string reqId = "", CancellationToken cancel = default, int? maxTokens = null)
    {
        var url = ValidateEndpoint(cfg);
        var body = BuildBody(cfg, messages, temperature, maxTokens);
        if (log is not null)
        {
            var extra = new JsonObject();
            foreach (var k in new[] { "enable_thinking", "thinking_budget", "reasoning_effort", "thinking", "reasoning" })
                if (body.ContainsKey(k)) extra[k] = body[k]?.DeepClone();
            log.Info("llm", "req_id=" + reqId + " 思考强度=" + cfg.Str("thinking_effort", "off") + " 协议=" +
                              ResolveThinkingApi(cfg) + " 附加字段=" + JsonSerializer.Serialize(extra, AppInfo.Compact));
        }
        var payload = JsonSerializer.Serialize(body, AppInfo.Compact);
        var attempts = Math.Max(0, cfg.Int("retry_max", 1)) + 1;
        MWException? last = null;
        for (int i = 0; i < attempts; i++)
        {
            if (cancel.IsCancellationRequested) throw new MWException("MW-E000", "已取消");
            try
            {
                return PostOnce(cfg, url, payload, log, reqId, cancel);
            }
            catch (MWException exc)
            {
                last = exc;
                if (exc.Code == "MW-E000") throw;
                if (ErrorCatalog.Retryable(exc.Code) && i + 1 < attempts)
                {
                    log?.Warn("http", "req_id=" + reqId + " attempt=" + i + " retry=1 code=" + exc.Code);
                    Thread.Sleep(250 * (i + 1));
                    continue;
                }
                throw;
            }
        }
        throw last ?? new MWException("MW-E999", "未知错误");
    }

    public static List<string> ListModels(JsonObject cfg, MwLogger? log = null, CancellationToken cancel = default)
    {
        ValidateEndpoint(cfg);
        var url = ModelsUrl(cfg);
        var uri = new Uri(url);
        var apiKey = ResolveApiKey(cfg);
        var headers = BuildHeaders(cfg, apiKey);
        var connectTimeout = Math.Max(0.5, cfg.Int("connect_timeout_ms", 5000) / 1000.0);
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        foreach (var kv in headers)
        {
            if (kv.Key.Equals("Content-Type", StringComparison.OrdinalIgnoreCase)) continue;
            req.Headers.TryAddWithoutValidation(kv.Key, kv.Value);
        }
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancel);
        timeout.CancelAfter(TimeSpan.FromSeconds(connectTimeout));
        string text;
        int status;
        try
        {
            using var resp = ClientFor(cfg).Send(req, HttpCompletionOption.ResponseContentRead, timeout.Token);
            status = (int)resp.StatusCode;
            using var stream = resp.Content.ReadAsStream(timeout.Token);
            using var reader = new StreamReader(stream, Encoding.UTF8);
            text = reader.ReadToEnd();
        }
        catch (OperationCanceledException)
        {
            if (cancel.IsCancellationRequested) throw new MWException("MW-E000", "已取消");
            throw NetError("MW-E110");
        }
        catch (HttpRequestException) { throw NetError("MW-E101", url); }

        if (status == 401) throw new MWException("MW-E102");
        if (status == 404) throw new MWException("MW-E104");
        if (status >= 400) throw new MWException("MW-E999", "HTTP " + status);
        JsonObject? data;
        try { data = JsonNode.Parse(text) as JsonObject; }
        catch { throw new MWException("MW-E120", "模型列表不是 JSON"); }
        if (data is null) throw new MWException("MW-E120", "模型列表不是 JSON");
        var outList = new List<string>();
        if (data["data"] is JsonArray items)
        {
            foreach (var item in items)
            {
                if (item is JsonObject io)
                {
                    var id = io.Str("id");
                    if (!string.IsNullOrEmpty(id)) outList.Add(id);
                }
                else if (item is JsonValue iv && iv.TryGetValue<string>(out var s)) outList.Add(s);
            }
        }
        log?.Info("models", "count=" + outList.Count);
        return outList;
    }

    public static GenerationResult GenerateWithFallback(PromptPack pack, JsonObject cfg, GenerationContext ctx,
        Func<JsonArray, double, string> callModel, MwLogger? log = null, string reqId = "", CancellationToken cancel = default)
    {
        var started = Stopwatch.StartNew();
        var context = ctx.Context ?? "";
        var contextTail = context.Length > 24 ? context[^24..] : context;
        var picked = new List<CandidateItem>();

        void Push(IEnumerable<string> texts, string source)
        {
            foreach (var raw in texts)
            {
                var built = Candidates.BuildCandidates(new[] { raw }, cfg, contextTail);
                foreach (var text in built)
                {
                    var keys = picked.Select(p => Candidates.DedupeKey(p.Text)).ToList();
                    if (keys.Contains(Candidates.DedupeKey(text))) continue;
                    if (picked.Count < AppInfo.CandidateCount)
                        picked.Add(new CandidateItem { Id = picked.Count, Text = text, Source = source });
                }
            }
        }

        List<string> Attempt(bool single, double temperature, List<string>? avoid, string? extraSystem = null)
        {
            var hint = (ctx.AuthorHints ?? "").Trim();
            var cExtra = cfg.Str("system_extra");
            var baseExtra = (string.IsNullOrWhiteSpace(cExtra) ? (ctx.SystemExtra ?? "") : cExtra).Trim();
            var parts = new List<string>();
            if (hint.Length > 0) parts.Add(hint);
            if (baseExtra.Length > 0) parts.Add(baseExtra);
            if (!string.IsNullOrWhiteSpace(extraSystem)) parts.Add(extraSystem!.Trim());
            var opts = new PromptOptions
            {
                Context = context,
                Style = ctx.Style,
                N = 1,
                Single = single,
                Avoid = avoid ?? new List<string>(),
                CustomPrompt = ctx.CustomPrompt ?? "",
                SystemExtra = string.Join("\n", parts),
            };
            var rendered = Prompt.RenderMessages(pack, opts);
            var content = callModel(Prompt.BuildMessages(rendered), temperature);
            return Candidates.ExtractCandidateTexts(content);
        }

        GenerationResult Failure(string code, Dictionary<string, string>? fmt)
        {
            if (log is not null) log.Error("gen", "req_id=" + reqId + " failed=" + code);
            return new GenerationResult
            {
                Ok = false,
                Code = code,
                MessageZh = ErrorCatalog.ErrorText(code, fmt),
                NextZh = ErrorCatalog.ErrorNext(code),
                Partial = picked.ToList(),
                ReqId = reqId,
                ElapsedMs = started.ElapsedMilliseconds,
            };
        }

        int level = 0;
        bool degraded = false;
        try
        {
            Push(Attempt(false, cfg.Dbl("temperature", 0.9), null), "model");
        }
        catch (MWException exc) { return Failure(exc.Code, exc.Fmt); }
        catch (Exception exc) { return Failure("MW-E999", new Dictionary<string, string> { ["detail"] = exc.Message }); }
        log?.Info("gen", "req_id=" + reqId + " attempt=0 level=0 picked=" + picked.Count + " " + log.ContextBrief(context));

        var retryN = Math.Max(0, cfg.Int("degrade_retry_n", 1));
        for (int i = 0; i < retryN; i++)
        {
            if (picked.Count >= AppInfo.CandidateCount) break;
            if (cancel.IsCancellationRequested) break;
            degraded = true;
            level = 1;
            try
            {
                Push(Attempt(false, cfg.Dbl("temperature", 0.9) + 0.05, null, "这次三条必须差异更大。"), "retry");
            }
            catch { log?.Warn("gen", "req_id=" + reqId + " level=1 attempt_failed"); }
            log?.Info("gen", "req_id=" + reqId + " attempt=" + (i + 1) + " level=1 picked=" + picked.Count);
        }

        var fills = !cfg.Bool("degrade_parallel_fill", true)
            ? 0
            : Math.Max(0, cfg.Int("degrade_parallel_attempts", 2));
        for (int i = 0; i < fills; i++)
        {
            if (picked.Count >= AppInfo.CandidateCount) break;
            if (cancel.IsCancellationRequested) break;
            degraded = true;
            level = 2;
            var avoid = picked.Select(p => p.Text).ToList();
            try
            {
                Push(Attempt(true, cfg.Dbl("temperature", 0.9) + 0.1, avoid), "fill");
            }
            catch { log?.Warn("gen", "req_id=" + reqId + " level=2 attempt_failed"); }
            log?.Info("gen", "req_id=" + reqId + " attempt=f" + (i + 1) + " level=2 picked=" + picked.Count);
        }

        if (picked.Count < AppInfo.CandidateCount && cfg.Bool("local_fallback", false))
        {
            degraded = true;
            level = 3;
            Push(LocalFallback, "local");
        }

        var elapsed = started.ElapsedMilliseconds;
        if (picked.Count < AppInfo.CandidateCount)
        {
            var got = picked.Count.ToString();
            log?.Warn("gen", "req_id=" + reqId + " failed=MW-E121 got=" + got + " level=" + level + " elapsed_ms=" + elapsed);
            return new GenerationResult
            {
                Ok = false,
                Code = "MW-E121",
                MessageZh = ErrorCatalog.ErrorText("MW-E121", new Dictionary<string, string> { ["got"] = got }),
                NextZh = ErrorCatalog.ErrorNext("MW-E121"),
                Partial = picked.ToList(),
                Degraded = degraded,
                DegradeLevel = level,
                ReqId = reqId,
                ElapsedMs = elapsed,
            };
        }
        log?.Info("gen", "req_id=" + reqId + " attempt=f level=" + level + " elapsed_ms=" + elapsed + " n=" + picked.Count +
                           " degraded=" + degraded.ToString().ToLowerInvariant() + " style=" + (ctx.Style ?? "default"));
        return new GenerationResult
        {
            Ok = true,
            Candidates = picked.Take(AppInfo.CandidateCount).ToList(),
            Degraded = degraded,
            DegradeLevel = level,
            ElapsedMs = elapsed,
            Style = ctx.Style ?? "default",
            ReqId = reqId,
        };
    }
}
