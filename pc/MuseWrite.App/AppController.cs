using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Text.Json.Nodes;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using MuseWrite.Core;

namespace MuseWrite.App;

public sealed class AppController
{
    public JsonObject Cfg { get; private set; }
    public string ConfigFile { get; }
    public MwLogger Log { get; private set; }
    public PromptPack Pack { get; }
    public OverlayWindow? Overlay { get; private set; }
    public FloatBallWindow? Ball { get; private set; }
    public SettingsWindow? Settings { get; set; }
    public ContextReviewWindow? ContextView { get; set; }
    public string LastSourceLabel { get; private set; } = "";
    public GenerationResult? Result { get; private set; }
    public IntPtr TargetHwnd { get; private set; }

    private readonly string[] _args;
    private TrayController? _tray;
    private HotkeyManager? _hotkeys;
    private EventWaitHandle? _openEvent;
    private CancellationTokenSource? _cancelCts;
    private Task? _worker;
    private System.Threading.Timer? _foregroundTimer;
    private long _lastEditorHwnd;
    private volatile bool _quit;
    private int _hotkeyErrorCount;

    private static readonly HashSet<string> IgnoredForegroundClasses = new()
    {
        "Shell_TrayWnd", "Shell_SecondaryTrayWnd", "Progman", "WorkerW", "MultitaskingViewFrame",
        "ForegroundStaging", "Windows.UI.Core.CoreWindow", "ApplicationFrameWindow_Taskbar", "TkTopLevel",
    };

    public AppController(JsonObject cfg, string configFile, string[] args)
    {
        Cfg = cfg;
        ConfigFile = configFile;
        _args = args;
        Pack = Prompt.LoadPack();
        Log = new MwLogger(cfg);
    }

    public void Start(string[] args, EventWaitHandle? openEvent)
    {
        _openEvent = openEvent;
        ErrorCatalog.Load();
        Log.Info("app", "start version=" + AppInfo.Version + " config=" + ConfigFile);
        Overlay = new OverlayWindow(this);
        Ball = new FloatBallWindow(this);
        _tray = new TrayController(this);
        _hotkeys = new HotkeyManager();
        var errors = RegisterHotkeys();
        _hotkeyErrorCount = errors.Count;
        if (errors.Count > 0) ShowHotkeyWarnings(errors);
        StartForegroundTracking();
        if (openEvent is not null) WatchOpenEvent(openEvent);
        CheckUpdateAsync();

        var showHint = true;
        Task.Delay(250).ContinueWith(_ => Dispatcher().BeginInvoke(() =>
        {
            if (showHint && Overlay is not null) Overlay.ShowStartupHint();
        }));
        Task.Delay(200).ContinueWith(_ => Dispatcher().BeginInvoke(() =>
        {
            if (Ball is not null)
            {
                if (Cfg.Bool("ball_enabled", true)) Ball.ShowBall();
                else Ball.HideBall();
            }
        }));
        if (args.Contains("--settings"))
            Task.Delay(120).ContinueWith(_ => Dispatcher().BeginInvoke(OpenSettings));
        if (args.Contains("--generate"))
            Task.Delay(400).ContinueWith(_ => Dispatcher().BeginInvoke(() => Generate()));
        if (args.Contains("--smoke")) _ = RunSmokeAsync(args);
    }

    private static string ArgValue(string[] args, string name)
    {
        for (int i = 0; i < args.Length - 1; i++)
            if (args[i] == name) return args[i + 1];
        return "";
    }

    private static void RenderWindow(Window win, string path)
    {
        try
        {
            win.UpdateLayout();
            if (win.Content is not FrameworkElement content) return;
            var w = (int)Math.Ceiling(content.ActualWidth);
            var h = (int)Math.Ceiling(content.ActualHeight);
            if (w <= 0 || h <= 0) return;
            var dpi = VisualTreeHelper.GetDpi(win);
            var rtb = new RenderTargetBitmap((int)Math.Ceiling(w * dpi.DpiScaleX), (int)Math.Ceiling(h * dpi.DpiScaleY),
                96 * dpi.DpiScaleX, 96 * dpi.DpiScaleY, PixelFormats.Pbgra32);
            rtb.Render(content);
            var enc = new PngBitmapEncoder();
            enc.Frames.Add(BitmapFrame.Create(rtb));
            using var fs = File.Create(path);
            enc.Save(fs);
        }
        catch { }
    }

    private async Task RunSmokeAsync(string[] args)
    {
        try
        {
            await RunSmokeCoreAsync(args);
        }
        catch (Exception exc)
        {
            Log.Exception("smoke", exc, "smoke exception");
            Quit();
        }
    }

