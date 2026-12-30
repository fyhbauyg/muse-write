using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Documents;
using System.Windows.Media;
using System.Windows.Shapes;
using MuseWrite.Core;

namespace MuseWrite.App;

/// <summary>「上下文与查错」合并窗口：最近一次取到的上文 + 错字/逻辑查错结果。</summary>
public sealed class ContextReviewWindow : Window
{
    private static readonly Brush BgBrush = new SolidColorBrush(Color.FromRgb(0xF3, 0xF3, 0xF3));
    private static readonly Brush CardBrush = Brushes.White;
    private static readonly Brush InkBrush = new SolidColorBrush(Color.FromRgb(0x22, 0x20, 0x1D));
    private static readonly Brush MutedBrush = new SolidColorBrush(Color.FromRgb(0x6B, 0x66, 0x60));
    private static readonly Brush StrokeBrush = new SolidColorBrush(Color.FromRgb(0xE2, 0xDE, 0xD7));
    private static readonly Brush AccentBrush = new SolidColorBrush(Color.FromRgb(0x2F, 0x6F, 0x5B));
    private static readonly Brush RedBrush = new SolidColorBrush(Color.FromRgb(0xC6, 0x28, 0x28));
    private static readonly Brush RedBgBrush = new SolidColorBrush(Color.FromArgb(0x26, 0xE5, 0x39, 0x35));
    private static readonly Brush PurpleBrush = new SolidColorBrush(Color.FromRgb(0x6A, 0x1B, 0x9A));
    private static readonly Brush PurpleBgBrush = new SolidColorBrush(Color.FromArgb(0x26, 0xBA, 0x68, 0xC8));

    private readonly AppController _app;
    private bool _autoCheck;
    private bool _checking;
    private LastContextSnapshot _data = new();
    private string _statusMessage = "";
    private bool _statusError;

    private TextBlock _subtitle = null!;
    private TextBlock _contextText = null!;
    private TextBlock _resultTitle = null!;
    private StackPanel _issuesPanel = null!;
    private ProgressBar _progress = null!;
    private TextBlock _status = null!;
    private Button _recheckBtn = null!;

    public bool IsChecking => _checking;
    public bool IsChecked => _data.CheckedAt > 0;
    public int IssueCount => _data.Issues.Count;
    public int RedHighlights { get; private set; }
    public int PurpleHighlights { get; private set; }
    public int ContextLength => _data.Text.Length;
    public string ResultTitle => _resultTitle?.Text ?? "";

    public ContextReviewWindow(AppController app, bool autoCheck)
    {
        _app = app;
        _autoCheck = autoCheck;
        Title = "上下文与查错";
        Width = 840;
        Height = 700;
        MinWidth = 720;
        MinHeight = 560;
        Background = BgBrush;
        FontFamily = new FontFamily("Microsoft YaHei UI");
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        BuildUi();
        _data = _app.ResolveLastContext();
        _statusMessage = _data.Text.Trim().Length == 0
            ? "还没有获取到上文。先在编辑器里触发一次续写取材，或在设置里把「从哪儿取上文」设为文件并选好文件。"
            : (_data.CheckedAt > 0 ? (IssueCount == 0 ? "未发现错字或逻辑错误。" : "查错完成：发现 " + IssueCount + " 处问题。") : "点右上角「重新查错」，用当前模型检查最近一次上文。");
        RefreshUi();
        Loaded += async (_, _) =>
        {
            if (!_autoCheck) return;
            _autoCheck = false;
            await StartCheckAsync();
        };
        Closed += (_, _) =>
        {
            if (ReferenceEquals(_app.ContextView, this)) _app.ContextView = null;
        };
    }

