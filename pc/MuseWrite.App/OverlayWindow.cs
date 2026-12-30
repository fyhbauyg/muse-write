using System;
using System.Collections.Generic;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Threading;
using MuseWrite.Core;

namespace MuseWrite.App;

/// <summary>无边框 / 置顶 / 不进任务栏 / 不抢焦点的三候选悬浮窗。</summary>
public sealed class OverlayWindow : Window
{
    private sealed class CardParts
    {
        public Border Frame = null!;
        public TextBlock Badge = null!;
        public TextBlock Text = null!;
    }

    public const double BaseWidth = 568;
    private static readonly Brush Bg = Brush(0x1b, 0x1d, 0x22);
    private static readonly Brush CardBg = Brush(0x26, 0x29, 0x32);
    private static readonly Brush CardBgSel = Brush(0x33, 0x46, 0x5e);
    private static readonly Brush CardBorder = Brush(0x33, 0x38, 0x44);
    private static readonly Brush Fg = Brush(0xe9, 0xea, 0xee);
    private static readonly Brush Muted = Brush(0x9a, 0xa1, 0xad);
    private static readonly Brush Accent = Brush(0x4f, 0x8b, 0xd6);
    private static readonly Brush Err = Brush(0xe0, 0x6c, 0x75);

    private readonly AppController _app;
    private readonly TextBlock _meta;
    private readonly TextBlock _status;
    private readonly TextBlock _hint;
    private readonly List<CardParts> _cards = new();
    private IntPtr _hwnd;
    private DispatcherTimer? _autoHideTimer;

    public string Kind { get; private set; } = "idle";
    public int Index { get; private set; }
    public int CardCount => _cards.Count;
    public string FirstCardText => _cards.Count > 0 ? _cards[0].Text.Text : "";
    public string StatusText => _status.Text;
    public List<CandidateItem> Candidates { get; private set; } = new();
    public GenerationResult? Result { get; private set; }

    private static Brush Brush(byte r, byte g, byte b) => new SolidColorBrush(Color.FromRgb(r, g, b));

    public OverlayWindow(AppController app)
    {
        _app = app;
        WindowStyle = WindowStyle.None;
        AllowsTransparency = true;
        Background = System.Windows.Media.Brushes.Transparent;
        Topmost = true;
        ShowInTaskbar = false;
        ShowActivated = false;
        ResizeMode = ResizeMode.NoResize;
        Width = BaseWidth;
        FontFamily = new FontFamily("Microsoft YaHei UI");
        SizeToContent = SizeToContent.Height;
        MinHeight = 132;
        WindowStartupLocation = WindowStartupLocation.Manual;
        Left = -32000;
        Top = -32000;

        var outer = new Border
        {
            Background = Bg,
            CornerRadius = new CornerRadius(8),
        };
        var root = new StackPanel { Margin = new Thickness(0) };
        outer.Child = root;

        var header = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(12, 7, 12, 3) };
        header.Children.Add(new TextBlock
        {
            Text = "灵感续 · 三候选", Foreground = Accent, FontSize = 13, FontWeight = FontWeights.Bold,
        });
        _meta = new TextBlock { Foreground = Muted, FontSize = 11, Margin = new Thickness(8, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center };
        header.Children.Add(_meta);
        root.Children.Add(header);

        var body = new StackPanel { Margin = new Thickness(8, 0, 8, 2) };
        for (int i = 0; i < AppInfo.CandidateCount; i++)
        {
            var index = i;
            var card = new Border
            {
                Background = CardBg,
                BorderBrush = CardBorder,
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(8),
                Margin = new Thickness(0, 3, 0, 3),
                Padding = new Thickness(8, 6, 8, 6),
                Cursor = Cursors.Hand,
            };
            var grid = new Grid();
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(22) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            var badge = new TextBlock
            {
                Text = (i + 1).ToString(), Foreground = Accent, FontSize = 14, FontWeight = FontWeights.Bold,
                VerticalAlignment = VerticalAlignment.Top,
            };
            var text = new TextBlock
            {
                Foreground = Fg, FontSize = 13.5, TextWrapping = TextWrapping.Wrap,
                VerticalAlignment = VerticalAlignment.Top,
            };
            Grid.SetColumn(badge, 0);
            Grid.SetColumn(text, 1);
            grid.Children.Add(badge);
            grid.Children.Add(text);
            card.Child = grid;
            card.MouseLeftButtonUp += (_, _) => OnClick(index);
            card.MouseRightButtonUp += (_, e) => { OnCopy(index); e.Handled = true; };
            _cards.Add(new CardParts { Frame = card, Badge = badge, Text = text });
            body.Children.Add(card);
        }
        root.Children.Add(body);

        var footer = new Grid { Margin = new Thickness(8, 1, 8, 4) };
        footer.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        footer.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        footer.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var closeBtn = FlatButton("关闭", () => Hide());
        footer.Children.Add(closeBtn);
        _status = new TextBlock
        {
            Foreground = Muted, FontSize = 11, TextWrapping = TextWrapping.Wrap,
            VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(8, 0, 6, 0),
        };
        Grid.SetColumn(_status, 1);
        footer.Children.Add(_status);
        var regen = FlatButton("换一批", () => _app.Generate());
        Grid.SetColumn(regen, 2);
        footer.Children.Add(regen);
        root.Children.Add(footer);

        _hint = new TextBlock
        {
            Foreground = Brush(0x7c, 0x84, 0x92), FontSize = 10, TextWrapping = TextWrapping.Wrap,
            Margin = new Thickness(12, 0, 12, 4), Visibility = Visibility.Collapsed,
        };
        root.Children.Add(_hint);
        Content = outer;

        PreviewKeyDown += OnPreviewKeyDown;
        SourceInitialized += (_, _) =>
        {
            _hwnd = new WindowInteropHelper(this).Handle;
            Win32.WinSetOverlayStyles(_hwnd);
        };
    }

