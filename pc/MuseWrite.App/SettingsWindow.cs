using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using Microsoft.Win32;
using MuseWrite.Core;

namespace MuseWrite.App;

/// <summary>6 标签设置窗口（连接 / 采样 / 降级 / 回填 / 快捷键与触发 / 日志）。</summary>
public sealed class SettingsWindow : Window
{
    private static readonly Brush WinBg = new SolidColorBrush(Color.FromRgb(0xF3, 0xF3, 0xF3));
    private static readonly Brush CardBg = System.Windows.Media.Brushes.White;
    private static readonly Brush TextBrush = new SolidColorBrush(Color.FromRgb(0x1A, 0x1A, 0x1A));
    private static readonly Brush MutedBrush = new SolidColorBrush(Color.FromRgb(0x6B, 0x6B, 0x6B));
    private static readonly Brush CardBorderBrush = new SolidColorBrush(Color.FromRgb(0xE3, 0xE3, 0xE3));
    private static readonly Brush AccentBrush = new SolidColorBrush(Color.FromRgb(0x2F, 0x6F, 0x5B));

    private sealed class FieldRow
    {
        public string Key = "";
        public string Kind = "";
        public CheckBox? Check;
        public ComboBox? Combo;
        public ComboBox? EditableCombo;
        public TextBox? Box;
        public StackPanel? KeyPanel;
    }

    private static (string key, string label, string kind, string hint) F(string key, string label, string kind, string hint) =>
        (key, label, kind, hint);

    private static readonly (string name, (string key, string label, string kind, string hint)[] specs)[] Tabs =
    {
        ("连接", new[]
        {
            F("vendor_preset", "厂商预设", "vendor", "收录自 Chatbox 与 DSH 的厂商预置。选一个厂商会填入 API 主机、API 路径、默认模型、思考参数格式；之后仍可手动改。自定义模式默认 API 设定为空白。"),
            F("api_host", "API 主机", "str", "如 http://127.0.0.1:8080/v1 或 https://api.deepseek.com。默认留空；填了主机后空路径会自动补全 /chat/completions"),
            F("api_path", "API 路径", "str", "如 /chat/completions。留空时按主机自动补全；也可以直接粘贴完整接口到主机，系统会自动拆成主机+路径"),
            F("model", "模型名", "model", "从 /v1/models 拉取；取不到可直接手填"),
            F("api_key", "API 密钥", "keymanager", "当前厂商的密钥列表：掩码展示 Key 与备注，可添加/编辑/删除，点「使用」切换当前生效 Key；每个厂商各自保存自己的列表"),
            F("api_key_by_vendor", "各厂商密钥", "hidden", ""),
            F("request_extra_headers", "追加请求头", "headers", "每行一个：键 = 值；键名不能是 Authorization / Content-Type"),
            F("allow_insecure_http", "允许非环回 http", "bool", "环回地址（127.0.0.1 / localhost）永远允许"),
            F("schema_version", "配置版本", "readonly", "契约固定为 1"),
        }),
        ("采样", new[]
        {
            F("temperature", "温度", "float", "0.0 ~ 2.0，写小说 0.8~1.0"),
            F("top_p", "Top P", "float", "0.05 ~ 1.0"),
            F("max_tokens", "最大 tokens", "int", "32 ~ 2048，三条候选实测 200 以内"),
            F("thinking_effort", "思考强度", "enum", "默认「关闭」不思考；低/中/高为思考预算低 1024 / 中 4096 / 高 8192。仅控制请求参数，实际是否执行由模型和接口服务决定（本地代理若强制开关，以代理为准）"),
            F("thinking_api", "思考参数格式", "enum", "一般保持自动：Qwen3.x/Qwen3.5→enable_thinking+thinking_budget；OpenAI→reasoning_effort；DeepSeek→thinking；OpenRouter→reasoning。模型名自定义识别不到时可手动指定"),
            F("context_chars", "上文长度", "int", "从光标前最多取多少字，100 ~ 4000"),
            F("context_mode", "取上文方式", "enum", "当前只有 cursor_prefix（光标前文本）"),
            F("context_source", "从哪儿取上文", "enum", "自动＝选中文字 / 当前输入框整段 → 文件；剪贴板需单独选「只要剪贴板」"),
            F("context_file", "上文文件（txt / md / docx）", "file", "「从哪儿取上文」选「只要文件」或自动兜底时读它"),
            F("person_view", "人称与视角", "enum", "自由度 1：谁在说。自动＝跟随文风预设；第三人称客观＝只写外部动作，谁的心理都不写"),
            F("psych", "心理描写", "enum", "自由度 2：能不能写心里想什么。自动＝跟随文风预设"),
            F("style_preset", "文风", "style", "自由度 3：句子长什么样。读提示词包里的 [style.*] 段；下方可按你的文章自动推荐"),
            F("system_extra", "作者偏好（可空）", "text", "追加到 system 末尾，最多 200 字"),
            F("min_chars", "候选最短字数", "int", "短于这个值直接丢弃"),
            F("max_chars", "候选最长字数", "int", "超出按句号截断"),
            F("sentences_min", "最少句数", "int_readonly", "契约固定为 1"),
            F("sentences_max", "最多句数", "int", "契约固定为 3"),
            F("dedupe", "开启去重", "bool", "键相同或前缀包含时只留较长的一条"),
            F("candidate_count", "候选条数", "readonly", "契约固定为 3"),
        }),
        ("降级", new[]
        {
            F("connect_timeout_ms", "建连超时（ms）", "int", "1000 ~ 30000"),
            F("request_timeout_ms", "整请求超时（ms）", "int", "3000 ~ 180000"),
            F("retry_max", "网络重试次数", "int", "0 ~ 3，只用于网络/5xx"),
            F("degrade_retry_n", "整包重试次数", "int", "0 ~ 2，只有「不够 3 条」才用"),
            F("degrade_parallel_fill", "并发单条补足", "bool", "还差几条就并发补几次"),
            F("degrade_parallel_attempts", "补足并发数", "int", "1 ~ 4"),
            F("local_fallback", "内置句兜底", "bool", "默认关；开了才会用本地句子凑满 3 条"),
        }),
        ("回填", new[]
        {
            F("insert_mode", "回填方式", "enum", "clipboard_paste=剪贴板+Ctrl+V；clipboard_only=只复制"),
            F("insert_restore_focus", "粘贴前还原窗口", "bool", "先把刚才的编辑窗口还原为前台"),
            F("insert_paste_delay_ms", "写入后延迟（ms）", "int", "0 ~ 1000，写剪贴板到按 Ctrl+V 的间隔"),
            F("insert_clipboard_restore", "粘贴后还原剪贴板", "bool", "700ms 后把你原来的剪贴板还回去"),
            F("insert_append_at_cursor", "插在光标处", "bool", "关掉则追加到文末（PC 端由粘贴位置决定）"),
        }),
        ("快捷键与触发", new[]
        {
            F("hotkeys_enabled", "启用快捷键（总开关）", "bool", "关掉后所有快捷键都不生效；托盘和悬浮面板仍可用，再打开即恢复"),
            F("hotkey_settings", "打开设置的热键", "hotkey", "默认 Ctrl+Alt+S"),
            F("hotkey_hide", "收起面板的热键", "hotkey", "默认 Ctrl+Alt+X"),
            F("hotkey_generate", "生成热键", "hotkey", "点「捕获」后按下组合键，例如 Ctrl+Alt+Space"),
            F("hotkey_insert_1", "选第 1 条热键", "hotkey", "默认 Ctrl+Alt+1"),
            F("hotkey_insert_2", "选第 2 条热键", "hotkey", "默认 Ctrl+Alt+2"),
            F("hotkey_insert_3", "选第 3 条热键", "hotkey", "默认 Ctrl+Alt+3"),
            F("ball_enabled", "显示圆形悬浮球（「续」球）", "bool", "屏幕上常驻的圆球：左键单击续写、按住拖动、右键菜单；与手机端一致"),
            F("overlay_enabled", "显示结果面板", "bool", "关掉后只靠热键回填，不弹面板"),
            F("overlay_anchor", "悬浮窗位置", "enum", "cursor=光标附近，tray/fixed=右下角"),
            F("float_ball_enabled", "悬浮球（Android）", "bool", "PC 端不适用，仅保持双端字段一致"),
            F("float_ball_tap_action", "悬浮球点按（Android）", "enum", "PC 端不适用"),
            F("float_ball_long_press_action", "悬浮球长按（Android）", "enum", "PC 端不适用"),
            F("notification_enabled", "常驻通知（Android）", "bool", "PC 端不适用"),
        }),
        ("日志", new[]
        {
            F("log_enabled", "写日志", "bool", "关掉就不再落盘"),
            F("log_dir", "日志目录", "dir", "支持 %APPDATA% 这类环境变量"),
            F("log_level", "日志级别", "enum", "debug 会记请求头（密钥已打码）"),
            F("log_keep_days", "保留天数", "int", "1 ~ 90"),
            F("log_context", "记录上文正文", "bool", "关掉只记长度和前 20 字"),
            F("log_redact", "密钥打码", "readonly", "契约要求恒为 true，不可改"),
        }),
    };

