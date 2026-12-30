// 灵感续 PC 统一入口（绿色版 + 安装程序合一，仿 RustDesk）：
//   双击（统一版，定义了 UNIFIED）→ 二选一：「直接使用」或「安装」
//     直接使用 → 解出内嵌运行时到 %LOCALAPPDATA%\MuseWrite\runtime\<版本> 并启动（不碰 %TEMP%）
//     安装     → 进入安装选项：安装到 用户目录 / 系统目录 / 自定义目录；可选 桌面快捷方式、开始菜单快捷方式
//                用户目录直接装（不需要管理员）；系统目录/自定义到受限位置时自动请求 UAC，以管理员身份继续
//   装好的副本（不带 UNIFIED 编译）启动即直接运行；带 --uninstall 可卸载自己
using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Security.Principal;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

namespace MuseWriteLauncher
{
    static class Program
    {
const string VER = "1.0.85";
        const string PAYLOAD = "payload.zip";
        static readonly Color ACCENT = Color.FromArgb(0x2F, 0x6F, 0x5B);
        static readonly Color MUTED = Color.FromArgb(0x6B, 0x72, 0x80);
        static readonly Color DANGER = Color.FromArgb(0xB9, 0x1C, 0x1C);

        static string LocalAppDataDir
        {
            get
            {
                string lad = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
                if (string.IsNullOrEmpty(lad)) lad = Environment.GetEnvironmentVariable("LOCALAPPDATA");
                if (string.IsNullOrEmpty(lad))
                    lad = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "AppData", "Local");
                return lad;
            }
        }
        static string LocalDir
        {
            get { return Path.Combine(LocalAppDataDir, "MuseWrite"); }
        }
        static string LogDir { get { return Path.Combine(LocalDir, "setup"); } }

        static void Log(string msg)
        {
            try
            {
                Directory.CreateDirectory(LogDir);
                File.AppendAllText(Path.Combine(LogDir, "setup.log"), DateTime.Now.ToString("yyyy-MM-ddTHH:mm:ss") + "  " + msg + "\r\n");
            }
            catch { }
        }

        static bool IsAdmin()
        {
            try
            {
                return new WindowsPrincipal(WindowsIdentity.GetCurrent()).IsInRole(WindowsBuiltInRole.Administrator);
            }
            catch { return false; }
        }