    private async Task RunSmokeCoreAsync(string[] args)
    {
        await Task.Delay(900);
        Log.Info("smoke", "begin");
        var report = new JsonObject();
        var previewDir = ArgValue(args, "--preview-dir");
        var reportPath = ArgValue(args, "--smoke-report");
        report["hotkey_errors"] = _hotkeyErrorCount;
        // 1) overlay sample result
        Overlay?.ShowResult(new GenerationResult
        {
            Ok = true,
            Candidates = new List<CandidateItem>
            {
                new() { Id = 0, Text = "他把窗推开一条缝，雨声立刻涌进来。", Source = "model" },
                new() { Id = 1, Text = "桌上的茶已经凉透，他端起来又放下。", Source = "model" },
                new() { Id = 2, Text = "门外传来两下敲门声，随后停住了。", Source = "model" },
            },
            Degraded = false, DegradeLevel = 0, ElapsedMs = 18, Style = "default",
        });
        await Task.Delay(300);
        report["overlay_kind"] = Overlay?.Kind ?? "";
        report["overlay_cards"] = Overlay?.CardCount ?? 0;
        report["overlay_first_text_ok"] = (Overlay?.FirstCardText ?? "").Contains("雨声");
        report["overlay_visible"] = Overlay?.IsVisible == true;
        report["overlay_status"] = Overlay?.StatusText ?? "";
        Log.Info("smoke", "overlay sample shown");
        if (!string.IsNullOrEmpty(previewDir))
        {
            Directory.CreateDirectory(previewDir);
            RenderWindow(Overlay!, Path.Combine(previewDir, "overlay.png"));
        }
        // 2) settings window
        OpenSettings();
        await Task.Delay(600);
        Log.Info("smoke", "settings opened=" + (Settings is not null));
        report["settings_open"] = Settings is not null;
        report["settings_tabs"] = Settings?.PageCount ?? 0;
        if (Settings is not null)
        {
            if (!string.IsNullOrEmpty(previewDir))
            {
                RenderWindow(Settings, Path.Combine(previewDir, "settings.png"));
                for (int i = 1; i < Settings.PageCount; i++)
                {
                    Settings.SelectTab(i);
                    await Task.Delay(120);
                    RenderWindow(Settings, Path.Combine(previewDir, "settings_" + i + ".png"));
                    Log.Info("smoke", "rendered settings tab " + i);
                }
                Settings.SelectTab(0);
                await Task.Delay(120);
            }
            report["settings_check"] = Settings.SmokeCheck();
            Log.Info("smoke", "settings smoke check done");
        }
        // 3) generation (uses configured context source; mock server expected in smoke fixture)
        Result = null;
        Generate();
        Log.Info("smoke", "generate triggered");
        var deadline = Environment.TickCount64 + 8000;
        while (Result is null && Environment.TickCount64 < deadline) await Task.Delay(80);
        report["generate_ok"] = Result?.Ok == true;
        report["generate_code"] = Result?.Code ?? "";
        report["generate_candidates"] = Result?.Candidates.Count ?? 0;
        report["generate_source"] = LastSourceLabel;
        report["generate_degraded"] = Result?.Degraded ?? false;
        try
        {
            var models = ApiClient.ListModels(Cfg, Log);
            report["models_count"] = models.Count;
            report["models"] = new JsonArray(models.Select(m => (JsonNode)m).ToArray());
        }
        catch (Exception exc) { report["models_error"] = exc.Message; }
        // 3.5) 上下文与查错窗口：自动查错 + 红/紫高亮
        try
        {
            OpenContextReview(true);
            var proofDeadline = Environment.TickCount64 + 8000;
            while ((ContextView is null || ContextView.IsChecking || !ContextView.IsChecked) && Environment.TickCount64 < proofDeadline)
                await Task.Delay(80);
            await Task.Delay(120);
            report["context_window_open"] = ContextView is not null;
            report["context_auto_check_done"] = ContextView?.IsChecked == true;
            report["context_length"] = ContextView?.ContextLength ?? 0;
            report["context_issues"] = ContextView?.IssueCount ?? 0;
            report["context_red_highlights"] = ContextView?.RedHighlights ?? 0;
            report["context_purple_highlights"] = ContextView?.PurpleHighlights ?? 0;
            report["context_result_title"] = ContextView?.ResultTitle ?? "";
            if (!string.IsNullOrEmpty(previewDir) && ContextView is not null)
                RenderWindow(ContextView, Path.Combine(previewDir, "context_review.png"));
            ContextView?.Close();
            await Task.Delay(100);
        }
        catch (Exception exc) { report["context_error"] = exc.Message; }
        if (!string.IsNullOrEmpty(previewDir) && Overlay is not null)
            RenderWindow(Overlay, Path.Combine(previewDir, "overlay_result.png"));
        // 4) 桌面回填冒烟：WinForms TextBox 选区读取 + 写回（锁定桌面下可能受限，记入报告）
        if (args.Contains("--smoke-writeback"))
        {
            try
            {
                Overlay?.Hide();
                var wb = await RunWritebackSmokeAsync();
                report["writeback"] = wb;
            }
            catch (Exception exc) { report["writeback_error"] = exc.Message; }
        }
        await Task.Delay(200);
        if (!string.IsNullOrEmpty(reportPath))
        {
            try
            {
                Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(reportPath))!);
                File.WriteAllText(reportPath, JsonSerializer.Serialize(report, AppInfo.Pretty));
            }
            catch { }
        }
        Log.Info("smoke", "report written, quitting");
        Quit();
    }

    private async Task<JsonObject> RunWritebackSmokeAsync()
    {
        var r = new JsonObject();
        var form = new System.Windows.Forms.Form
        {
            Width = 380, Height = 100, Left = 200, Top = 200, StartPosition = System.Windows.Forms.FormStartPosition.Manual,
            Text = "MW smoke edit",
        };
        var tb = new System.Windows.Forms.TextBox { Text = "MuseWrite 回填测试", Dock = System.Windows.Forms.DockStyle.Fill, Multiline = true };
        form.Controls.Add(tb);
        form.Show();
        form.Activate();
        tb.Focus();
        tb.SelectAll();
        await Task.Delay(500);
        var hwnd = form.Handle;
        r["focus_ok"] = Win32.RefocusWindow(hwnd);
        var (sel, _) = Win32.CaptureSelection(Log, 800);
        r["selection_len"] = sel.Length;
        r["selection_text"] = sel;
        r["clipboard_set"] = Win32.ClipboardSetText("回填测试-123");
        r["send_input"] = Win32.SendCtrl(Win32.VkV);
        await Task.Delay(350);
        r["textbox_text"] = tb.Text;
        form.Close();
        return r;
    }

    private static Dispatcher Dispatcher() => System.Windows.Application.Current.Dispatcher;

    private void WatchOpenEvent(EventWaitHandle ev)
    {
        Task.Run(() =>
        {
            while (!_quit)
            {
                try
                {
                    if (ev.WaitOne(500)) Dispatcher().BeginInvoke(OpenSettings);
                }
                catch { break; }
            }
        });
    }

    private void StartForegroundTracking()
    {
        _foregroundTimer = new System.Threading.Timer(_ =>
        {
            try
            {
                var h = Win32.GetForegroundWindow();
                if (h != IntPtr.Zero && Win32.WindowPid(h) != Environment.ProcessId)
                {
                    var cls = Win32.WindowClassName(h);
                    if (!string.IsNullOrEmpty(cls) && !IgnoredForegroundClasses.Contains(cls))
                        Interlocked.Exchange(ref _lastEditorHwnd, h.ToInt64());
                }
            }
            catch { }
        }, null, 260, 220);
    }

    private IntPtr LastEditorHwnd
    {
        get
        {
            var v = Interlocked.Read(ref _lastEditorHwnd);
            return new IntPtr(v);
        }
    }

    public List<HotkeyError> RegisterHotkeys()
    {
        if (_hotkeys is null) return new List<HotkeyError>();
        _hotkeys.Stop();
        if (!Cfg.Bool("hotkeys_enabled", true))
        {
            Log.Info("hotkey", "总开关关闭，未注册任何热键");
            return new List<HotkeyError>();
        }
        var bindings = new Dictionary<int, (int mods, int vk, Action callback)>();
        void Add(int id, string? spec, Action callback)
        {
            try
            {
                var (mods, vk) = Hotkeys.ParseHotkey(spec);
                bindings[id] = (mods, vk, callback);
            }
            catch (Exception exc)
            {
                Log.Warn("hotkey", "解析失败 " + spec + "：" + exc.Message);
            }
        }
        Add(1, Cfg.Str("hotkey_generate"), () => Dispatcher().BeginInvoke(() => Generate()));
        Add(2, Cfg.Str("hotkey_insert_1"), () => Dispatcher().BeginInvoke(() => Insert(0)));
        Add(3, Cfg.Str("hotkey_insert_2"), () => Dispatcher().BeginInvoke(() => Insert(1)));
        Add(4, Cfg.Str("hotkey_insert_3"), () => Dispatcher().BeginInvoke(() => Insert(2)));
        Add(101, "Ctrl+Alt+Up", () => Dispatcher().BeginInvoke(() => Overlay?.Move(-1)));
        Add(102, "Ctrl+Alt+Down", () => Dispatcher().BeginInvoke(() => Overlay?.Move(1)));
        Add(103, "Ctrl+Alt+Enter", () => Dispatcher().BeginInvoke(() => Insert(Overlay?.Index ?? 0)));
        Add(104, Cfg.Str("hotkey_hide", "Ctrl+Alt+X"), () => Dispatcher().BeginInvoke(() => Overlay?.Hide()));
        Add(105, Cfg.Str("hotkey_settings", "Ctrl+Alt+S"), () => Dispatcher().BeginInvoke(OpenSettings));
        var errors = _hotkeys.StartWithErrors(bindings);
        foreach (var err in errors) Log.Warn("hotkey", "注册失败 " + err.Label + " code=" + err.Code);
        Log.Info("hotkey", "registered=" + (bindings.Count - errors.Count) + "/" + bindings.Count);
        return errors;
    }

    private void ShowHotkeyWarnings(List<HotkeyError> errors)
    {
        Task.Delay(900).ContinueWith(_ => Dispatcher().BeginInvoke(() =>
        {
            try
            {
                var labels = string.Join("、", errors.Select(e => e.Label + "（错误码 " + e.Code + "）"));
                var text = ErrorCatalog.ErrorText("MW-E170") + "\n" + labels + "\n" + ErrorCatalog.ErrorNext("MW-E170");
                System.Windows.MessageBox.Show(text, AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Warning);
            }
            catch { }
        }));
    }

    public void ApplyConfig(JsonObject cfg)
    {
        var problems = Config.ValidateConfig(cfg);
        if (problems.Count > 0) throw new ArgumentException(string.Join("；", problems));
        var saved = Config.SaveConfig(ConfigFile, cfg);
        Cfg = (JsonObject)cfg.DeepClone();
        Log = new MwLogger(Cfg);
        Log.Info("config", "saved " + saved);
        RegisterHotkeys();
        if (Ball is not null)
        {
            if (Cfg.Bool("ball_enabled", true)) Ball.ShowBall();
            else Ball.HideBall();
        }
    }

    private IntPtr PickEditorHwnd()
    {
        var last = LastEditorHwnd;
        if (last != IntPtr.Zero && Win32.WindowAlive(last)) return last;
        var fg = Win32.GetForegroundWindow();
        if (fg != IntPtr.Zero && Win32.WindowPid(fg) != Environment.ProcessId &&
            !IgnoredForegroundClasses.Contains(Win32.WindowClassName(fg)))
            return fg;
        return IntPtr.Zero;
    }

    public (string text, IntPtr hwnd) GatherContext()
    {
        var src = Cfg.Str("context_source", "auto");
        if (src is not ("auto" or "accessibility" or "clipboard" or "file")) src = "auto";
        var log = Log;
        LastSourceLabel = "未知";
        if (src == "file")
        {
            try
            {
                var text = Prompt.ReadContextFile(Cfg.Str("context_file"));
                LastSourceLabel = "指定文件";
                log.Info("capture", "source=file chars=" + text.Length + " " + log.ContextBrief(text));
                return (text, Win32.GetForegroundWindow());
            }
            catch (Exception exc)
            {
                log.Warn("capture", "source=file failed: " + exc.Message);
                return ("", Win32.GetForegroundWindow());
            }
        }
        if (src == "clipboard")
        {
            var text = Win32.ClipboardGetText();
            LastSourceLabel = "剪贴板";
            log.Info("capture", "source=clipboard chars=" + text.Length + " " + log.ContextBrief(text));
            return (text, Win32.GetForegroundWindow());
        }
        var hwnd = PickEditorHwnd();
        var got = "";
        if (hwnd != IntPtr.Zero)
        {
            got = Win32.CopyTextFromWindow(hwnd, false, log);
            if (got.Trim().Length >= 2) LastSourceLabel = "输入框";
            else
            {
                var full = Win32.CopyTextFromWindow(hwnd, true, log);
                if (full.Trim().Length >= 2) { got = full; LastSourceLabel = "输入框"; }
            }
        }
        if (got.Trim().Length < 2)
        {
            if (src == "auto")
            {
                try
                {
                    var ftext = Prompt.ReadContextFile(Cfg.Str("context_file"));
                    if (ftext.Trim().Length >= 2)
                    {
                        LastSourceLabel = "指定文件";
                        log.Info("capture", "source=file(fallback) chars=" + ftext.Length);
                        return (ftext, hwnd != IntPtr.Zero ? hwnd : Win32.GetForegroundWindow());
                    }
                }
                catch { }
            }
            LastSourceLabel = "未取到";
        }
        log.Info("capture", "gather done source=" + LastSourceLabel + " chars=" + got.Length);
        return (got, hwnd != IntPtr.Zero ? hwnd : Win32.GetForegroundWindow());
    }

    public void Generate(string customPrompt = "")
    {
        if (_worker is not null && !_worker.IsCompleted)
        {
            Overlay?.ShowNote("正在续写，等这一批出来再点。");
            return;
        }
        var (text, hwnd) = GatherContext();
        TargetHwnd = hwnd != IntPtr.Zero ? hwnd : Win32.GetForegroundWindow();
        var limit = Math.Max(0, Cfg.Int("context_chars", 1200));
        var context = Prompt.TrimContext(text, limit);
        if (context.Trim().Length == 0)
        {
            var srcLabel = LastSourceLabel;
            var msg = "没有取到上文（来源：" + srcLabel + "）。";
            if (srcLabel is "输入框" or "未取到" or "未知")
                msg += "请先在输入框里写上正文，光标停在里面，再点「续」球；如果刚点过别处，点回输入框再试。";
            else if (srcLabel == "剪贴板")
                msg += "当前设置为只用剪贴板：先复制一段文字再生成。";
            else if (srcLabel == "指定文件")
                msg += "当前设置为只用文件：检查「上文文件」路径是否存在、文件是否为空。";
            Overlay?.ShowError(msg, "也可以在设置 →「从哪儿取上文」里换一种来源。");
            Log.Warn("gen", "context_empty source=" + srcLabel + " chars=0");
            return;
        }
        try { LastContextStore.Save(context, LastSourceLabel); } catch { }
        _cancelCts?.Dispose();
        _cancelCts = new CancellationTokenSource();
        var token = _cancelCts.Token;
        var reqId = Guid.NewGuid().ToString("N")[..8];
        var style = Cfg.Str("style_preset", "default");
        Log.Info("gen", "req_id=" + reqId + " start style=" + style);
        Overlay?.ShowBusy();
        var ctx = new GenerationContext
        {
            Context = context,
            Style = string.IsNullOrEmpty(style) ? "default" : style,
            CustomPrompt = customPrompt ?? "",
            AuthorHints = Prompt.PreferenceHints(Cfg),
        };
        _worker = Task.Run(() =>
        {
            GenerationResult res;
            try
            {
                res = ApiClient.GenerateWithFallback(Pack, Cfg, ctx,
                    (messages, temperature) => ApiClient.ChatCompletion(Cfg, messages, temperature, Log, reqId, token),
                    Log, reqId, token);
            }
            catch (Exception exc)
            {
                Log.Exception("gen", exc, "生成线程异常");
                res = new GenerationResult
                {
                    Ok = false,
                    Code = "MW-E999",
                    MessageZh = ErrorCatalog.ErrorText("MW-E999", new Dictionary<string, string> { ["detail"] = exc.Message }),
                    NextZh = ErrorCatalog.ErrorNext("MW-E999"),
                    ReqId = reqId,
                };
            }
            Dispatcher().BeginInvoke(() => OnResult(res));
        });
    }

    private void OnResult(GenerationResult res)
    {
        Result = res;
        if (!res.Ok)
        {
            var partial = res.Partial;
            if (partial.Count > 0)
            {
                var partialRes = new GenerationResult
                {
                    Ok = true,
                    Candidates = partial,
                    Degraded = true,
                    DegradeLevel = res.DegradeLevel != 0 ? res.DegradeLevel : 2,
                    ElapsedMs = res.ElapsedMs,
                    Style = Cfg.Str("style_preset", "default"),
                };
                Overlay?.ShowResult(partialRes,
                    res.MessageZh + "（先给你已有的 " + partial.Count + " 条）",
                    res.NextZh);
                return;
            }
            Overlay?.ShowError(res.MessageZh.Length > 0 ? res.MessageZh : ErrorCatalog.ErrorText("MW-E999"), res.NextZh);
            return;
        }
        Overlay?.ShowResult(res);
    }

    /// <summary>最近一次上文：优先取持久化的；为空时按 context_source 尝试读文件 / 剪贴板。</summary>
    public LastContextSnapshot ResolveLastContext()
    {
        var snap = LastContextStore.Load();
        if (!string.IsNullOrWhiteSpace(snap.Text)) return snap;
        var src = Cfg.Str("context_source", "auto");
        string text = "", label = "";
        try
        {
            if (src == "file")
            {
                text = Prompt.ReadContextFile(Cfg.Str("context_file"));
                label = "指定文件";
            }
            else if (src == "clipboard")
            {
                text = Win32.ClipboardGetText();
                label = "剪贴板";
            }
        }
        catch (Exception exc)
        {
            Log.Warn("context", "resolve fallback failed: " + exc.Message);
        }
        if (text.Trim().Length >= 2)
        {
            var trimmed = Prompt.TrimContext(text, Math.Max(0, Cfg.Int("context_chars", 1200)));
            if (trimmed.Trim().Length > 0)
            {
                LastContextStore.Save(trimmed, label);
                snap = LastContextStore.Load();
            }
        }
        return snap;
    }

    public void OpenContextReview(bool autoCheck)
    {
        if (ContextView is not null)
        {
            try
            {
                if (ContextView.WindowState == WindowState.Minimized) ContextView.WindowState = WindowState.Normal;
                ContextView.Show();
                ContextView.Activate();
                if (autoCheck) _ = ContextView.StartCheckAsync();
                return;
            }
            catch { }
        }
        ContextView = new ContextReviewWindow(this, autoCheck);
        ContextView.Show();
    }

    public void Insert(int index)
    {
        if (Result is null || !Result.Ok)
        {
            Overlay?.ShowNote("还没有候选。先按 " + Cfg.Str("hotkey_generate", "Ctrl+Alt+Space") + " 生成三条。");
            return;
        }
        if (index < 0 || index >= Result.Candidates.Count) return;
        var text = Result.Candidates[index].Text;
        var code = InsertText(text);
        if (code is null) Overlay?.Hide();
        else Overlay?.ShowError(ErrorCatalog.ErrorText(code), ErrorCatalog.ErrorNext(code), keep: true);
    }

    public string? InsertText(string text)
    {
        var mode = Cfg.Str("insert_mode", "clipboard_paste");
        if (mode == "clipboard_only")
        {
            if (Win32.ClipboardSetText(text))
            {
                Overlay?.ShowNote("已复制到剪贴板，手动 Ctrl+V 一下。");
                return null;
            }
            return "MW-E130";
        }
        var hwnd = TargetHwnd;
        if (!Win32.WindowAlive(hwnd))
        {
            hwnd = Win32.GetForegroundWindow();
            if (!Win32.WindowAlive(hwnd))
            {
                Win32.ClipboardSetText(text);
                return "MW-E132";
            }
        }
        var backup = "";
        if (Cfg.Bool("insert_clipboard_restore", true)) backup = Win32.ClipboardGetText();
        if (Cfg.Bool("insert_restore_focus", true))
        {
            Win32.ActivateWindow(hwnd);
            Thread.Sleep(80);
        }
        if (!Win32.ClipboardSetText(text))
        {
            Log.Error("insert", "clipboard_access_denied hwnd=0x" + hwnd.ToInt64().ToString("x"));
            return "MW-E130";
        }
        var delay = Math.Max(0, Cfg.Int("insert_paste_delay_ms", 60));
        if (delay > 0) Thread.Sleep(delay);
        if (!Win32.SendCtrl(Win32.VkV))
        {
            Log.Error("insert", "sendinput_failed hwnd=0x" + hwnd.ToInt64().ToString("x"));
            return "MW-E131";
        }
        if (!string.IsNullOrEmpty(backup) && Cfg.Bool("insert_clipboard_restore", true))
        {
            Task.Delay(700).ContinueWith(_ => { try { Win32.ClipboardSetText(backup); } catch { } });
        }
        Log.Info("insert", "hwnd=0x" + hwnd.ToInt64().ToString("x") + " len=" + text.Length + " mode=" + mode);
        return null;
    }

    public void OpenSettings()
    {
        if (Settings is not null)
        {
            try
            {
                if (Settings.WindowState == WindowState.Minimized) Settings.WindowState = WindowState.Normal;
                Settings.Show();
                Settings.Activate();
                return;
            }
            catch { }
        }
        Settings = new SettingsWindow(this);
        Settings.Show();
    }

    public void Quit()
    {
        _quit = true;
        try { _tray?.Dispose(); } catch { }
        try { _hotkeys?.Stop(); } catch { }
        try { _foregroundTimer?.Dispose(); } catch { }
        try { _cancelCts?.Cancel(); } catch { }
        try { System.Windows.Application.Current.Shutdown(); } catch { }
    }

    // ---------- 在线更新（只提示，不自动装） ----------
    private static readonly HttpClient UpdateHttp = new() { Timeout = TimeSpan.FromSeconds(10) };

    private static bool Newer(string latest, string current)
    {
        var a = latest.Split('.').Select(x => int.TryParse(x, out var n) ? n : 0).ToArray();
        var b = current.Split('.').Select(x => int.TryParse(x, out var n) ? n : 0).ToArray();
        for (int i = 0; i < Math.Max(a.Length, b.Length); i++)
        {
            var x = i < a.Length ? a[i] : 0;
            var y = i < b.Length ? b[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private async void CheckUpdateAsync()
    {
        try
        {
            using var req = new HttpRequestMessage(HttpMethod.Get,
                "https://api.github.com/repos/fyhbauyg/muse-write/releases/latest");
            req.Headers.TryAddWithoutValidation("Accept", "application/vnd.github+json");
            req.Headers.TryAddWithoutValidation("User-Agent", "MuseWrite");
            using var resp = await UpdateHttp.SendAsync(req);
            if (!resp.IsSuccessStatusCode) return;
            var text = await resp.Content.ReadAsStringAsync();
            var data = JsonNode.Parse(text) as JsonObject;
            if (data is null) return;
            var tag = data.Str("tag_name").Trim().TrimStart('v', 'V');
            var page = data.Str("html_url");
            var notes = data.Str("body");
            if (notes.Length > 400) notes = notes[..400];
            var assetUrl = "";
            if (data["assets"] is JsonArray assets)
            {
                var cands = new List<string>();
                foreach (var it in assets)
                {
                    if (it is not JsonObject a) continue;
                    var name = a.Str("name");
                    var url = a.Str("browser_download_url");
                    if (string.IsNullOrEmpty(url)) continue;
                    if (name.EndsWith("-pc.exe", StringComparison.OrdinalIgnoreCase)) cands.Insert(0, url);
                    else if (name.EndsWith("-setup.exe", StringComparison.OrdinalIgnoreCase)) cands.Add(url);
                }
                if (cands.Count > 0) assetUrl = cands[0];
            }
            if (string.IsNullOrEmpty(tag)) return;
            if (Newer(tag, AppInfo.Version))
                Dispatcher().BeginInvoke(() => ShowUpdateDialog(tag, page, notes, assetUrl));
        }
        catch { }
    }

    private void ShowUpdateDialog(string tag, string page, string notes, string assetUrl)
    {
        var win = new Window
        {
            Title = "有新版本 v" + tag,
            Width = 470, Height = 320, Background = System.Windows.Media.Brushes.WhiteSmoke,
            WindowStartupLocation = WindowStartupLocation.CenterScreen, Topmost = true,
            ResizeMode = ResizeMode.NoResize,
        };
        var panel = new System.Windows.Controls.StackPanel { Margin = new Thickness(14) };
        panel.Children.Add(new System.Windows.Controls.TextBlock
        {
            Text = "有新版本 v" + tag, FontSize = 16, FontWeight = FontWeights.Bold, Margin = new Thickness(0, 0, 0, 4),
        });
        panel.Children.Add(new System.Windows.Controls.TextBlock
        {
            Text = "当前版本 v" + AppInfo.Version + "　→　最新 v" + tag,
            Foreground = System.Windows.Media.Brushes.Gray,
        });
        var box = new System.Windows.Controls.TextBox
        {
            Text = string.IsNullOrWhiteSpace(notes) ? "（这次没有写更新说明）" : notes.Trim(),
            IsReadOnly = true, TextWrapping = TextWrapping.Wrap, Height = 150, Margin = new Thickness(0, 8, 0, 8),
            VerticalScrollBarVisibility = System.Windows.Controls.ScrollBarVisibility.Auto,
        };
        panel.Children.Add(box);
        panel.Children.Add(new System.Windows.Controls.TextBlock
        {
            Text = "点「立即更新」会自动下载新版本并替换当前程序，完成后自动重启；不想现在更新就点「以后再说」。",
            Foreground = System.Windows.Media.Brushes.Gray, TextWrapping = TextWrapping.Wrap,
        });
        var row = new System.Windows.Controls.StackPanel
        {
            Orientation = System.Windows.Controls.Orientation.Horizontal,
            HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 12, 0, 0),
        };
        var later = new System.Windows.Controls.Button { Content = "以后再说", Margin = new Thickness(0, 0, 8, 0), Padding = new Thickness(10, 4, 10, 4) };
        later.Click += (_, _) => win.Close();
        var update = new System.Windows.Controls.Button { Content = "立即更新", Padding = new Thickness(10, 4, 10, 4) };
        update.Click += (_, _) => { win.Close(); StartSelfUpdate(assetUrl, page, tag); };
        var openPage = new System.Windows.Controls.Button { Content = "打开下载页", Padding = new Thickness(10, 4, 10, 4) };
        openPage.Click += (_, _) => { if (!string.IsNullOrEmpty(page)) Process.Start(new ProcessStartInfo(page) { UseShellExecute = true }); win.Close(); };
        row.Children.Add(openPage);
        row.Children.Add(later);
        row.Children.Add(update);
        panel.Children.Add(row);
        win.Content = panel;
        win.Show();
    }

    private void StartSelfUpdate(string assetUrl, string page, string tag)
    {
        if (string.IsNullOrEmpty(assetUrl))
        {
            if (!string.IsNullOrEmpty(page)) { try { Process.Start(new ProcessStartInfo(page) { UseShellExecute = true }); } catch { } }
            return;
        }
        var win = new Window
        {
            Title = "正在更新到 v" + tag, Width = 420, Height = 150, Topmost = true,
            WindowStartupLocation = WindowStartupLocation.CenterScreen, ResizeMode = ResizeMode.NoResize,
        };
        var panel = new System.Windows.Controls.StackPanel { Margin = new Thickness(14) };
        var note = new System.Windows.Controls.TextBlock { Text = "正在下载 v" + tag + " …", FontSize = 14 };
        var bar = new System.Windows.Controls.ProgressBar { Maximum = 100, Height = 18, Margin = new Thickness(0, 8, 0, 8) };
        var tip = new System.Windows.Controls.TextBlock { Text = "下载完成后会自动替换并重启，配置不会丢。", Foreground = System.Windows.Media.Brushes.Gray, TextWrapping = TextWrapping.Wrap };
        panel.Children.Add(note);
        panel.Children.Add(bar);
        panel.Children.Add(tip);
        win.Content = panel;
        win.Show();

        void Fail(string message)
        {
            Dispatcher().BeginInvoke(() => { tip.Text = "下载失败：" + message; tip.Foreground = System.Windows.Media.Brushes.Firebrick; });
        }
        Task.Run(async () =>
        {
            try
            {
                var target = Path.Combine(Path.GetTempPath(), "MuseWrite-update-" + tag + ".exe");
                using var req = new HttpRequestMessage(HttpMethod.Get, assetUrl);
                req.Headers.TryAddWithoutValidation("User-Agent", "MuseWrite");
                using var resp = await UpdateHttp.SendAsync(req, HttpCompletionOption.ResponseHeadersRead);
                if (!resp.IsSuccessStatusCode) throw new Exception("HTTP " + (int)resp.StatusCode);
                var total = resp.Content.Headers.ContentLength ?? 0;
                long done = 0;
                await using (var input = await resp.Content.ReadAsStreamAsync())
                await using (var output = File.Create(target))
                {
                    var buf = new byte[64 * 1024];
                    int n;
                    while ((n = await input.ReadAsync(buf)) > 0)
                    {
                        await output.WriteAsync(buf.AsMemory(0, n));
                        done += n;
                        if (total > 0)
                        {
                            var pct = (int)Math.Min(100, done * 100 / total);
                            Dispatcher().BeginInvoke(() => bar.Value = pct);
                        }
                    }
                }
                if (new FileInfo(target).Length < 1_000_000) throw new Exception("下载的文件太小");
                Log.Info("update", "downloaded " + new FileInfo(target).Length + " bytes -> " + target);
                Dispatcher().BeginInvoke(() => ApplyUpdate(target));
            }
            catch (Exception exc)
            {
                Log.Error("update", "下载失败 " + exc.Message);
                Fail(exc.Message);
            }
        });
    }

    private void ApplyUpdate(string newPath)
    {
        try
        {
            var cur = Environment.ProcessPath ?? Process.GetCurrentProcess().MainModule?.FileName ?? "";
            if (string.IsNullOrEmpty(cur)) throw new Exception("找不到当前程序路径");
            var backup = cur + ".old";
            try { if (File.Exists(backup)) File.Delete(backup); } catch { }
            File.Move(cur, backup);
            try { File.Copy(newPath, cur, true); }
            catch
            {
                if (!File.Exists(cur) && File.Exists(backup)) File.Move(backup, cur);
                throw;
            }
            Log.Info("update", "replaced " + cur + " (backup " + backup + ")");
            Process.Start(new ProcessStartInfo(cur) { UseShellExecute = true });
            Quit();
        }
        catch (Exception exc)
        {
            Log.Error("update", "替换失败 " + exc.Message);
            System.Windows.MessageBox.Show("替换程序失败：" + exc.Message + "\n\n可以手动下载：" + AppInfo.RepoUrl + "/releases/latest",
                "更新失败", MessageBoxButton.OK, MessageBoxImage.Error);
        }
    }
}