    private static readonly HashSet<string> HiddenKeys = new()
    {
        "float_ball_enabled", "float_ball_tap_action", "float_ball_long_press_action", "notification_enabled",
        "schema_version", "candidate_count", "sentences_min", "log_redact",
        "context_order", "vision_enabled", "vision_api_host", "vision_api_path", "vision_api_key", "vision_model",
    };

    private readonly AppController _app;
    private readonly JsonObject _cfg;
    private readonly JsonObject? _schema;
    private readonly JsonArray _vendors;
    private readonly Dictionary<string, FieldRow> _fields = new();
    private readonly List<Grid> _pagePanels = new();
    private Dictionary<string, List<KeyEntry>> _keyByVendor;
    private readonly ListBox _nav = new();
    private readonly StackPanel _keyRowsPanel = new();
    private TextBlock? _apiPreview;
    private TextBox? _parallelAttemptsBox;
    private CheckBox? _parallelFillCheck;
    private TextBlock? _status;
    private string _selectedVendorId;
    private string? _capturingKey;
    private bool _binding = true;
    private bool _updatingApi;

    public int PageCount => _pagePanels.Count;

    public void SelectTab(int index)
    {
        if (index >= 0 && index < _nav.Items.Count) _nav.SelectedIndex = index;
    }

    /// <summary>冒烟用：验证当前设置收集无问题，并切换一次厂商预设检查联动。</summary>
    public JsonObject SmokeCheck()
    {
        var result = new JsonObject();
        var (cfgBefore, problemsBefore) = Collect();
        result["collect_problems"] = problemsBefore.Count;
        result["collect_problem_text"] = string.Join("; ", problemsBefore);
        result["collect_host"] = cfgBefore.Str("api_host");
        result["collect_model"] = cfgBefore.Str("model");
        var glm = _vendors.OfType<JsonObject>().FirstOrDefault(v => v.Str("id") == "glm");
        if (glm is not null && _fields.TryGetValue("vendor_preset", out var vr) && vr.Combo is not null)
        {
            vr.Combo.SelectedItem = glm.Str("name");
            result["vendor_applied"] = true;
            result["vendor_id"] = _cfg.Str("vendor_preset");
            result["host"] = _fields["api_host"].Box?.Text ?? "";
            result["path"] = _fields["api_path"].Box?.Text ?? "";
            result["model"] = _fields["model"].EditableCombo?.Text ?? "";
            var (cfgAfter, problemsAfter) = Collect();
            result["after_vendor_host"] = cfgAfter.Str("api_host");
            result["after_vendor_path"] = cfgAfter.Str("api_path");
            result["after_vendor_vendor"] = cfgAfter.Str("vendor_preset");
            result["after_vendor_problems"] = problemsAfter.Count;
        }
        return result;
    }