    private void BuildUi()
    {
        var root = new Grid { Margin = new Thickness(20, 16, 20, 16) };
        root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        root.RowDefinitions.Add(new RowDefinition { Height = new GridLength(2, GridUnitType.Star) });
        root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        root.RowDefinitions.Add(new RowDefinition { Height = new GridLength(3, GridUnitType.Star) });
        root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

        // 顶栏：标题 + 按钮
        var header = new Grid();
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var title = new TextBlock { Text = "上下文与查错", FontSize = 22, FontWeight = FontWeights.Bold, Foreground = InkBrush };
        header.Children.Add(title);
        var actions = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
        _recheckBtn = new Button
        {
            Content = "重新查错", Padding = new Thickness(14, 5, 14, 5), Background = AccentBrush,
            Foreground = Brushes.White, BorderThickness = new Thickness(0), FontWeight = FontWeights.Bold,
        };
        _recheckBtn.Click += async (_, _) => await StartCheckAsync();
        actions.Children.Add(_recheckBtn);
        var back = new Button { Content = "返回", Padding = new Thickness(14, 5, 14, 5), Margin = new Thickness(8, 0, 0, 0) };
        back.Click += (_, _) => Close();
        actions.Children.Add(back);
        Grid.SetColumn(actions, 1);
        header.Children.Add(actions);
        root.Children.Add(header);

        _subtitle = new TextBlock { Foreground = MutedBrush, FontSize = 12, Margin = new Thickness(0, 2, 0, 6), TextWrapping = TextWrapping.Wrap };
        Grid.SetRow(_subtitle, 1);
        root.Children.Add(_subtitle);

        // 图例与说明
        var legend = new StackPanel { Margin = new Thickness(0, 0, 0, 10) };
        var legendRow = new StackPanel { Orientation = Orientation.Horizontal };
        legendRow.Children.Add(new TextBlock { Text = "● 错字 / 用字 / 标点", Foreground = RedBrush, FontSize = 12, FontWeight = FontWeights.Bold, Margin = new Thickness(0, 0, 16, 0) });
        legendRow.Children.Add(new TextBlock { Text = "● 逻辑 / 前后矛盾", Foreground = PurpleBrush, FontSize = 12, FontWeight = FontWeights.Bold });
        legend.Children.Add(legendRow);
        legend.Children.Add(new TextBlock
        {
            Text = "红色=错字/用字问题，紫色=逻辑/前后矛盾；只做校对，不改写正文。查错会检查最近一次取到的上文（下方原文）。",
            Foreground = MutedBrush, FontSize = 11, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 4, 0, 0),
        });
        Grid.SetRow(legend, 2);
        root.Children.Add(legend);

        // 上下文卡片
        var ctxBorder = new Border
        {
            Background = CardBrush, BorderBrush = StrokeBrush, BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(8), Padding = new Thickness(14, 12, 14, 12),
        };
        var ctxScroll = new ScrollViewer { VerticalScrollBarVisibility = ScrollBarVisibility.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled };
        _contextText = new TextBlock
        {
            FontSize = 15, Foreground = InkBrush, TextWrapping = TextWrapping.Wrap, LineHeight = 27, LineStackingStrategy = LineStackingStrategy.BlockLineHeight,
        };
        ctxScroll.Content = _contextText;
        ctxBorder.Child = ctxScroll;
        Grid.SetRow(ctxBorder, 3);
        root.Children.Add(ctxBorder);

        _resultTitle = new TextBlock
        {
            FontSize = 14, FontWeight = FontWeights.Bold, Foreground = InkBrush,
            Margin = new Thickness(0, 12, 0, 6), TextWrapping = TextWrapping.Wrap,
        };
        Grid.SetRow(_resultTitle, 4);
        root.Children.Add(_resultTitle);

        var issuesScroll = new ScrollViewer { VerticalScrollBarVisibility = ScrollBarVisibility.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled };
        _issuesPanel = new StackPanel();
        issuesScroll.Content = _issuesPanel;
        Grid.SetRow(issuesScroll, 5);
        root.Children.Add(issuesScroll);

