using System;
using System.Diagnostics;
using System.IO;
using System.Windows;
using MuseWrite.Core;
using WinForms = System.Windows.Forms;

namespace MuseWrite.App;

public sealed class TrayController : IDisposable
{
    private readonly AppController _app;
    private readonly WinForms.NotifyIcon _icon;

    public TrayController(AppController app)
    {
        _app = app;
        _icon = new WinForms.NotifyIcon();
        System.Drawing.Icon? icon = null;
        try
        {
            var ico = AppInfo.FindResource("musewrite.ico") ?? Path.Combine(AppInfo.BaseDir, "assets", "musewrite.ico");
            if (File.Exists(ico)) icon = new System.Drawing.Icon(ico);
        }
        catch { }
        if (icon is null)
        {
            try
            {
                var exe = Environment.ProcessPath;
                if (!string.IsNullOrEmpty(exe))
                {
                    var assoc = System.Drawing.Icon.ExtractAssociatedIcon(exe);
                    if (assoc is not null) icon = assoc;
                }
            }
            catch { }
        }
        _icon.Icon = icon ?? System.Drawing.SystemIcons.Application;
        _icon.Text = "灵感续 MuseWrite v" + AppInfo.Version;
        _icon.ContextMenuStrip = BuildMenu();
        _icon.DoubleClick += (_, _) => Dispatch(() => _app.Generate());
        _icon.Visible = true;
    }

    private WinForms.ContextMenuStrip BuildMenu()
    {
        var menu = new WinForms.ContextMenuStrip();
        var hotkeysOn = _app.Cfg.Bool("hotkeys_enabled", true);
        var gen = _app.Cfg.Str("hotkey_generate", "Ctrl+Alt+Space");
        var st = _app.Cfg.Str("hotkey_settings", "Ctrl+Alt+S");
        menu.Items.Add("生成三条候选（" + (hotkeysOn ? gen : "快捷键总开关已关闭") + "）", null,
            (_, _) => Dispatch(() => _app.Generate()));
        menu.Items.Add("查错（错字 / 逻辑）", null,
            (_, _) => Dispatch(() => _app.OpenContextReview(true)));
        menu.Items.Add("查看上下文 / 查错结果", null,
            (_, _) => Dispatch(() => _app.OpenContextReview(false)));
        menu.Items.Add("设置（" + (hotkeysOn ? st : "打开设置里开启快捷键") + "）", null,
            (_, _) => Dispatch(() => _app.OpenSettings()));
        menu.Items.Add(new WinForms.ToolStripSeparator());
        menu.Items.Add("打开项目主页 / 更新日志", null, (_, _) =>
        {
            try { Process.Start(new ProcessStartInfo(AppInfo.RepoUrl) { UseShellExecute = true }); } catch { }
        });
        menu.Items.Add(new WinForms.ToolStripSeparator());
        menu.Items.Add("退出", null, (_, _) => Dispatch(() => _app.Quit()));
        return menu;
    }

    private static void Dispatch(Action action)
    {
        try
        {
            var d = System.Windows.Application.Current?.Dispatcher;
            if (d is null) action();
            else d.BeginInvoke(action);
        }
        catch { }
    }

    public void Dispose()
    {
        try
        {
            _icon.Visible = false;
            _icon.Dispose();
        }
        catch { }
    }
}