    private static Button FlatButton(string text, Action click)
    {
        var b = new Button
        {
            Content = text, Background = Brush(0x2f, 0x35, 0x40), Foreground = Fg,
            BorderThickness = new Thickness(0), Padding = new Thickness(10, 2, 10, 2),
            FontSize = 11, FontFamily = new FontFamily("Microsoft YaHei UI"),
            Cursor = Cursors.Hand,
        };
        // 去掉 WPF 默认按钮模板的灰色悬停外观，保持紧凑
        var template = new ControlTemplate(typeof(Button));
        var border = new FrameworkElementFactory(typeof(Border));
        border.SetValue(Border.BackgroundProperty, new TemplateBindingExtension(BackgroundProperty));
        border.SetValue(Border.PaddingProperty, new TemplateBindingExtension(PaddingProperty));
        border.SetValue(Border.CornerRadiusProperty, new CornerRadius(4));
        var presenter = new FrameworkElementFactory(typeof(ContentPresenter));
        presenter.SetValue(ContentPresenter.HorizontalAlignmentProperty, HorizontalAlignment.Center);
        presenter.SetValue(ContentPresenter.VerticalAlignmentProperty, VerticalAlignment.Center);
        presenter.SetValue(System.Windows.Documents.TextElement.ForegroundProperty, new TemplateBindingExtension(ForegroundProperty));
        presenter.SetValue(System.Windows.Documents.TextElement.FontSizeProperty, new TemplateBindingExtension(FontSizeProperty));
        presenter.SetValue(System.Windows.Documents.TextElement.FontFamilyProperty, new TemplateBindingExtension(FontFamilyProperty));
        border.AppendChild(presenter);
        template.VisualTree = border;
        b.Template = template;
        b.Click += (_, _) => click();
        return b;
    }

    private void OnPreviewKeyDown(object sender, KeyEventArgs e)
    {
        if (Kind != "result")
        {
            if (e.Key == Key.Escape) { Hide(); e.Handled = true; }
            return;
        }
        switch (e.Key)
        {
            case Key.Up: Move(-1); e.Handled = true; break;
            case Key.Down: Move(1); e.Handled = true; break;
            case Key.Enter: _app.Insert(Index); e.Handled = true; break;
            case Key.Escape: Hide(); e.Handled = true; break;
            case Key.D1: case Key.NumPad1: _app.Insert(0); e.Handled = true; break;
            case Key.D2: case Key.NumPad2: _app.Insert(1); e.Handled = true; break;
            case Key.D3: case Key.NumPad3: _app.Insert(2); e.Handled = true; break;
        }
    }