        // ---------------- 运行时解包 / 绿色版运行 ----------------
        static void ExtractPayload(string dir, Action<int, string> report = null)
        {
            Directory.CreateDirectory(dir);
            using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream(PAYLOAD))
            {
                if (s == null) throw new Exception("缺少运行时资源");
                using (var zip = new ZipArchive(s, ZipArchiveMode.Read))
                {
                    int total = 0;
                    foreach (var e in zip.Entries)
                        if (!e.FullName.EndsWith("/") && !e.FullName.EndsWith("\\")) total++;
                    int done = 0;
                    foreach (var e in zip.Entries)
                    {
                        string rel = e.FullName.Replace('/', Path.DirectorySeparatorChar);
                        string dest = Path.Combine(dir, rel);
                        if (rel.EndsWith(Path.DirectorySeparatorChar.ToString())) { Directory.CreateDirectory(dest); continue; }
                        Directory.CreateDirectory(Path.GetDirectoryName(dest));
                        using (var input = e.Open())
                        using (var output = File.Create(dest))
                            input.CopyTo(output);
                        done++;
                        if (report != null)
                        {
                            int pct = 10 + (total > 0 ? (int)(70L * done / total) : 70);
                            report(pct, "解压 " + done + "/" + total + "  " + e.FullName);
                        }
                    }
                }
            }
        }

        static int RunPortable(string[] args)
        {
            try
            {
                // 已安装布局：目录里同时有启动器 MuseWrite.exe 和本体 MuseWriteApp.exe → 直接运行本体
                string here = Path.GetDirectoryName(Application.ExecutablePath);
                string localApp = Path.Combine(here, "MuseWriteApp.exe");
                if (File.Exists(localApp))
                {
                    var lpsi = new ProcessStartInfo(localApp);
                    lpsi.WorkingDirectory = here;
                    lpsi.UseShellExecute = false;
                    var lsb = new System.Text.StringBuilder();
                    foreach (var a in args)
                    {
                        if (lsb.Length > 0) lsb.Append(' ');
                        lsb.Append(a);
                    }
                    lpsi.Arguments = lsb.ToString();
                    Process.Start(lpsi);
                    return 0;
                }
                string runtime = Path.Combine(LocalDir, "runtime", VER);
                string exe = Path.Combine(runtime, "MuseWriteApp.exe");
                if (!File.Exists(exe) || !File.Exists(Path.Combine(runtime, "MuseWriteApp.dll")))
                {
                    string tmp = runtime + ".tmp-" + Process.GetCurrentProcess().Id;
                    if (Directory.Exists(tmp)) Directory.Delete(tmp, true);
                    ExtractPayload(tmp);
                    if (Directory.Exists(runtime)) Directory.Delete(runtime, true);
                    Directory.Move(tmp, runtime);
                }
                var psi = new ProcessStartInfo(exe);
                psi.WorkingDirectory = runtime;
                psi.UseShellExecute = false;
                var sb = new System.Text.StringBuilder();
                foreach (var a in args)
                {
                    string x = a.ToLowerInvariant();
                    if (x == "--portable" || x == "--install" || x == "/install") continue;
                    if (sb.Length > 0) sb.Append(' ');
                    sb.Append(a);
                }
                psi.Arguments = sb.ToString();
                Process.Start(psi);
                return 0;
            }
            catch (Exception ex)
            {
                Log("portable error: " + ex);
                MessageBox.Show("启动失败：" + ex.Message + "\n\n日志：" + Path.Combine(LogDir, "setup.log"), "灵感续",
                    MessageBoxButtons.OK, MessageBoxIcon.Error);
                return 1;
            }
        }

        // ---------------- 快捷方式 / 卸载登记 ----------------
        static void CreateShortcut(string lnkPath, string target, string workDir)
        {
            Directory.CreateDirectory(Path.GetDirectoryName(lnkPath));
            Type shellType = Type.GetTypeFromProgID("WScript.Shell");
            object shell = Activator.CreateInstance(shellType);
            object sc = shellType.InvokeMember("CreateShortcut", System.Reflection.BindingFlags.InvokeMethod, null, shell, new object[] { lnkPath });
            Type scType = sc.GetType();
            scType.InvokeMember("TargetPath", System.Reflection.BindingFlags.SetProperty, null, sc, new object[] { target });
            scType.InvokeMember("WorkingDirectory", System.Reflection.BindingFlags.SetProperty, null, sc, new object[] { workDir });
            scType.InvokeMember("IconLocation", System.Reflection.BindingFlags.SetProperty, null, sc, new object[] { target + ",0" });
            scType.InvokeMember("Description", System.Reflection.BindingFlags.SetProperty, null, sc, new object[] { "灵感续 MuseWrite" });
            scType.InvokeMember("Save", System.Reflection.BindingFlags.InvokeMethod, null, sc, null);
        }

        static string DesktopLnk() { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "灵感续.lnk"); }
        static string StartMenuDir() { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), "灵感续"); }
        static string StartMenuLnk() { return Path.Combine(StartMenuDir(), "灵感续.lnk"); }

        /// <summary>真正落盘：解运行时到 dir，按需建快捷方式，写卸载登记。</summary>
        static void DoInstall(string dir, bool desktop, bool start, Action<int, string> report = null)
        {
            Action<int, string> r = report ?? delegate(int p, string m) { };
            dir = Path.GetFullPath(dir);
            Log("do install dir=" + dir + " desktop=" + desktop + " startmenu=" + start + " admin=" + IsAdmin());
            r(2, "准备安装目录 " + dir);
            ExtractPayload(dir, r);
            r(82, "写入程序文件…");
            string exe = Path.Combine(dir, "MuseWrite.exe");
            string appExe = Path.Combine(dir, "MuseWriteApp.exe");
            // 新 C#/WPF 运行时直接以 MuseWriteApp.exe 发布；旧 Python 版 payload 只有 MuseWrite.exe，需要改名。
            if (!File.Exists(appExe) && File.Exists(exe))
            {
                try { File.Copy(exe, appExe, true); File.Delete(exe); }   // 本体改名（覆盖旧版本体，支持升级安装）
                catch (Exception ux) { throw new Exception("无法替换正在运行的旧版本，请先从托盘退出灵感续再重试：" + ux.Message); }
            }
            if (!File.Exists(appExe)) throw new Exception("解包后找不到 MuseWriteApp.exe");
            r(88, "写入卸载启动器…");
            string self = Application.ExecutablePath;
            if (!string.Equals(Path.GetFullPath(self), Path.GetFullPath(exe), StringComparison.OrdinalIgnoreCase))
            {
                // 用内嵌的迷你启动器（stub）作为已安装副本的 MuseWrite.exe：启动 MuseWriteApp.exe，并负责 --uninstall
                using (var st = Assembly.GetExecutingAssembly().GetManifestResourceStream("stub.exe"))
                {
                    if (st == null) throw new Exception("缺少启动器资源 stub.exe");
                    using (var fs = File.Create(exe)) st.CopyTo(fs);
                }
            }
            r(92, desktop ? "创建桌面快捷方式…" : "跳过桌面快捷方式");
            if (desktop) CreateShortcut(DesktopLnk(), exe, dir);
            else { try { if (File.Exists(DesktopLnk())) File.Delete(DesktopLnk()); } catch { } }
            r(96, start ? "创建开始菜单快捷方式…" : "跳过开始菜单快捷方式");
            if (start) CreateShortcut(StartMenuLnk(), exe, dir);
            else { try { if (File.Exists(StartMenuLnk())) File.Delete(StartMenuLnk()); } catch { } }

            r(98, "写入卸载登记…");
            try
            {
                using (var rk = Registry.CurrentUser.CreateSubKey(@"Software\Microsoft\Windows\CurrentVersion\Uninstall\MuseWrite"))
                {
                    rk.SetValue("DisplayName", "灵感续 MuseWrite");
                    rk.SetValue("DisplayVersion", VER);
                    rk.SetValue("Publisher", "MuseWrite");
                    rk.SetValue("InstallLocation", dir);
                    rk.SetValue("DisplayIcon", exe + ",0");
                    rk.SetValue("UninstallString", "\"" + exe + "\" --uninstall");
                    rk.SetValue("NoModify", 1, RegistryValueKind.DWord);
                    rk.SetValue("NoRepair", 1, RegistryValueKind.DWord);
                }
            }
            catch (Exception ex) { Log("registry warn: " + ex.Message); }
            try
            {
                File.WriteAllText(Path.Combine(dir, "install.json"),
                    "{\"dir\":\"" + dir.Replace("\\", "\\\\") + "\",\"desktop\":" + (desktop ? "true" : "false") +
                    ",\"startmenu\":" + (start ? "true" : "false") + ",\"version\":\"" + VER + "\"}");
            }
            catch { }
            r(100, "安装完成");
            Log("do install done");
        }

        static int UninstallSelf()
        {
            try
            {
                string dir = Path.GetDirectoryName(Application.ExecutablePath);
                string info = Path.Combine(dir, "install.json");
                bool desktop = true, startmenu = true;
                if (File.Exists(info))
                {
                    string t = File.ReadAllText(info);
                    desktop = t.Contains("\"desktop\":true");
                    startmenu = t.Contains("\"startmenu\":true");
                }
                try { if (desktop && File.Exists(DesktopLnk())) File.Delete(DesktopLnk()); } catch { }
                try { if (startmenu && Directory.Exists(StartMenuDir())) Directory.Delete(StartMenuDir(), true); } catch { }
                try { Registry.CurrentUser.DeleteSubKeyTree(@"Software\Microsoft\Windows\CurrentVersion\Uninstall\MuseWrite", false); } catch { }
                Log("uninstall scheduled dir=" + dir);
                var psi = new ProcessStartInfo("cmd.exe",
                    "/c ping -n 3 127.0.0.1 >nul & rmdir /s /q \"" + dir + "\"");
                psi.CreateNoWindow = true;
                psi.UseShellExecute = false;
                Process.Start(psi);
                MessageBox.Show("已卸载灵感续（快捷方式与程序目录正在删除）。", "灵感续", MessageBoxButtons.OK, MessageBoxIcon.Information);
                return 0;
            }
            catch (Exception ex)
            {
                MessageBox.Show("卸载失败：" + ex.Message, "灵感续", MessageBoxButtons.OK, MessageBoxIcon.Error);
                return 1;
            }
        }