    public SettingsWindow(AppController app)
    {
        _app = app;
        _cfg = (JsonObject)app.Cfg.DeepClone();
        _schema = Config.LoadSchema();
        _vendors = Config.LoadVendors();
        _selectedVendorId = _cfg.Str("vendor_preset", "custom");
        if (_selectedVendorId.Length == 0) _selectedVendorId = "custom";
        _keyByVendor = Config.NormalizeKeyVault(_cfg.Str("api_key_by_vendor"), _selectedVendorId, _cfg.Str("api_key"));

        Title = "灵感续 · 设置";
        Width = 880;
        Height = 640;
        MinWidth = 800;
        MinHeight = 580;
        Background = WinBg;
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        FontFamily = new FontFamily("Microsoft YaHei UI");
        Closed += (_, _) => { if (ReferenceEquals(_app.Settings, this)) _app.Settings = null; };
        PreviewKeyDown += OnWindowPreviewKeyDown;

        var root = new Grid();
        root.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(178) });
        root.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        Content = root;

        // ---------- 左侧导航 ----------
        var sidebar = new DockPanel { Margin = new Thickness(10, 8, 0, 8) };
        Grid.SetColumn(sidebar, 0);
        root.Children.Add(sidebar);
        var brand = new StackPanel { Margin = new Thickness(10, 2, 0, 10) };
        brand.Children.Add(new TextBlock { Text = "灵感续", FontSize = 18, FontWeight = FontWeights.Bold, Foreground = TextBrush });
        brand.Children.Add(new TextBlock { Text = "偏好设置", FontSize = 12, Foreground = MutedBrush });
        DockPanel.SetDock(brand, Dock.Top);
        sidebar.Children.Add(brand);
        var about = new StackPanel { Margin = new Thickness(10, 8, 0, 0) };
        about.Children.Add(new Border { Height = 1, Background = CardBorderBrush, Margin = new Thickness(0, 0, 0, 8) });
        var link = new TextBlock
        {
            Text = "项目主页 / 更新日志\n" + AppInfo.RepoUrl, Foreground = new SolidColorBrush(Color.FromRgb(0x00, 0x67, 0xC0)),
            FontSize = 12, TextWrapping = TextWrapping.Wrap, Cursor = Cursors.Hand,
        };
        link.MouseLeftButtonUp += (_, _) =>
        {
            try { Process.Start(new ProcessStartInfo(AppInfo.RepoUrl) { UseShellExecute = true }); } catch { }
        };
        about.Children.Add(link);
        about.Children.Add(new TextBlock { Text = "当前版本 v" + AppInfo.Version, FontSize = 12, Foreground = MutedBrush, Margin = new Thickness(0, 4, 0, 0) });
        DockPanel.SetDock(about, Dock.Bottom);
        sidebar.Children.Add(about);
        _nav.ItemsSource = Tabs.Select(t => t.name).ToList();
        _nav.Background = System.Windows.Media.Brushes.Transparent;
        _nav.BorderThickness = new Thickness(0);
        _nav.SelectionChanged += (_, _) => SelectPage(_nav.SelectedIndex);
        var itemStyle = new Style(typeof(ListBoxItem));
        itemStyle.Setters.Add(new Setter(ForegroundProperty, TextBrush));
        itemStyle.Setters.Add(new Setter(PaddingProperty, new Thickness(8, 6, 8, 6)));
        itemStyle.Setters.Add(new Setter(MarginProperty, new Thickness(0, 1, 0, 1)));
        itemStyle.Setters.Add(new Setter(HorizontalContentAlignmentProperty, HorizontalAlignment.Left));
        var selected = new Trigger { Property = ListBoxItem.IsSelectedProperty, Value = true };
        selected.Setters.Add(new Setter(BackgroundProperty, new SolidColorBrush(Color.FromRgb(0xE9, 0xF1, 0xED))));
        selected.Setters.Add(new Setter(ForegroundProperty, AccentBrush));
        selected.Setters.Add(new Setter(FontWeightProperty, FontWeights.Bold));
        itemStyle.Triggers.Add(selected);
        _nav.ItemContainerStyle = itemStyle;
        ScrollViewer.SetCanContentScroll(_nav, true);
        sidebar.Children.Add(_nav);

        // ---------- 右侧 ----------
        var main = new Grid { Margin = new Thickness(16, 10, 16, 10) };
        main.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        main.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        main.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        Grid.SetColumn(main, 1);
        root.Children.Add(main);

        var pageHost = new Grid();
        main.Children.Add(pageHost);
        for (int i = 0; i < Tabs.Length; i++)
        {
            var page = BuildPage(Tabs[i].name, Tabs[i].specs);
            page.Visibility = i == 0 ? Visibility.Visible : Visibility.Collapsed;
            _pagePanels.Add(page);
            pageHost.Children.Add(page);
        }

        _status = new TextBlock
        {
            Text = "配置保存在：" + _app.ConfigFile, Foreground = MutedBrush, FontSize = 11,
            Margin = new Thickness(0, 6, 0, 2), TextWrapping = TextWrapping.Wrap,
        };
        Grid.SetRow(_status, 1);
        main.Children.Add(_status);

        var bar = new Grid { Margin = new Thickness(0, 2, 0, 0) };
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var openDir = new Button { Content = "打开配置目录", Padding = new Thickness(12, 5, 12, 5) };
        openDir.Click += (_, _) => OpenConfigDir();
        bar.Children.Add(openDir);
        var rightButtons = new StackPanel { Orientation = Orientation.Horizontal };
        var cancel = new Button { Content = "取消", Padding = new Thickness(14, 5, 14, 5), Margin = new Thickness(0, 0, 8, 0) };
        cancel.Click += (_, _) => Close();
        var save = new Button
        {
            Content = "保存", Padding = new Thickness(18, 6, 18, 6), Background = AccentBrush,
            Foreground = System.Windows.Media.Brushes.White, BorderThickness = new Thickness(0),
            FontWeight = FontWeights.Bold, Cursor = Cursors.Hand,
        };
        save.Click += (_, _) => Save();
        rightButtons.Children.Add(cancel);
        rightButtons.Children.Add(save);
        Grid.SetColumn(rightButtons, 2);
        bar.Children.Add(rightButtons);
        Grid.SetRow(bar, 2);
        main.Children.Add(bar);

        _binding = false;
        UpdateApiPreview();
        RefreshKeyManager();
        SyncParallelAttempts();
        _nav.SelectedIndex = 0;
    }

    private Grid BuildPage(string name, (string key, string label, string kind, string hint)[] specs)
    {
        var page = new Grid { Margin = new Thickness(16, 10, 16, 10) };
        page.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        page.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        page.Children.Add(new TextBlock { Text = name, FontSize = 20, FontWeight = FontWeights.Bold, Foreground = TextBrush, Margin = new Thickness(0, 0, 0, 8) });
        var scroll = new ScrollViewer { VerticalScrollBarVisibility = ScrollBarVisibility.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled };
        var border = new Border { Background = CardBg, BorderBrush = CardBorderBrush, BorderThickness = new Thickness(1), Padding = new Thickness(22, 12, 22, 16) };
        var card = new StackPanel();
        border.Child = card;
        scroll.Content = border;
        Grid.SetRow(scroll, 1);
        page.Children.Add(scroll);
        foreach (var spec in specs) BuildField(card, spec);
        if (name == "连接")
        {
            var holder = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 14, 0, 4) };
            var btn = new Button { Content = "测试连接 / 拉模型", Padding = new Thickness(12, 5, 12, 5) };
            btn.Click += (_, _) => TestConnection();
            holder.Children.Add(btn);
            card.Children.Add(holder);
        }
        if (name == "采样")
        {
            var holder = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 14, 0, 4) };
            var btn = new Button { Content = "用我的文章自动选风格…", Padding = new Thickness(12, 5, 12, 5) };
            btn.Click += (_, _) => AutoPickStyle();
            holder.Children.Add(btn);
            card.Children.Add(holder);

            var proofHolder = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 10, 0, 2) };
            var proofBtn = new Button
            {
                Content = "查错（错字 / 逻辑）", Padding = new Thickness(12, 5, 12, 5), Background = AccentBrush,
                Foreground = System.Windows.Media.Brushes.White, BorderThickness = new Thickness(0), FontWeight = FontWeights.Bold,
            };
            proofBtn.Click += (_, _) => _app.OpenContextReview(true);
            proofHolder.Children.Add(proofBtn);
            var viewBtn = new Button { Content = "查看上下文 / 查错结果", Padding = new Thickness(12, 5, 12, 5), Margin = new Thickness(8, 0, 0, 0) };
            viewBtn.Click += (_, _) => _app.OpenContextReview(false);
            proofHolder.Children.Add(viewBtn);
            card.Children.Add(proofHolder);
            card.Children.Add(new TextBlock
            {
                Text = "查错会用当前模型检查最近一次取到的上文：红色=错字/用字/标点，紫色=逻辑/前后矛盾；查完自动打开「上下文与查错」窗口，也可在窗口里重新查错。",
                Foreground = MutedBrush, FontSize = 11, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 4, 0, 0),
            });
        }
        return page;
    }

    private void BuildField(StackPanel parent, (string key, string label, string kind, string hint) spec)
    {
        var (key, label, kind, hint) = spec;
        var row = new FieldRow { Key = key, Kind = kind };
        _fields[key] = row;
        if (HiddenKeys.Contains(key) || kind == "hidden") return;

        var outer = new Grid { Margin = new Thickness(0, 0, 0, 0) };
        outer.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(140) });
        outer.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        parent.Children.Add(outer);
        outer.Children.Add(new TextBlock
        {
            Text = label, Foreground = TextBrush, FontSize = 13, Margin = new Thickness(0, 10, 14, 0),
            VerticalAlignment = VerticalAlignment.Top, TextWrapping = TextWrapping.Wrap,
        });
        var right = new StackPanel { Margin = new Thickness(0, 5, 0, 6) };
        Grid.SetColumn(right, 1);
        outer.Children.Add(right);
        var value = _cfg[key];
        switch (kind)
        {
            case "bool":
            {
                var check = new CheckBox { IsChecked = _cfg.Bool(key, false), VerticalAlignment = VerticalAlignment.Center };
                row.Check = check;
                right.Children.Add(check);
                if (key == "degrade_parallel_fill")
                {
                    _parallelFillCheck = check;
                    check.Checked += (_, _) => SyncParallelAttempts();
                    check.Unchecked += (_, _) => SyncParallelAttempts();
                }
                break;
            }
            case "enum":
            {
                var rawValues = (_schema?["properties"]?[key]?["enum"] as JsonArray)?.Select(x => x?.GetValue<string>() ?? "").Where(x => x.Length > 0).ToList()
                                ?? new List<string>();
                if (rawValues.Count == 0) rawValues.Add(_cfg.Str(key));
                if (key == "context_source")
                    rawValues = rawValues.Where(v => Prompt.PcContextSources.Contains(v)).ToList();
                var labelsMap = Prompt.EnumLabels.TryGetValue(key, out var map) ? map : new Dictionary<string, string>();
                var options = rawValues.Select(v => labelsMap.TryGetValue(v, out var l) ? l : v).ToList();
                var cur = value?.ToJsonString().Trim('"') ?? "";
                if (key == "context_source" && !rawValues.Contains(cur)) cur = "auto";
                var combo = new ComboBox { ItemsSource = options, SelectedItem = labelsMap.TryGetValue(cur, out var curLabel) ? curLabel : cur };
                row.Combo = combo;
                right.Children.Add(combo);
                break;
            }
            case "vendor":
            {
                var options = _vendors.OfType<JsonObject>().Select(v => v.Str("name", v.Str("id"))).ToList();
                var curId = _cfg.Str(key, "custom");
                if (curId.Length == 0) curId = "custom";
                var curLabel = _vendors.OfType<JsonObject>().FirstOrDefault(v => v.Str("id") == curId)?.Str("name", curId) ?? curId;
                var combo = new ComboBox { ItemsSource = options, SelectedItem = curLabel };
                combo.SelectionChanged += (_, _) => { if (!_binding) ApplyVendor(); };
                row.Combo = combo;
                right.Children.Add(combo);
                break;
            }
            case "style":
            {
                var styleNames = _app.Pack.StyleNames().ToList();
                if (styleNames.Count == 0) styleNames.Add("default");
                var options = styleNames.Select(Prompt.StyleLabelZh).ToList();
                var cur = _cfg.Str(key, "default");
                var combo = new ComboBox { ItemsSource = options, SelectedItem = Prompt.StyleLabelZh(cur) };
                row.Combo = combo;
                right.Children.Add(combo);
                break;
            }
            case "model":
            {
                var cur = _cfg.Str(key);
                var combo = new ComboBox { IsEditable = true, Text = cur };
                if (cur.Length > 0) combo.ItemsSource = new[] { cur };
                row.EditableCombo = combo;
                right.Children.Add(combo);
                break;
            }
            case "keymanager":
            {
                row.KeyPanel = _keyRowsPanel;
                right.Children.Add(_keyRowsPanel);
                break;
            }
            case "readonly":
            case "int_readonly":
            {
                var box = new TextBox { Text = value is null ? "" : (value is JsonValue v && v.TryGetValue<string>(out var s) ? s : value.ToJsonString()), IsReadOnly = true };
                row.Box = box;
                right.Children.Add(box);
                break;
            }
            case "hotkey":
            {
                var grid = new Grid();
                grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                var box = new TextBox { Text = _cfg.Str(key) };
                row.Box = box;
                grid.Children.Add(box);
                var btn = new Button { Content = "捕获", Padding = new Thickness(8, 3, 8, 3), Margin = new Thickness(6, 0, 0, 0) };
                btn.Click += (_, _) => BeginHotkeyCapture(key);
                Grid.SetColumn(btn, 1);
                grid.Children.Add(btn);
                right.Children.Add(grid);
                break;
            }
            case "headers":
            {
                var lines = new List<string>();
                if (_cfg.Obj(key) is JsonObject obj)
                {
                    foreach (var kv in obj)
                        lines.Add(kv.Key + " = " + (kv.Value is JsonValue v && v.TryGetValue<string>(out var s) ? s : kv.Value?.ToString() ?? ""));
                }
                var box = new TextBox
                {
                    Text = string.Join("\n", lines), AcceptsReturn = true, Height = 62,
                    TextWrapping = TextWrapping.NoWrap, HorizontalScrollBarVisibility = ScrollBarVisibility.Auto,
                    VerticalScrollBarVisibility = ScrollBarVisibility.Auto, FontFamily = new FontFamily("Consolas"),
                };
                row.Box = box;
                right.Children.Add(box);
                break;
            }
            case "text":
            {
                var box = new TextBox { Text = _cfg.Str(key), AcceptsReturn = true, Height = 52, TextWrapping = TextWrapping.Wrap, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
                row.Box = box;
                right.Children.Add(box);
                break;
            }
            case "dir":
            case "file":
            {
                var grid = new Grid();
                grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                var box = new TextBox { Text = _cfg.Str(key) };
                row.Box = box;
                grid.Children.Add(box);
                var btn = new Button { Content = kind == "dir" ? "选择…" : "选择…", Padding = new Thickness(8, 3, 8, 3), Margin = new Thickness(6, 0, 0, 0) };
                btn.Click += (_, _) => { if (kind == "dir") PickDir(key); else PickFile(key); };
                Grid.SetColumn(btn, 1);
                grid.Children.Add(btn);
                right.Children.Add(grid);
                break;
            }
            default:
            {
                var box = new TextBox
                {
                    Text = value is null ? "" : (value is JsonValue v && v.TryGetValue<string>(out var s) ? s : value.ToJsonString()),
                };
                if (kind == "float")
                {
                    box.Text = _cfg.Dbl(key, 0).ToString(CultureInfo.InvariantCulture);
                }
                else if (kind == "int")
                {
                    box.Text = _cfg.Int(key, 0).ToString();
                }
                row.Box = box;
                right.Children.Add(box);
                if (key == "api_host" || key == "api_path")
                {
                    box.TextChanged += (_, _) => { if (!_binding && !_updatingApi) OnApiFieldChanged(); };
                }
                if (key == "degrade_parallel_attempts") _parallelAttemptsBox = box;
                break;
            }
        }

        if (hint.Length > 0)
            right.Children.Add(new TextBlock { Text = hint, Foreground = MutedBrush, FontSize = 11, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 4, 0, 2) });
        if (key == "api_path")
        {
            _apiPreview = new TextBlock { Foreground = MutedBrush, FontSize = 11, Margin = new Thickness(0, 2, 0, 2), TextWrapping = TextWrapping.Wrap };
            right.Children.Add(_apiPreview);
        }
    }

    private void SyncParallelAttempts()
    {
        if (_parallelAttemptsBox is null || _parallelFillCheck is null) return;
        _parallelAttemptsBox.IsEnabled = _parallelFillCheck.IsChecked == true;
    }

    private void OnApiFieldChanged()
    {
        if (!_fields.TryGetValue("api_host", out var hostRow) || !_fields.TryGetValue("api_path", out var pathRow)) return;
        var host = hostRow.Box?.Text ?? "";
        var path = pathRow.Box?.Text ?? "";
        var changed = false;
        if (host.Contains("/chat/completions"))
        {
            var (h, p) = Config.ApiSplit(host.Trim());
            host = h; path = p; changed = true;
        }
        else if (host.Trim().Length > 0 && path.Trim().Length == 0)
        {
            path = Config.DefaultApiPath; changed = true;
        }
        if (changed)
        {
            _updatingApi = true;
            try
            {
                if (hostRow.Box is not null) hostRow.Box.Text = host;
                if (pathRow.Box is not null) pathRow.Box.Text = path;
            }
            finally { _updatingApi = false; }
        }
        UpdateApiPreview(host, path);
    }

    private void UpdateApiPreview(string? host = null, string? path = null)
    {
        if (_apiPreview is null) return;
        if (host is null) host = _fields.TryGetValue("api_host", out var hr) ? hr.Box?.Text ?? "" : "";
        if (path is null) path = _fields.TryGetValue("api_path", out var pr) ? pr.Box?.Text ?? "" : "";
        var full = Config.ApiCompose(host, path);
        _apiPreview.Text = full.Length > 0 ? "预览：" + full : "预览：（填写 API 主机后自动补全 /chat/completions）";
    }

    private void SelectPage(int index)
    {
        if (index < 0 || index >= _pagePanels.Count) return;
        for (int i = 0; i < _pagePanels.Count; i++)
            _pagePanels[i].Visibility = i == index ? Visibility.Visible : Visibility.Collapsed;
    }

    private JsonObject? FindVendorById(string id) =>
        _vendors.OfType<JsonObject>().FirstOrDefault(v => v.Str("id") == id);

    private JsonObject? FindVendorByName(string name)
    {
        var v = _vendors.OfType<JsonObject>().FirstOrDefault(x => x.Str("name") == name);
        return v ?? FindVendorById(name);
    }

    private void SetBox(string key, string value)
    {
        if (_fields.TryGetValue(key, out var row) && row.Box is not null) row.Box.Text = value;
    }

    private void ApplyVendor()
    {
        if (_binding) return;
        if (!_fields.TryGetValue("vendor_preset", out var row) || row.Combo?.SelectedItem is not string label) return;
        var v = FindVendorByName(label);
        if (v is null) return;
        var newId = v.Str("id");
        _selectedVendorId = newId;
        _cfg["vendor_preset"] = newId;
        if (newId == "custom")
        {
            _updatingApi = true;
            SetBox("api_host", "");
            SetBox("api_path", "");
            _updatingApi = false;
            UpdateApiPreview();
            RefreshKeyManager();
            return;
        }
        var host = v.Str("api_host");
        var pathValue = v.Str("api_path");
        if (string.IsNullOrEmpty(host) && !string.IsNullOrEmpty(v.Str("endpoint")))
        {
            var (h, p) = Config.ApiSplit(v.Str("endpoint"));
            host = h; pathValue = p;
        }
        _updatingApi = true;
        SetBox("api_host", host);
        SetBox("api_path", string.IsNullOrEmpty(pathValue) ? "/chat/completions" : pathValue);
        _updatingApi = false;
        UpdateApiPreview();
        var models = (v["models"] as JsonArray)?.Select(x => x?.GetValue<string>() ?? "").Where(x => x.Length > 0).ToList() ?? new List<string>();
        if (_fields.TryGetValue("model", out var mrow) && mrow.EditableCombo is not null)
        {
            mrow.EditableCombo.ItemsSource = models;
            if (models.Count > 0) mrow.EditableCombo.Text = models[0];
        }
        if (_fields.TryGetValue("thinking_api", out var trow) && trow.Combo is not null)
        {
            var api = v.Str("thinking_api", "auto");
            if (Prompt.ThinkingApiLabels.TryGetValue(api, out var lab)) trow.Combo.SelectedItem = lab;
            else trow.Combo.SelectedItem = api;
        }
        var msg = "已选厂商：" + v.Str("name") + "；已填入接口地址 / 默认模型 / 思考参数格式，点「保存」生效。";
        if (models.Count > 0) msg += " 模型可手动改成该厂商的其他模型。";
        if (v.Str("auth") == "oauth" || !string.IsNullOrEmpty(v.Str("note"))) msg += " " + v.Str("note");
        if (_status is not null) _status.Text = msg;
        RefreshKeyManager();
    }

    private void RefreshKeyManager()
    {
        _keyRowsPanel.Children.Clear();
        var items = _keyByVendor.TryGetValue(_selectedVendorId, out var list) ? list : new List<KeyEntry>();
        if (items.Count == 0)
        {
            _keyRowsPanel.Children.Add(new TextBlock { Text = "还没有 API Key，点下方「＋ 添加 API 密钥」。", Foreground = MutedBrush, FontSize = 12, Margin = new Thickness(0, 0, 0, 4) });
        }
        else
        {
            var header = new Grid { Margin = new Thickness(0, 0, 0, 2) };
            header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(150) });
            header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(110) });
            header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            var h0 = new TextBlock { Text = "Key（掩码）", Foreground = MutedBrush, FontSize = 12 };
            var h1 = new TextBlock { Text = "备注", Foreground = MutedBrush, FontSize = 12, Margin = new Thickness(12, 0, 12, 0) };
            var h2 = new TextBlock { Text = "操作", Foreground = MutedBrush, FontSize = 12 };
            Grid.SetColumn(h1, 1);
            Grid.SetColumn(h2, 2);
            header.Children.Add(h0); header.Children.Add(h1); header.Children.Add(h2);
            _keyRowsPanel.Children.Add(header);
        }
        for (int i = 0; i < items.Count; i++)
        {
            var index = i;
            var e = items[i];
            var grid = new Grid { Margin = new Thickness(0, 2, 0, 2) };
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(150) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(110) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            var k = new TextBlock { Text = Config.MaskKey(e.Key), Foreground = TextBrush, FontSize = 13, VerticalAlignment = VerticalAlignment.Center };
            var r = new TextBlock { Text = string.IsNullOrEmpty(e.Remark) ? "无备注" : e.Remark, Foreground = TextBrush, FontSize = 13, Margin = new Thickness(12, 0, 12, 0), VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis };
            Grid.SetColumn(r, 1);
            var actions = new StackPanel { Orientation = Orientation.Horizontal };
            if (e.Active)
            {
                actions.Children.Add(new TextBlock { Text = "● 当前使用", Foreground = AccentBrush, FontSize = 12, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 6, 0) });
            }
            else
            {
                var use = SmallButton("使用", () => { foreach (var x in items) x.Active = false; e.Active = true; RefreshKeyManager(); });
                actions.Children.Add(use);
            }
            actions.Children.Add(SmallButton("编辑", () => EditKey(index)));
            actions.Children.Add(SmallButton("删除", () => DeleteKey(index)));
            Grid.SetColumn(actions, 2);
            grid.Children.Add(k); grid.Children.Add(r); grid.Children.Add(actions);
            _keyRowsPanel.Children.Add(grid);
        }
        var add = new Button { Content = "＋ 添加 API 密钥", Padding = new Thickness(10, 3, 10, 3), Margin = new Thickness(0, 8, 0, 2), HorizontalAlignment = HorizontalAlignment.Left };
        add.Click += (_, _) => EditKey(null);
        _keyRowsPanel.Children.Add(add);
    }

    private static Button SmallButton(string text, Action click, double width = 52)
    {
        var b = new Button { Content = text, Width = width, Padding = new Thickness(4, 2, 4, 2), Margin = new Thickness(0, 0, 4, 0), FontSize = 12 };
        b.Click += (_, _) => click();
        return b;
    }

    private List<KeyEntry> CurrentKeyItems
    {
        get
        {
            if (!_keyByVendor.TryGetValue(_selectedVendorId, out var list))
            {
                list = new List<KeyEntry>();
                _keyByVendor[_selectedVendorId] = list;
            }
            return list;
        }
    }

    private void DeleteKey(int index)
    {
        var items = CurrentKeyItems;
        if (index < 0 || index >= items.Count) return;
        var e = items[index];
        var res = System.Windows.MessageBox.Show(
            "确定删除 " + Config.MaskKey(e.Key) + "（" + (string.IsNullOrEmpty(e.Remark) ? "无备注" : e.Remark) + "）？",
            AppInfo.AppName, MessageBoxButton.YesNo, MessageBoxImage.Question);
        if (res != MessageBoxResult.Yes) return;
        items.RemoveAt(index);
        if (items.Count > 0 && !items.Any(x => x.Active)) items[0].Active = true;
        if (items.Count == 0) _keyByVendor.Remove(_selectedVendorId);
        RefreshKeyManager();
    }

    private void EditKey(int? index)
    {
        var items = CurrentKeyItems;
        var existing = index is int ix && ix >= 0 && ix < items.Count ? items[ix] : null;
        var win = new Window
        {
            Title = existing is null ? "添加 API 密钥" : "编辑 API 密钥",
            Width = 520, Height = 260, Owner = this, WindowStartupLocation = WindowStartupLocation.CenterOwner,
            ResizeMode = ResizeMode.NoResize, Background = WinBg, FontFamily = new FontFamily("Microsoft YaHei UI"),
        };
        var panel = new StackPanel { Margin = new Thickness(16) };
        panel.Children.Add(new TextBlock { Text = "API Key（保存后列表中只显示掩码）", FontSize = 12, Foreground = MutedBrush });
        var keyBox = new TextBox { Text = existing?.Key ?? "", Margin = new Thickness(0, 3, 0, 10), Height = 26 };
        panel.Children.Add(keyBox);
        panel.Children.Add(new TextBlock { Text = "备注（例如：默认项目 / 小号 / 备用）", FontSize = 12, Foreground = MutedBrush });
        var remarkBox = new TextBox { Text = existing?.Remark ?? "", Margin = new Thickness(0, 3, 0, 12), Height = 26 };
        panel.Children.Add(remarkBox);
        var bar = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
        var cancel = new Button { Content = "取消", Padding = new Thickness(12, 4, 12, 4), Margin = new Thickness(0, 0, 8, 0) };
        cancel.Click += (_, _) => win.Close();
        var ok = new Button { Content = "保存", Padding = new Thickness(16, 4, 16, 4), Background = AccentBrush, Foreground = System.Windows.Media.Brushes.White, BorderThickness = new Thickness(0), FontWeight = FontWeights.Bold };
        void SaveKey()
        {
            var k = keyBox.Text.Trim();
            var r = remarkBox.Text.Trim();
            if (k.Length == 0)
            {
                System.Windows.MessageBox.Show("请填写 API Key", AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Warning);
                return;
            }
            if (existing is null)
                items.Add(new KeyEntry { Key = k, Remark = r, Active = !items.Any(x => x.Active) });
            else
            {
                existing.Key = k;
                existing.Remark = r;
            }
            _keyByVendor[_selectedVendorId] = items;
            win.Close();
            RefreshKeyManager();
        }
        ok.Click += (_, _) => SaveKey();
        bar.Children.Add(cancel);
        bar.Children.Add(ok);
        panel.Children.Add(bar);
        win.Content = panel;
        win.PreviewKeyDown += (_, e) => { if (e.Key == Key.Enter) { SaveKey(); e.Handled = true; } };
        win.Loaded += (_, _) => keyBox.Focus();
        win.Show();
    }

    private void PickFile(string key)
    {
        if (!_fields.TryGetValue(key, out var row) || row.Box is null) return;
        var dlg = new OpenFileDialog { Title = "选一个文件当上文", Filter = "文本 / Word|*.txt;*.md;*.docx|所有文件|*.*" };
        if (dlg.ShowDialog(this) == true) row.Box.Text = dlg.FileName;
    }

    private void PickDir(string key)
    {
        if (!_fields.TryGetValue(key, out var row) || row.Box is null) return;
        var dlg = new OpenFolderDialog { Title = "选择目录", InitialDirectory = AppInfo.ExpandPath(row.Box.Text.Trim()) };
        if (dlg.ShowDialog(this) == true) row.Box.Text = dlg.FolderName;
    }

    private void BeginHotkeyCapture(string key)
    {
        _capturingKey = key;
        if (_fields.TryGetValue(key, out var row) && row.Box is not null) row.Box.Text = "请按组合键…";
        Focus();
    }

    private void OnWindowPreviewKeyDown(object sender, KeyEventArgs e)
    {
        if (_capturingKey is null) return;
        var mods = Keyboard.Modifiers;
        var key = e.Key == Key.System ? e.SystemKey : e.Key;
        if (key is Key.LeftCtrl or Key.RightCtrl or Key.LeftAlt or Key.RightAlt or Key.LeftShift or Key.RightShift or Key.LWin or Key.RWin)
        {
            e.Handled = true;
            return;
        }
        var modsList = new List<string>();
        if ((mods & ModifierKeys.Control) != 0) modsList.Add("Ctrl");
        if ((mods & ModifierKeys.Alt) != 0) modsList.Add("Alt");
        if ((mods & ModifierKeys.Shift) != 0) modsList.Add("Shift");
        if ((mods & ModifierKeys.Windows) != 0) modsList.Add("Win");
        var box = _fields.TryGetValue(_capturingKey, out var row) ? row.Box : null;
        if (modsList.Count == 0)
        {
            if (box is not null) box.Text = "要带 Ctrl / Alt / Shift";
            e.Handled = true;
            return;
        }
        var name = KeyName(key);
        if (name is null) { e.Handled = true; return; }
        if (box is not null) box.Text = string.Join("+", modsList.Append(name));
        _capturingKey = null;
        e.Handled = true;
    }

    private static string? KeyName(Key key)
    {
        if (key >= Key.A && key <= Key.Z) return key.ToString();
        if (key >= Key.D0 && key <= Key.D9) return ((char)('0' + (key - Key.D0))).ToString();
        if (key >= Key.F1 && key <= Key.F24) return key.ToString();
        return key switch
        {
            Key.Space => "Space",
            Key.Enter => "Enter",
            Key.Escape => "Esc",
            Key.Tab => "Tab",
            Key.Back => "Backspace",
            Key.Delete => "Delete",
            Key.Insert => "Insert",
            Key.Up => "Up",
            Key.Down => "Down",
            Key.Left => "Left",
            Key.Right => "Right",
            Key.Home => "Home",
            Key.End => "End",
            Key.PageUp => "PageUp",
            Key.PageDown => "PageDown",
            Key.OemMinus => "Minus",
            Key.OemPlus => "Plus",
            Key.OemComma => "Comma",
            Key.OemPeriod => "Period",
            Key.OemQuestion => "Slash",
            Key.OemPipe => "Backslash",
            Key.OemSemicolon => "Semicolon",
            Key.OemQuotes => "Quote",
            Key.OemOpenBrackets => "LeftBracket",
            Key.OemCloseBrackets => "RightBracket",
            Key.OemTilde => "Grave",
            _ => null,
        };
    }

    private void OpenConfigDir()
    {
        try
        {
            var target = Path.GetDirectoryName(Path.GetFullPath(_app.ConfigFile));
            if (!string.IsNullOrEmpty(target)) Directory.CreateDirectory(target);
            Process.Start(new ProcessStartInfo("explorer.exe", target ?? "") { UseShellExecute = true });
        }
        catch (Exception exc)
        {
            System.Windows.MessageBox.Show("打不开配置目录：" + exc.Message, AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }

    private (JsonObject? headers, string? problem) ParseHeaders()
    {
        if (!_fields.TryGetValue("request_extra_headers", out var row) || row.Box is null) return (new JsonObject(), null);
        var outMap = new JsonObject();
        foreach (var rawLine in row.Box.Text.Split('\n'))
        {
            var line = rawLine.Trim();
            if (line.Length == 0) continue;
            string key, valueText;
            if (line.Contains('=')) { var i = line.IndexOf('='); key = line[..i]; valueText = line[(i + 1)..]; }
            else if (line.Contains(':')) { var i = line.IndexOf(':'); key = line[..i]; valueText = line[(i + 1)..]; }
            else return (null, "请求头要写成 键 = 值：" + line);
            key = key.Trim(); valueText = valueText.Trim();
            if (key.Length == 0) return (null, "请求头缺少键名：" + line);
            if (key.ToLowerInvariant() is "authorization" or "content-type") return (null, "不允许自定义 " + key + "（契约 §1.1）");
            outMap[key] = valueText;
        }
        return (outMap, null);
    }

    private (JsonObject cfg, List<string> problems) Collect()
    {
        var cfg = (JsonObject)_cfg.DeepClone();
        var problems = new List<string>();
        foreach (var kv in _fields)
        {
            var key = kv.Key;
            var row = kv.Value;
            switch (row.Kind)
            {
                case "bool":
                    cfg[key] = row.Check?.IsChecked == true;
                    break;
                case "int":
                {
                    var text = (row.Box?.Text ?? "").Trim();
                    if (!Regex.IsMatch(text, @"^-?\d+$")) { problems.Add(key + " 需要整数"); break; }
                    if (int.TryParse(text, out var i)) cfg[key] = i;
                    else problems.Add(key + " 需要整数");
                    break;
                }
                case "float":
                {
                    var text = (row.Box?.Text ?? "").Trim();
                    if (!double.TryParse(text, NumberStyles.Float, CultureInfo.InvariantCulture, out var d))
                    { problems.Add(key + " 需要数字"); break; }
                    cfg[key] = d;
                    break;
                }
                case "headers":
                {
                    var (parsed, reason) = ParseHeaders();
                    if (parsed is null) problems.Add(reason ?? "请求头格式错误");
                    else cfg[key] = parsed;
                    break;
                }
                case "text":
                    cfg[key] = (row.Box?.Text ?? "").Trim();
                    break;
                case "readonly":
                case "int_readonly":
                case "hidden":
                case "keymanager":
                    break;
                default:
                {
                    var val = row.EditableCombo is not null ? (row.EditableCombo.Text ?? "").Trim()
                        : row.Combo is not null ? (row.Combo.SelectedItem as string ?? "").Trim()
                        : (row.Box?.Text ?? "").Trim();
                    if (row.Kind == "enum")
                    {
                        var rawValues = (_schema?["properties"]?[key]?["enum"] as JsonArray)?.Select(x => x?.GetValue<string>() ?? "").Where(x => x.Length > 0).ToList();
                        if (rawValues is not null)
                        {
                            var labelsMap = Prompt.EnumLabels.TryGetValue(key, out var map) ? map : new Dictionary<string, string>();
                            var labelToValue = rawValues.ToDictionary(v => labelsMap.TryGetValue(v, out var l) ? l : v, v => v);
                            if (labelToValue.TryGetValue(val, out var raw)) val = raw;
                        }
                    }
                    else if (row.Kind == "style")
                    {
                        if (Prompt.StyleKeyByLabel.TryGetValue(val, out var sk)) val = sk;
                    }
                    else if (row.Kind == "vendor")
                    {
                        var v = FindVendorByName(val);
                        val = v?.Str("id") ?? "custom";
                    }
                    cfg[key] = val;
                    break;
                }
            }
        }
        if (_fields.ContainsKey("api_key_by_vendor"))
        {
            var curVid = cfg.Str("vendor_preset", "custom");
            if (curVid.Length == 0) curVid = "custom";
            var vault = Config.NormalizeKeyVault(Config.VaultToJsonString(_keyByVendor), curVid, "");
            _keyByVendor = vault;
            cfg["api_key_by_vendor"] = Config.VaultToJsonString(vault);
            var items = vault.TryGetValue(curVid, out var list) ? list : new List<KeyEntry>();
            var picked = items.FirstOrDefault(x => x.Active) ?? items.FirstOrDefault();
            cfg["api_key"] = picked?.Key ?? "";
            cfg["api_key_source"] = !string.IsNullOrEmpty(cfg.Str("api_key")) ? "config" : cfg.Str("api_key_source", "config");
        }
        if (_fields.ContainsKey("api_host") || _fields.ContainsKey("api_path"))
        {
            var h = _fields.TryGetValue("api_host", out var hr) ? (hr.Box?.Text ?? "").Trim() : "";
            var pp = _fields.TryGetValue("api_path", out var pr) ? (pr.Box?.Text ?? "").Trim() : "";
            if (h.Length > 0 && pp.Length == 0) pp = Config.DefaultApiPath;
            if (h.Length > 0 && !h.StartsWith("http://") && !h.StartsWith("https://"))
                problems.Add("API 主机 需要 http:// 或 https:// 开头");
            if (pp.Length > 0 && !pp.StartsWith('/')) pp = "/" + pp;
            cfg["api_host"] = h;
            cfg["api_path"] = pp;
            cfg["endpoint"] = Config.ApiCompose(h, pp);
        }
        cfg["candidate_count"] = AppInfo.CandidateCount;
        cfg["sentences_min"] = 1;
        if (cfg.ContainsKey("log_redact")) cfg["log_redact"] = true;
        foreach (var key in new[] { "hotkey_generate", "hotkey_insert_1", "hotkey_insert_2", "hotkey_insert_3" })
        {
            try { Hotkeys.ParseHotkey(cfg.Str(key)); }
            catch (Exception exc) { problems.Add(key + "：" + exc.Message); }
        }
        return (cfg, problems);
    }

    private void Save()
    {
        var (cfg, problems) = Collect();
        if (problems.Count > 0)
        {
            System.Windows.MessageBox.Show("还有几处要改：\n\n" + string.Join("\n", problems), AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Error);
            return;
        }
        var errors = Config.ValidateConfig(cfg, _schema);
        if (errors.Count > 0)
        {
            System.Windows.MessageBox.Show("配置校验没过：\n\n" + string.Join("\n", errors), AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Error);
            return;
        }
        try
        {
            _app.ApplyConfig(cfg);
        }
        catch (Exception exc)
        {
            System.Windows.MessageBox.Show("保存失败：" + exc.Message, AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Error);
            return;
        }
        Close();
    }

    private void TestConnection()
    {
        var (cfg, problems) = Collect();
        if (problems.Count > 0)
        {
            System.Windows.MessageBox.Show("先修好配置：\n\n" + string.Join("\n", problems), AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Error);
            return;
        }
        if (_status is not null) _status.Text = "正在连接 " + cfg.Str("endpoint") + " …";
        Task.Run(() =>
        {
            try
            {
                var models = ApiClient.ListModels(cfg, _app.Log);
                Dispatcher.BeginInvoke(() => OnModels(cfg, models, null));
            }
            catch (MWException exc)
            {
                var text = ErrorCatalog.ErrorText(exc.Code, exc.Fmt) + "\n" + ErrorCatalog.ErrorNext(exc.Code);
                Dispatcher.BeginInvoke(() => OnModels(cfg, new List<string>(), text));
            }
            catch (Exception exc)
            {
                Dispatcher.BeginInvoke(() => OnModels(cfg, new List<string>(), "测试失败：" + exc.Message));
            }
        });
    }

    private void OnModels(JsonObject cfg, List<string> models, string? error)
    {
        if (error is not null)
        {
            if (_status is not null) _status.Text = "测试失败：" + error.Replace("\n", " ");
            System.Windows.MessageBox.Show(error, AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Error);
            return;
        }
        if (_fields.TryGetValue("model", out var mrow) && mrow.EditableCombo is not null && models.Count > 0)
        {
            var cur = mrow.EditableCombo.Text;
            mrow.EditableCombo.ItemsSource = models;
            mrow.EditableCombo.Text = cur;
        }
        if (_status is not null) _status.Text = "连接正常：" + models.Count + " 个模型，已填入下拉。";
        var message = "连接成功，拿到 " + models.Count + " 个模型：\n" + string.Join("\n", models.Take(10));
        System.Windows.MessageBox.Show(message, AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Information);
    }

    private void AutoPickStyle()
    {
        var dlg = new OpenFileDialog { Title = "选一篇你自己写的小说 / 片段（txt / md / docx）", Filter = "文本 / Word|*.txt;*.md;*.docx|所有文件|*.*" };
        if (dlg.ShowDialog(this) != true) return;
        string text;
        try { text = Prompt.ReadContextFile(dlg.FileName); }
        catch (Exception exc)
        {
            System.Windows.MessageBox.Show("读不了这个文件：" + exc.Message, AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Error);
            return;
        }
        var pick = Prompt.StylePick(text);
        if (pick is null)
        {
            System.Windows.MessageBox.Show("这段文字太短（至少 40 个字才能判断风格）。", AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }
        var pvLabel = Prompt.PersonLabels.TryGetValue(pick.PersonView, out var pv) ? pv : pick.PersonView;
        var psLabel = Prompt.PsychLabels.TryGetValue(pick.Psych, out var ps) ? ps : pick.Psych;
        var msg = "推荐文风：" + pick.StyleLabel + "\n\n细腻档：" + pick.Label + "\n" + pick.Reason + "\n字数：" + pick.Length + "\n\n" +
                  "将把三轴设为：\n  人称与视角 → " + pvLabel + "\n  心理描写   → " + psLabel + "\n  文风       → " + pick.StyleLabel +
                  "\n\n点「是」填入上面的值（再点底部「保存」生效）。";
        if (System.Windows.MessageBox.Show(msg, AppInfo.AppName, MessageBoxButton.YesNo, MessageBoxImage.Question) != MessageBoxResult.Yes) return;
        if (_fields.TryGetValue("style_preset", out var sr) && sr.Combo is not null) sr.Combo.SelectedItem = pick.StyleLabel;
        if (_fields.TryGetValue("person_view", out var pr) && pr.Combo is not null) pr.Combo.SelectedItem = pvLabel;
        if (_fields.TryGetValue("psych", out var xr) && xr.Combo is not null) xr.Combo.SelectedItem = psLabel;
        if (_status is not null) _status.Text = "已填入推荐风格「" + pick.StyleLabel + "」等三项，点「保存」生效。";
    }
}