    public void SetHint(string? text)
    {
        text ??= "";
        _hint.Text = text;
        _hint.Visibility = text.Trim().Length > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void ResetCards()
    {
        foreach (var c in _cards)
        {
            c.Text.Text = "";
            c.Text.Foreground = Fg;
            c.Frame.Background = CardBg;
            c.Frame.BorderBrush = CardBorder;
            c.Badge.Foreground = Accent;
        }
    }

    private void Paint()
    {
        for (int i = 0; i < _cards.Count; i++)
        {
            var selected = i == Index && Kind == "result";
            _cards[i].Frame.Background = selected ? CardBgSel : CardBg;
            _cards[i].Frame.BorderBrush = selected ? Accent : CardBorder;
            _cards[i].Badge.Foreground = selected ? System.Windows.Media.Brushes.White : Accent;
        }
    }

    public void Select(int index, bool repaint = true)
    {
        Index = Math.Max(0, Math.Min(index, _cards.Count - 1));
        if (repaint) Paint();
    }

    public void Move(int delta)
    {
        if (Kind != "result") return;
        Select((Index + delta + _cards.Count) % _cards.Count);
    }

    public void ShowOverlay(int minHeight = 132)
    {
        try
        {
            _autoHideTimer?.Stop();
            MinHeight = minHeight;
            if (!IsVisible) Show();
            UpdateLayout();
            var dpi = VisualTreeHelper.GetDpi(this);
            var wa = Win32.WorkArea();
            var areaDip = ((int)Math.Round(wa.left / dpi.DpiScaleX), (int)Math.Round(wa.top / dpi.DpiScaleY),
                (int)Math.Round(wa.right / dpi.DpiScaleX), (int)Math.Round(wa.bottom / dpi.DpiScaleY));
            var cur = Win32.PointerPos();
            var cursorDip = ((int)Math.Round(cur.x / dpi.DpiScaleX), (int)Math.Round(cur.y / dpi.DpiScaleY));
            var height = (int)Math.Ceiling(Math.Max(ActualHeight, minHeight));
            var pos = DesktopMath.OverlayPosition(_app.Cfg.Str("overlay_anchor", "cursor"), (int)Math.Round(Width), height, areaDip, cursorDip);
            Left = pos.x;
            Top = pos.y;
            UpdateLayout();
            var handle = _hwnd != IntPtr.Zero ? _hwnd : new WindowInteropHelper(this).Handle;
            if (handle != IntPtr.Zero) Win32.WinSetOverlayStyles(handle);
        }
        catch { }
    }

    public void ShowStartupHint(int seconds = 20)
    {
        Kind = "idle";
        Result = null;
        Candidates.Clear();
        ResetCards();
        _cards[0].Text.Text = "灵感续已就绪（v" + AppInfo.Version + "）";
        _cards[1].Text.Text = "点左下角绿色「续」球，或双击托盘图标：生成三条候选";
        _cards[2].Text.Text = "右键「续」球 / 托盘图标：打开设置、退出";
        _meta.Text = "后台待命中";
        _meta.Foreground = Muted;
        _status.Text = "选中后点卡片写入，右键只复制。";
        SetHint("");
        ShowOverlay(168);
        _autoHideTimer?.Stop();
        _autoHideTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(seconds) };
        _autoHideTimer.Tick += (_, _) =>
        {
            _autoHideTimer?.Stop();
            if (Kind == "idle") Hide();
        };
        _autoHideTimer.Start();
    }

    public new void Hide()
    {
        Kind = "idle";
        _autoHideTimer?.Stop();
        try { base.Hide(); } catch { }
    }

    public void ShowBusy()
    {
        Kind = "busy";
        Result = null;
        Candidates.Clear();
        ResetCards();
        _cards[0].Text.Text = "正在续写…";
        _meta.Text = "请求中";
        _meta.Foreground = Muted;
        _status.Text = "正在请求模型；等三条候选出来再选。　Esc 可关掉面板";
        SetHint("");
        ShowOverlay();
    }

    public void ShowResult(GenerationResult res, string? statusOverride = null, string? hintOverride = null)
    {
        Kind = "result";
        Result = res;
        Candidates = res.Candidates.Take(AppInfo.CandidateCount).ToList();
        ResetCards();
        for (int i = 0; i < _cards.Count; i++)
        {
            if (i < Candidates.Count) _cards[i].Text.Text = Candidates[i].Text;
            else
            {
                _cards[i].Text.Text = "（这条空着，点「换一批」再来）";
                _cards[i].Text.Foreground = Muted;
            }
        }
        var badge = res.Degraded ? " · 降级补足" : "";
        var src = _app.LastSourceLabel;
        var srcTxt = string.IsNullOrEmpty(src) ? "" : " · 上文：" + src;
        _meta.Text = Prompt.StyleLabelZh(res.Style) + " · 用时 " + (res.ElapsedMs / 1000.0).ToString("F1") + " 秒" + badge + srcTxt;
        _meta.Foreground = Muted;
        _status.Text = statusOverride ?? "点一张卡片直接回填；↑↓ 选、Enter 确认；右键只复制。";
        SetHint(hintOverride ?? "");
        Select(0, repaint: false);
        Paint();
        ShowOverlay();
    }

    public void ShowError(string message, string nextText = "", bool keep = false)
    {
        Kind = "error";
        if (!keep) ResetCards();
        _meta.Text = "出错了";
        _meta.Foreground = Err;
        _status.Text = message;
        SetHint(nextText);
        ShowOverlay();
    }

    public void ShowNote(string message, string nextText = "")
    {
        _meta.Text = "提示";
        _meta.Foreground = Muted;
        _status.Text = message;
        SetHint(nextText);
        ShowOverlay();
    }

    private void OnClick(int index)
    {
        if (Kind != "result") return;
        Select(index);
        _app.Insert(index);
    }

    private void OnCopy(int index)
    {
        if (Kind != "result" || index >= Candidates.Count) return;
        var text = Candidates[index].Text;
        if (Win32.ClipboardSetText(text))
            _status.Text = "已复制第 " + (index + 1) + " 条到剪贴板。";
        else
            _status.Text = ErrorCatalog.ErrorText("MW-E130");
    }
}