        // 底部状态
        var footer = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 10, 0, 0) };
        _progress = new ProgressBar { IsIndeterminate = true, Width = 120, Height = 6, Visibility = Visibility.Collapsed, Margin = new Thickness(0, 0, 10, 0), VerticalAlignment = VerticalAlignment.Center };
        footer.Children.Add(_progress);
        _status = new TextBlock { Foreground = MutedBrush, FontSize = 12, TextWrapping = TextWrapping.Wrap, VerticalAlignment = VerticalAlignment.Center };
        footer.Children.Add(_status);
        Grid.SetRow(footer, 6);
        root.Children.Add(footer);

        Content = root;
    }

    private void RefreshUi()
    {
        if (_data.Text.Length > 0)
        {
            var when = _data.SavedAt > 0 ? DateTimeOffset.FromUnixTimeMilliseconds(_data.SavedAt).ToLocalTime().ToString("MM-dd HH:mm") : "";
            var src = string.IsNullOrWhiteSpace(_data.Source) ? "未知来源" : _data.Source;
            _subtitle.Text = "来源：" + src + " · " + _data.Text.Length + " 字" + (when.Length > 0 ? " · 保存于 " + when : "") + (_data.CheckedAt > 0 ? " · 查错于 " + DateTimeOffset.FromUnixTimeMilliseconds(_data.CheckedAt).ToLocalTime().ToString("MM-dd HH:mm") : "");
        }
        else
        {
            _subtitle.Text = "还没有获取到的上文。";
        }
        SetContextText(_data.Text, _data.Issues);
        RefreshResult();
        _progress.Visibility = _checking ? Visibility.Visible : Visibility.Collapsed;
        _recheckBtn.IsEnabled = !_checking;
        _recheckBtn.Content = _checking ? "查错中…" : "重新查错";
        _status.Text = _checking ? "正在用当前模型查错…" : _statusMessage;
        _status.Foreground = _statusError && !_checking ? RedBrush : MutedBrush;
    }

    private void RefreshResult()
    {
        _issuesPanel.Children.Clear();
        var hasText = _data.Text.Trim().Length > 0;
        if (!hasText)
        {
            _resultTitle.Text = "还没有可查看的上文";
            _issuesPanel.Children.Add(new TextBlock
            {
                Text = "没有可检查的上文。先在编辑器里触发一次续写取材（悬浮球 / 热键），或在设置里把「从哪儿取上文」设为文件并选好文件，然后点「重新查错」。",
                Foreground = MutedBrush, FontSize = 13, TextWrapping = TextWrapping.Wrap,
            });
            return;
        }
        if (_data.CheckedAt <= 0)
        {
            _resultTitle.Text = "尚未查错";
            _issuesPanel.Children.Add(new TextBlock
            {
                Text = "还没有查错结果。点右上角「重新查错」，用当前模型检查下面这段上文。",
                Foreground = MutedBrush, FontSize = 13, TextWrapping = TextWrapping.Wrap,
            });
            return;
        }
        var typo = _data.Issues.Count(i => i.Type != "logic");
        var logic = _data.Issues.Count(i => i.Type == "logic");
        if (_data.Issues.Count == 0)
        {
            _resultTitle.Text = "查错结果：未发现错字或逻辑错误";
            _issuesPanel.Children.Add(new TextBlock
            {
                Text = "未发现错字或逻辑错误。",
                Foreground = AccentBrush, FontSize = 13, TextWrapping = TextWrapping.Wrap,
            });
            return;
        }
        _resultTitle.Text = "查错结果（" + _data.Issues.Count + " 处：错字 " + typo + " · 逻辑 " + logic + "）";
        foreach (var issue in _data.Issues) _issuesPanel.Children.Add(BuildIssueCard(issue));
    }

    private UIElement BuildIssueCard(ProofIssue issue)
    {
        var isLogic = issue.Type == "logic";
        var card = new Border
        {
            Background = CardBrush, BorderBrush = StrokeBrush, BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(8), Padding = new Thickness(12, 10, 12, 10), Margin = new Thickness(0, 0, 0, 8),
        };
        var sp = new StackPanel();
        sp.Children.Add(new TextBlock
        {
            Text = isLogic ? "● 逻辑 / 矛盾" : "● 错字 / 用字",
            Foreground = isLogic ? PurpleBrush : RedBrush, FontWeight = FontWeights.Bold, FontSize = 13,
        });
        sp.Children.Add(new TextBlock
        {
            Text = "「" + issue.Quote + "」", Foreground = InkBrush, FontSize = 14,
            TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 4, 0, 2),
        });
        if (!string.IsNullOrWhiteSpace(issue.Suggest))
            sp.Children.Add(new TextBlock
            {
                Text = (isLogic ? "建议：" : "改为：") + issue.Suggest, Foreground = InkBrush, FontSize = 13,
                TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 2),
            });
        if (!string.IsNullOrWhiteSpace(issue.Reason))
            sp.Children.Add(new TextBlock
            {
                Text = "原因：" + issue.Reason, Foreground = MutedBrush, FontSize = 12,
                TextWrapping = TextWrapping.Wrap,
            });
        card.Child = sp;
        return card;
    }

    private void SetContextText(string text, List<ProofIssue> issues)
    {
        _contextText.Inlines.Clear();
        RedHighlights = 0;
        PurpleHighlights = 0;
        if (string.IsNullOrWhiteSpace(text))
        {
            _contextText.Inlines.Add(new Run("（还没有上文）") { Foreground = MutedBrush });
            return;
        }
        var marks = new List<(int start, int end, string type)>();
        foreach (var issue in issues)
        {
            if (string.IsNullOrWhiteSpace(issue.Quote)) continue;
            var at = text.IndexOf(issue.Quote, StringComparison.Ordinal);
            if (at < 0) continue;
            var end = at + issue.Quote.Length;
            if (marks.Any(m => at < m.end && end > m.start)) continue;
            marks.Add((at, end, issue.Type == "logic" ? "logic" : "typo"));
        }
        marks.Sort((a, b) => a.start.CompareTo(b.start));
        var pos = 0;
        foreach (var m in marks)
        {
            if (m.start > pos) _contextText.Inlines.Add(new Run(text.Substring(pos, m.start - pos)) { Foreground = InkBrush });
            var isLogic = m.type == "logic";
            var run = new Run(text.Substring(m.start, m.end - m.start))
            {
                Foreground = isLogic ? PurpleBrush : RedBrush,
                Background = isLogic ? PurpleBgBrush : RedBgBrush,
                FontWeight = FontWeights.SemiBold,
                TextDecorations = TextDecorations.Underline,
            };
            _contextText.Inlines.Add(run);
            if (isLogic) PurpleHighlights++; else RedHighlights++;
            pos = m.end;
        }
        if (pos < text.Length) _contextText.Inlines.Add(new Run(text.Substring(pos)) { Foreground = InkBrush });
    }

    public async Task StartCheckAsync()
    {
        if (_checking) return;
        _data = _app.ResolveLastContext();
        if (_data.Text.Trim().Length == 0)
        {
            _statusError = true;
            _statusMessage = "还没有获取到上文。先在编辑器里触发一次续写取材，或在设置里把「从哪儿取上文」设为文件并选好文件。";
            RefreshUi();
            return;
        }
        _checking = true;
        _statusError = false;
        RefreshUi();
        try
        {
            var text = _data.Text;
            var outcome = await Task.Run(() => Proofreader.Check(_app.Cfg, _app.Log, text));
            _data = LastContextStore.Load();
            if (outcome.Ok)
            {
                _statusError = false;
                _statusMessage = outcome.Issues.Count == 0 ? "未发现错字或逻辑错误。" : "查错完成：发现 " + outcome.Issues.Count + " 处问题。";
            }
            else
            {
                _statusError = true;
                _statusMessage = outcome.ErrorText;
            }
        }
        catch (Exception exc)
        {
            _data = LastContextStore.Load();
            _statusError = true;
            _statusMessage = "查错失败：" + exc.Message;
        }
        finally
        {
            _checking = false;
            RefreshUi();
        }
    }
}