#if UNIFIED
        static Form NewWindow(string title, Size size)
        {
            var form = new Form();
            form.Text = title;
            form.ClientSize = size;
            form.FormBorderStyle = FormBorderStyle.FixedDialog;
            form.MaximizeBox = false;
            form.StartPosition = FormStartPosition.CenterScreen;
            form.BackColor = Color.FromArgb(0xF3, 0xF4, 0xF6);
            form.Font = new Font("Microsoft YaHei UI", 9F);
            try { form.Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }
            return form;
        }

        static Button FlatButton(string text, int x, int y, int w, int h, bool primary)
        {
            var b = new Button();
            b.Text = text;
            b.Location = new Point(x, y);
            b.Size = new Size(w, h);
            if (primary)
            {
                b.BackColor = ACCENT; b.ForeColor = Color.White; b.FlatStyle = FlatStyle.Flat; b.FlatAppearance.BorderSize = 0;
            }
            return b;
        }

        /// <summary>第一屏：直接使用 / 安装。</summary>
        static string AskMode()
        {
            using (var form = NewWindow("灵感续 v" + VER, new Size(540, 344)))
            {
                string picked = null;
                var head = new Label();
                head.Text = "灵感续  v" + VER;
                head.Font = new Font("Microsoft YaHei UI", 16F, FontStyle.Bold);
                head.ForeColor = ACCENT;
                head.AutoSize = true;
                head.Location = new Point(24, 18);
                form.Controls.Add(head);

                var sub = new Label();
                sub.Text = "热键驱动的续写悬浮面板。请选择：";
                sub.ForeColor = MUTED;
                sub.AutoSize = true;
                sub.Location = new Point(26, 56);
                form.Controls.Add(sub);

                var bUse = FlatButton("直接使用（免安装）", 24, 96, 236, 54, false);
                bUse.Font = new Font("Microsoft YaHei UI", 10.5F, FontStyle.Bold);
                bUse.Click += delegate { picked = "portable"; form.Close(); };
                form.Controls.Add(bUse);

                var dUse = new Label();
                dUse.Text = "立即运行；不写系统目录，\r\n不弹管理员授权，随时可删。";
                dUse.ForeColor = MUTED;
                dUse.AutoSize = false;
                dUse.Location = new Point(30, 158);
                dUse.Size = new Size(228, 44);
                form.Controls.Add(dUse);

                var bInst = FlatButton("安装", 280, 96, 236, 54, true);
                bInst.Font = new Font("Microsoft YaHei UI", 10.5F, FontStyle.Bold);
                bInst.Click += delegate { picked = "install"; form.Close(); };
                form.Controls.Add(bInst);

                var dInst = new Label();
                dInst.Text = "选安装位置（用户目录 / 系统目录 / 自定义），\r\n自选是否建桌面快捷方式、开始菜单。";
                dInst.ForeColor = MUTED;
                dInst.AutoSize = false;
                dInst.Location = new Point(286, 158);
                dInst.Size = new Size(232, 44);
                form.Controls.Add(dInst);

                var tip = new Label();
                tip.Text = "两种用法共用同一份配置（%LOCALAPPDATA%\\MuseWrite），以后随时重新打开本文件可再选。";
                tip.ForeColor = MUTED;
                tip.AutoSize = false;
                tip.Location = new Point(26, 214);
                tip.Size = new Size(490, 36);
                form.Controls.Add(tip);

                var bExit = new Button();
                bExit.Text = "退出";
                bExit.Size = new Size(84, 32);
                bExit.Location = new Point(432, 286);
                bExit.Click += delegate { form.Close(); };
                form.Controls.Add(bExit);

                Application.Run(form);
                return picked;
            }
        }

        /// <summary>安装进度窗口：真实进度条 + 每一步详情；完成后关闭，另行显示独立的完成界面。</summary>
        static bool RunInstallWithProgress(IWin32Window owner, string dir, bool desktop, bool start, out string error)
        {
            string lastError = null;
            bool ok = false;
            using (var form = NewWindow("正在安装 灵感续 v" + VER, new Size(600, 430)))
            {
                form.ControlBox = false;
                var head = new Label();
                head.Text = "正在安装 灵感续 v" + VER;
                head.Font = new Font("Microsoft YaHei UI", 12F, FontStyle.Bold);
                head.ForeColor = ACCENT; head.AutoSize = true; head.Location = new Point(22, 16);
                form.Controls.Add(head);

                var sub = new Label();
                sub.Text = "安装位置：" + dir;
                sub.ForeColor = MUTED; sub.AutoSize = false; sub.Location = new Point(24, 48); sub.Size = new Size(548, 20);
                form.Controls.Add(sub);

                var status = new Label();
                status.Text = "准备安装…";
                status.ForeColor = MUTED; status.AutoSize = false; status.Location = new Point(24, 76); status.Size = new Size(500, 22);
                form.Controls.Add(status);

                var pct = new Label();
                pct.Text = "0%"; pct.TextAlign = ContentAlignment.MiddleRight; pct.ForeColor = MUTED;
                pct.Location = new Point(520, 76); pct.Size = new Size(56, 22); form.Controls.Add(pct);

                var bar = new ProgressBar();
                bar.Location = new Point(24, 104); bar.Size = new Size(552, 20);
                bar.Minimum = 0; bar.Maximum = 100; bar.Value = 0; bar.Style = ProgressBarStyle.Continuous;
                form.Controls.Add(bar);

                var log = new TextBox();
                log.Multiline = true; log.ReadOnly = true; log.ScrollBars = ScrollBars.Vertical;
                log.Font = new Font("Consolas", 9F);
                log.BackColor = Color.White; log.BorderStyle = BorderStyle.FixedSingle;
                log.Location = new Point(24, 136); log.Size = new Size(552, 214);
                form.Controls.Add(log);

                var btnClose = new Button();
                btnClose.Text = "关闭"; btnClose.Size = new Size(84, 32);
                btnClose.Location = new Point(492, 372); btnClose.Visible = false;
                btnClose.Click += delegate { form.DialogResult = DialogResult.Cancel; form.Close(); };
                form.Controls.Add(btnClose);

                form.Shown += delegate
                {
                    ThreadPool.QueueUserWorkItem(delegate
                    {
                        Action<int, string> report = delegate(int percent, string msg)
                        {
                            try
                            {
                                form.BeginInvoke((MethodInvoker)delegate
                                {
                                    int p = Math.Max(0, Math.Min(100, percent));
                                    bar.Style = ProgressBarStyle.Continuous;
                                    bar.Value = p; pct.Text = p + "%";
                                    status.Text = msg;
                                    log.AppendText(DateTime.Now.ToString("HH:mm:ss") + "  " + msg + "\r\n");
                                    log.SelectionStart = log.TextLength; log.ScrollToCaret();
                                });
                            }
                            catch { }
                        };
                        try
                        {
                            bool needElev = false;
                            try
                            {
                                Directory.CreateDirectory(dir);
                                string probe = Path.Combine(dir, ".mw-write-test");
                                File.WriteAllText(probe, "x"); File.Delete(probe);
                            }
                            catch (Exception pex) { needElev = true; Log("probe need elev at " + dir + ": " + pex.Message); }
                            if (needElev && !IsAdmin())
                            {
                                report(0, "需要管理员权限，请在 UAC 弹窗点「是」…");
                                try
                                {
                                    form.BeginInvoke((MethodInvoker)delegate
                                    {
                                        bar.Style = ProgressBarStyle.Marquee; pct.Text = ""; status.Text = "等待管理员授权并写入…";
                                    });
                                }
                                catch { }
                                var psi = new ProcessStartInfo(Application.ExecutablePath,
                                    "--do-install \"" + dir + "\" " + (desktop ? "1" : "0") + " " + (start ? "1" : "0"));
                                psi.UseShellExecute = true; psi.Verb = "runas";
                                int rc;
                                try
                                {
                                    using (var p = Process.Start(psi)) { p.WaitForExit(); rc = p.ExitCode; }
                                }
                                catch (System.ComponentModel.Win32Exception wex)
                                {
                                    string msg = wex.NativeErrorCode == 1223 ? "已取消：你拒绝了管理员授权，安装未进行。" : "无法请求管理员权限：" + wex.Message;
                                    lastError = msg; Log("elevate failed " + wex.NativeErrorCode + " " + wex.Message);
                                    report(0, msg);
                                    try
                                    {
                                        form.BeginInvoke((MethodInvoker)delegate
                                        {
                                            bar.Style = ProgressBarStyle.Continuous; bar.Value = 0; pct.Text = "0%";
                                            status.ForeColor = DANGER; status.Text = msg;
                                            btnClose.Visible = true; btnClose.Enabled = true;
                                        });
                                    }
                                    catch { }
                                    return;
                                }
                                if (rc != 0) throw new Exception("提权安装失败，返回码 " + rc);
                                report(100, "管理员权限安装完成");
                            }
                            else
                            {
                                DoInstall(dir, desktop, start, report);
                            }
                            ok = true;
                            form.BeginInvoke((MethodInvoker)delegate { form.DialogResult = DialogResult.OK; form.Close(); });
                        }
                        catch (Exception ex)
                        {
                            lastError = ex.Message; Log("install progress error " + ex);
                            report(0, "安装失败：" + ex.Message);
                            try
                            {
                                form.BeginInvoke((MethodInvoker)delegate
                                {
                                    bar.Style = ProgressBarStyle.Continuous; bar.Value = 0; pct.Text = "0%";
                                    status.ForeColor = DANGER; status.Text = "安装失败：" + ex.Message;
                                    btnClose.Visible = true; btnClose.Enabled = true;
                                });
                            }
                            catch { }
                        }
                    });
                };
                bool success = form.ShowDialog(owner) == DialogResult.OK && ok;
                error = lastError;
                return success;
            }
        }

        /// <summary>独立的安装完成界面：只给「打开程序」和「完成」，不再和选项页共用按钮。</summary>
        static void ShowInstallComplete(string dir, bool desktop, bool start)
        {
            using (var form = NewWindow("安装完成 - 灵感续 v" + VER, new Size(560, 370)))
            {
                var head = new Label();
                head.Text = "安装完成";
                head.Font = new Font("Microsoft YaHei UI", 18F, FontStyle.Bold);
                head.ForeColor = ACCENT; head.AutoSize = true; head.Location = new Point(24, 22);
                form.Controls.Add(head);

                var msg = new Label();
                msg.Text = "灵感续 v" + VER + " 已成功安装到：\r\n" + dir +
                    "\r\n\r\n桌面快捷方式：" + (desktop ? "已创建" : "未创建") +
                    "\r\n开始菜单快捷方式：" + (start ? "已创建" : "未创建") +
                    "\r\n\r\n安装日志：" + Path.Combine(LogDir, "setup.log");
                msg.ForeColor = MUTED; msg.AutoSize = false; msg.Location = new Point(28, 78);
                msg.Size = new Size(500, 150); form.Controls.Add(msg);

                var btnOpen = FlatButton("打开程序", 408, 300, 122, 36, true);
                btnOpen.Click += delegate
                {
                    try { Process.Start(Path.Combine(dir, "MuseWrite.exe")); form.Close(); }
                    catch (Exception ex) { MessageBox.Show(form, "启动失败：" + ex.Message, "灵感续", MessageBoxButtons.OK, MessageBoxIcon.Error); }
                };
                form.Controls.Add(btnOpen);

                var btnDone = new Button();
                btnDone.Text = "完成"; btnDone.Size = new Size(92, 36); btnDone.Location = new Point(304, 300);
                btnDone.Click += delegate { form.Close(); };
                btnDone.Font = new Font("Microsoft YaHei UI", 9F, FontStyle.Bold);
                form.Controls.Add(btnDone);
                form.AcceptButton = btnDone;
                form.CancelButton = btnDone;
                Application.Run(form);
            }
        }

        /// <summary>安装选项窗口：安装位置（三选一）+ 两个快捷方式开关 + 开始安装；成功关闭后显示独立完成窗口。</summary>
        static string ShowInstallOptions()
        {
            string userDir = Path.Combine(LocalDir, "Programs", "MuseWrite");
            string sysDir = @"C:\Program Files\MuseWrite";
            string doneDir = null;
            bool doneDesktop = true, doneStart = true;
            using (var form = NewWindow("灵感续 安装 v" + VER, new Size(580, 470)))
            {
                var head = new Label();
                head.Text = "安装 灵感续 v" + VER;
                head.Font = new Font("Microsoft YaHei UI", 14F, FontStyle.Bold);
                head.ForeColor = ACCENT;
                head.AutoSize = true;
                head.Location = new Point(22, 16);
                form.Controls.Add(head);

                var box = new GroupBox();
                box.Text = "安装位置";
                box.Location = new Point(22, 58);
                box.Size = new Size(536, 170);
                form.Controls.Add(box);

                var rbUser = new RadioButton();
                rbUser.Text = "用户目录（不需要管理员）"; rbUser.AutoSize = true; rbUser.Checked = true;
                rbUser.Location = new Point(18, 26); box.Controls.Add(rbUser);
                var lUser = new Label(); lUser.Text = userDir; lUser.ForeColor = MUTED; lUser.AutoSize = true;
                lUser.Location = new Point(40, 48); box.Controls.Add(lUser);

                var rbSys = new RadioButton();
                rbSys.Text = "系统目录（需要管理员授权 UAC）"; rbSys.AutoSize = true;
                rbSys.Location = new Point(18, 74); box.Controls.Add(rbSys);
                var lSys = new Label(); lSys.Text = sysDir; lSys.ForeColor = MUTED; lSys.AutoSize = true;
                lSys.Location = new Point(40, 96); box.Controls.Add(lSys);

                var rbCus = new RadioButton();
                rbCus.Text = "自定义目录"; rbCus.AutoSize = true;
                rbCus.Location = new Point(18, 122); box.Controls.Add(rbCus);
                var txtDir = new TextBox();
                txtDir.Location = new Point(128, 121); txtDir.Width = 300;
                txtDir.Text = Path.Combine(LocalAppDataDir, "Programs", "MuseWrite");
                box.Controls.Add(txtDir);
                var btnBrowse = new Button();
                btnBrowse.Text = "浏览…"; btnBrowse.Size = new Size(70, 24); btnBrowse.Location = new Point(436, 120);
                btnBrowse.Click += delegate
                {
                    using (var dlg = new FolderBrowserDialog())
                    {
                        dlg.Description = "选择安装目录（会在其中放 MuseWrite.exe 等文件）";
                        if (Directory.Exists(txtDir.Text)) dlg.SelectedPath = txtDir.Text;
                        if (dlg.ShowDialog() == DialogResult.OK)
                        {
                            txtDir.Text = Path.Combine(dlg.SelectedPath, "MuseWrite");
                            rbCus.Checked = true;
                        }
                    }
                };
                box.Controls.Add(btnBrowse);
                txtDir.Enter += delegate { rbCus.Checked = true; };

                var box2 = new GroupBox();
                box2.Text = "快捷方式";
                box2.Location = new Point(22, 236);
                box2.Size = new Size(536, 86);
                form.Controls.Add(box2);
                var ckDesk = new CheckBox(); ckDesk.Text = "创建桌面快捷方式"; ckDesk.AutoSize = true; ckDesk.Checked = true;
                ckDesk.Location = new Point(18, 26); box2.Controls.Add(ckDesk);
                var ckStart = new CheckBox(); ckStart.Text = "创建开始菜单快捷方式"; ckStart.AutoSize = true; ckStart.Checked = true;
                ckStart.Location = new Point(220, 26); box2.Controls.Add(ckStart);
                var lNote = new Label(); lNote.Text = "路径在 Program Files 等受限位置时会弹 UAC；用户目录不需要管理员。"; lNote.ForeColor = MUTED; lNote.AutoSize = true;
                lNote.Location = new Point(18, 56); box2.Controls.Add(lNote);

                var status = new Label();
                status.Text = "准备就绪"; status.ForeColor = MUTED;
                status.AutoSize = false; status.Size = new Size(536, 36);
                status.Location = new Point(24, 330); form.Controls.Add(status);

                var btnOk = FlatButton("开始安装", 446, 418, 112, 34, true);
                form.Controls.Add(btnOk);
                var btnBack = new Button();
                btnBack.Text = "返回"; btnBack.Size = new Size(84, 34); btnBack.Location = new Point(22, 418);
                btnBack.Click += delegate { form.Close(); };
                form.Controls.Add(btnBack);

                btnOk.Click += delegate
                {
                    string dir = rbUser.Checked ? userDir : (rbSys.Checked ? sysDir : txtDir.Text.Trim());
                    if (string.IsNullOrEmpty(dir)) { status.ForeColor = DANGER; status.Text = "请填写自定义目录"; return; }
                    try { dir = Path.GetFullPath(dir); } catch { status.ForeColor = DANGER; status.Text = "目录路径不合法"; return; }
                    bool desktop = ckDesk.Checked, start = ckStart.Checked;
                    btnOk.Enabled = false; btnBack.Enabled = false;
                    string error = null;
                    bool ok = RunInstallWithProgress(form, dir, desktop, start, out error);
                    if (ok)
                    {
                        doneDir = dir; doneDesktop = desktop; doneStart = start;
                        form.Close();
                    }
                    else
                    {
                        status.ForeColor = DANGER;
                        status.Text = "安装失败：" + (error ?? "未知错误") + "（详情见安装日志）";
                        btnOk.Enabled = true; btnBack.Enabled = true;
                    }
                };
                Application.Run(form);
            }
            if (!string.IsNullOrEmpty(doneDir))
            {
                ShowInstallComplete(doneDir, doneDesktop, doneStart);
                return "done";
            }
            return "back";
        }
#endif

        [STAThread]
        static int Main(string[] argv)
        {
            // 被提权后的子进程：只做安装，不显示界面
            if (argv.Length >= 4 && argv[0] == "--do-install")
            {
                try
                {
                    bool d = argv[2] == "1", s = argv[3] == "1";
                    DoInstall(argv[1], d, s);
                    return 0;
                }
                catch (Exception ex)
                {
                    Log("do-install failed: " + ex);
                    return 1;
                }
            }
            if (argv.Length >= 1 && argv[0] == "--uninstall") return UninstallSelf();

#if UNIFIED
            foreach (var a in argv)
            {
                if (a == "--portable" || a == "/portable") return RunPortable(argv);
            }
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            while (true)
            {
                string mode = AskMode();
                if (mode == "install")
                {
                    if (ShowInstallOptions() == "back") continue;
                    return 0;
                }
                if (mode == "portable") return RunPortable(argv);
                return 0;
            }
#else
            return RunPortable(argv);
#endif
        }
    }
}
