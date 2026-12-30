using System;
using System.IO;
using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Shapes;
using MuseWrite.Core;
using IOPath = System.IO.Path;

namespace MuseWrite.App;

/// <summary>屏幕常驻圆形「续」球：左键单击生成、按住拖动、右键菜单。</summary>
public sealed class FloatBallWindow : Window
{
    public const double BallSize = 58;
    private readonly AppController _app;
    private bool _dragging;
    private bool _moved;
    private double _startLeft, _startTop;
    private Point _dragStart;

    public FloatBallWindow(AppController app)
    {
        _app = app;
        Width = BallSize;
        Height = BallSize;
        WindowStyle = WindowStyle.None;
        AllowsTransparency = true;
        Background = System.Windows.Media.Brushes.Transparent;
        Topmost = true;
        ShowInTaskbar = false;
        ShowActivated = false;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.Manual;

        var grid = new Grid { Background = System.Windows.Media.Brushes.Transparent, Cursor = Cursors.Hand };
        var mainBrush = new SolidColorBrush(Color.FromRgb(0x2f, 0x6f, 0x5b));
        var edgeBrush = new SolidColorBrush(Color.FromRgb(0x24, 0x59, 0x4a));
        var ellipse = new Ellipse
        {
            Fill = mainBrush, Stroke = edgeBrush, StrokeThickness = 1,
            Margin = new Thickness(1),
        };
        var label = new TextBlock
        {
            Text = "续", Foreground = System.Windows.Media.Brushes.White,
            FontFamily = new FontFamily("Microsoft YaHei UI"), FontSize = 20, FontWeight = FontWeights.Bold,
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center,
        };
        grid.Children.Add(ellipse);
        grid.Children.Add(label);
        Content = grid;

        var pos = LoadPos();
        Left = pos.x;
        Top = pos.y;

        MouseLeftButtonDown += (_, e) =>
        {
            _dragging = true;
            _moved = false;
            _dragStart = e.GetPosition(this);
            _startLeft = Left;
            _startTop = Top;
            CaptureMouse();
        };
        MouseMove += (_, e) =>
        {
            if (!_dragging) return;
            var cur = e.GetPosition(this);
            var dx = cur.X - _dragStart.X;
            var dy = cur.Y - _dragStart.Y;
            if (Math.Abs(dx) + Math.Abs(dy) > 4) _moved = true;
            if (_moved)
            {
                Left = _startLeft + dx;
                Top = _startTop + dy;
            }
        };
        MouseLeftButtonUp += (_, _) =>
        {
            if (!_dragging) return;
            _dragging = false;
            ReleaseMouseCapture();
            if (_moved)
            {
                SavePos(Left, Top);
            }
            else
            {
                _app.Generate();
            }
        };
        MouseRightButtonUp += (_, e) =>
        {
            ShowMenu();
            e.Handled = true;
        };
        SourceInitialized += (_, _) => Win32.WinSetOverlayStyles(new WindowInteropHelper(this).Handle);
    }

    private static string PosFile => IOPath.Combine(AppInfo.LocalAppData, AppInfo.AppId, "ball.json");

    private (double x, double y) LoadPos()
    {
        try
        {
            if (File.Exists(PosFile))
            {
                var o = JsonNode.Parse(File.ReadAllText(PosFile)) as JsonObject;
                var x = o?.Int("x", -1) ?? -1;
                var y = o?.Int("y", -1) ?? -1;
                var sw = SystemParameters.PrimaryScreenWidth;
                var sh = SystemParameters.PrimaryScreenHeight;
                if (x >= 0 && x <= sw - BallSize && y >= 0 && y <= sh - BallSize) return (x, y);
            }
        }
        catch { }
        return (SystemParameters.PrimaryScreenWidth - BallSize - 36, SystemParameters.PrimaryScreenHeight / 2 - BallSize / 2);
    }

    private static void SavePos(double x, double y)
    {
        try
        {
            Directory.CreateDirectory(IOPath.GetDirectoryName(PosFile)!);
            var o = new JsonObject { ["x"] = (int)Math.Round(x), ["y"] = (int)Math.Round(y) };
            File.WriteAllText(PosFile, o.ToJsonString());
        }
        catch { }
    }

    private void ShowMenu()
    {
        var menu = new ContextMenu { Placement = PlacementMode.MousePoint };
        var gen = new MenuItem { Header = "生成三条候选" };
        gen.Click += (_, _) => _app.Generate();
        var proof = new MenuItem { Header = "查错（错字 / 逻辑）" };
        proof.Click += (_, _) => _app.OpenContextReview(true);
        var settings = new MenuItem { Header = "打开设置" };
        settings.Click += (_, _) => _app.OpenSettings();
        var hide = new MenuItem { Header = "隐藏悬浮球（设置里可再打开）" };
        hide.Click += (_, _) => HideFromMenu();
        var quit = new MenuItem { Header = "退出" };
        quit.Click += (_, _) => _app.Quit();
        menu.Items.Add(gen);
        menu.Items.Add(proof);
        menu.Items.Add(settings);
        menu.Items.Add(new Separator());
        menu.Items.Add(hide);
        menu.Items.Add(quit);
        menu.IsOpen = true;
    }

    private void HideFromMenu()
    {
        HideBall();
        var cfg = (JsonObject)_app.Cfg.DeepClone();
        cfg["ball_enabled"] = false;
        try { _app.ApplyConfig(cfg); } catch { }
    }

    public void ShowBall()
    {
        try
        {
            if (!IsVisible) Show();
            Topmost = true;
        }
        catch { }
    }

    public void HideBall()
    {
        try { base.Hide(); } catch { }
    }
}
