using System;
using System.Collections.Generic;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows;
using MuseWrite.Core;

namespace MuseWrite.App;

public static class Program
{
    [DllImport("kernel32.dll")]
    private static extern bool AttachConsole(int dwProcessId);

    [STAThread]
    public static int Main(string[] args)
    {
        if (args.Contains("--version"))
        {
            try
            {
                AttachConsole(-1);
                Console.WriteLine(AppInfo.AppName + " " + AppInfo.Version + "（契约 v" + AppInfo.ContractVersion + "）");
            }
            catch { }
            return 0;
        }

        var mutex = Win32.AcquireSingleInstance();
        if (mutex is null)
        {
            try
            {
                using var ev = EventWaitHandle.OpenExisting(@"Local\MuseWrite.OpenSettings");
                ev.Set();
                return 0;
            }
            catch
            {
                var msg = "灵感续已经在运行了（同一个用户只允许一个实例）。\n\n" +
                          "它没有主窗口，是热键驱动的悬浮面板：\n" +
                          "　Ctrl+Alt+Space　生成三条候选\n" +
                          "　Ctrl+Alt+S　　　打开设置\n" +
                          "　Ctrl+Alt+X　　　收起面板";
                System.Windows.MessageBox.Show(msg, AppInfo.AppName, MessageBoxButton.OK, MessageBoxImage.Information);
                return 3;
            }
        }

        string explicitConfig = "";
        for (int i = 0; i < args.Length; i++)
        {
            if (args[i] == "--config" && i + 1 < args.Length) explicitConfig = args[++i];
        }
        var (cfg, path) = Config.LoadConfig(explicitConfig);

        EventWaitHandle? openEvent = null;
        try { openEvent = new EventWaitHandle(false, EventResetMode.AutoReset, @"Local\MuseWrite.OpenSettings"); }
        catch { }

        var application = new System.Windows.Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        var controller = new AppController(cfg, path, args);
        application.Startup += (_, _) => controller.Start(args, openEvent);
        application.Run();
        GC.KeepAlive(mutex);
        return 0;
    }
}
