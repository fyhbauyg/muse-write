// 灵感续 PC 统一入口（仿 RustDesk 的双形态单文件）：
//   不带参数          → 直接当绿色版运行：把内嵌的 onedir 运行时解到 %LOCALAPPDATA%\MuseWrite\runtime\<版本> 并启动（不碰 %TEMP%）
//   --install / /install → 弹出安装向导（仅带 MSI 资源的"统一版"支持）
//   /quiet 或 /qn     → 静默安装
// 用 WITH_MSI 条件编译：装进 MSI 的那份只带运行时（防资源循环），分发的单文件带运行时 + MSI。
using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Threading;
using System.Windows.Forms;

namespace MuseWriteLauncher
{
    static class Program
    {
        const string VER = "1.0.45";
        const string PAYLOAD = "payload.zip";
        const string MSI_RES = "MuseWrite.msi";
        const string MSI_NAME = "MuseWrite-1.0.45.msi";
        const string APP_EXE = @"C:\Program Files\MuseWrite\MuseWrite.exe";

        static string LocalDir
        {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MuseWrite"); }
        }

        static void Log(string msg)
        {
            try
            {
                string d = Path.Combine(LocalDir, "setup");
                Directory.CreateDirectory(d);
                File.AppendAllText(Path.Combine(d, "setup.log"), DateTime.Now.ToString("yyyy-MM-ddTHH:mm:ss") + "  " + msg + "\r\n");
            }
            catch { }
        }

        // ---------------- 绿色版运行 ----------------
        static int RunPortable(string[] args)
        {
            try
            {
                string runtime = Path.Combine(LocalDir, "runtime", VER);
                string exe = Path.Combine(runtime, "MuseWrite.exe");
                if (!File.Exists(exe) || !Directory.Exists(Path.Combine(runtime, "_internal")))
                {
                    string tmp = runtime + ".tmp-" + Process.GetCurrentProcess().Id;
                    if (Directory.Exists(tmp)) Directory.Delete(tmp, true);
                    Directory.CreateDirectory(tmp);
                    using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream(PAYLOAD))
                    {
                        if (s == null) throw new Exception("缺少运行时资源");
                        using (var zip = new ZipArchive(s, ZipArchiveMode.Read))
                        {
                            foreach (var e in zip.Entries)
                            {
                                string rel = e.FullName.Replace('/', Path.DirectorySeparatorChar);
                                string dest = Path.Combine(tmp, rel);
                                if (rel.EndsWith(Path.DirectorySeparatorChar.ToString())) { Directory.CreateDirectory(dest); continue; }
                                Directory.CreateDirectory(Path.GetDirectoryName(dest));
                                using (var input = e.Open())
                                using (var output = File.Create(dest))
                                    input.CopyTo(output);
                            }
                        }
                    }
                    if (Directory.Exists(runtime)) Directory.Delete(runtime, true);
                    Directory.Move(tmp, runtime);
                }
                var psi = new ProcessStartInfo(exe);
                psi.WorkingDirectory = runtime;
                psi.UseShellExecute = false;
                var sb = new System.Text.StringBuilder();
                foreach (var a in args) { if (sb.Length > 0) sb.Append(' '); sb.Append(a); }
                psi.Arguments = sb.ToString();
                Process.Start(psi);
                return 0;
            }
            catch (Exception ex)
            {
                Log("portable error: " + ex);
                MessageBox.Show("启动失败：" + ex.Message + "\n\n日志：" + Path.Combine(LocalDir, "setup", "setup.log"), "灵感续",
                    MessageBoxButtons.OK, MessageBoxIcon.Error);
                return 1;
            }
        }

#if WITH_MSI
        // ---------------- 安装 ----------------
        static string ExtractMsi()
        {
            Exception last = null;
            string[] roots = new string[]
            {
                Path.Combine(LocalDir, "setup"),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "MuseWrite", "setup"),
                Path.Combine(Path.GetTempPath(), "MuseWriteSetup"),
            };
            foreach (var root in roots)
            {
                try
                {
                    string dir = Path.Combine(root, DateTime.Now.ToString("yyyyMMdd-HHmmss") + "-" + Process.GetCurrentProcess().Id);
                    Directory.CreateDirectory(dir);
                    string msi = Path.Combine(dir, MSI_NAME);
                    Log("extract msi -> " + msi);
                    using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream(MSI_RES))
                    {
                        if (s == null) throw new Exception("安装包内缺少 " + MSI_NAME);
                        using (var f = File.Create(msi)) s.CopyTo(f);
                    }
                    return msi;
                }
                catch (Exception ex)
                {
                    last = ex;
                    Log("extract failed at " + root + " : " + ex.GetType().Name + " " + ex.Message);
                }
            }
            throw last ?? new Exception("无法写出安装包");
        }

        static int RunMsi(string msi, string uiArgs)
        {
            var psi = new ProcessStartInfo("msiexec.exe", "/i \"" + msi + "\" " + uiArgs);
            psi.UseShellExecute = true;
            psi.Verb = "runas";
            try
            {
                using (var p = Process.Start(psi))
                {
                    p.WaitForExit();
                    return p.ExitCode;
                }
            }
            catch (System.ComponentModel.Win32Exception ex)
            {
                Log("elevate failed: " + ex.NativeErrorCode + " " + ex.Message);
                return ex.NativeErrorCode == 1223 ? 1223 : ex.NativeErrorCode;
            }
        }

        static int RunInstallerGui()
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);

            Color accent = Color.FromArgb(0x2F, 0x6F, 0x5B);
            var form = new Form();
            form.Text = "灵感续 安装向导 v" + VER;
            form.ClientSize = new Size(560, 320);
            form.FormBorderStyle = FormBorderStyle.FixedDialog;
            form.MaximizeBox = false;
            form.StartPosition = FormStartPosition.CenterScreen;
            form.BackColor = Color.FromArgb(0xF3, 0xF4, 0xF6);
            form.Font = new Font("Microsoft YaHei UI", 9F);
            try { form.Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

            var head = new Label();
            head.Text = "灵感续  v" + VER;
            head.Font = new Font("Microsoft YaHei UI", 16F, FontStyle.Bold);
            head.ForeColor = accent;
            head.AutoSize = true;
            head.Location = new Point(22, 18);
            form.Controls.Add(head);

            var sub = new Label();
            sub.Text = "这个 exe 双击是绿色版；带 --install 参数就是安装程序";
            sub.ForeColor = Color.FromArgb(0x6B, 0x72, 0x80);
            sub.AutoSize = true;
            sub.Location = new Point(24, 56);
            form.Controls.Add(sub);

            var box = new GroupBox();
            box.Text = "安装信息";
            box.Location = new Point(20, 88);
            box.Size = new Size(520, 128);
            form.Controls.Add(box);

            var info = new Label();
            info.Text = "安装位置：C:\\Program Files\\MuseWrite\r\n会创建开始菜单与桌面快捷方式，可在「程序和功能」里卸载\r\n安装需要管理员权限，稍后会弹出系统授权窗口，请点「是」";
            info.AutoSize = false;
            info.Location = new Point(14, 24);
            info.Size = new Size(492, 92);
            box.Controls.Add(info);

            var status = new Label();
            status.Text = "准备就绪";
            status.ForeColor = Color.FromArgb(0x6B, 0x72, 0x80);
            status.AutoSize = false;
            status.Location = new Point(24, 224);
            status.Size = new Size(512, 40);
            form.Controls.Add(status);

            var btnInstall = new Button();
            btnInstall.Text = "开始安装";
            btnInstall.Size = new Size(112, 34);
            btnInstall.Location = new Point(424, 270);
            btnInstall.BackColor = accent;
            btnInstall.ForeColor = Color.White;
            btnInstall.FlatStyle = FlatStyle.Flat;
            btnInstall.FlatAppearance.BorderSize = 0;
            form.Controls.Add(btnInstall);

            var btnExit = new Button();
            btnExit.Text = "退出";
            btnExit.Size = new Size(84, 34);
            btnExit.Location = new Point(332, 270);
            btnExit.Click += delegate { form.Close(); };
            form.Controls.Add(btnExit);

            var btnOpen = new Button();
            btnOpen.Text = "打开程序";
            btnOpen.Size = new Size(100, 34);
            btnOpen.Location = new Point(22, 270);
            btnOpen.Enabled = false;
            btnOpen.Click += delegate
            {
                try { Process.Start(APP_EXE); } catch (Exception ex) { MessageBox.Show("启动失败：" + ex.Message); }
            };
            form.Controls.Add(btnOpen);

            btnInstall.Click += delegate
            {
                btnInstall.Enabled = false;
                status.ForeColor = Color.FromArgb(0x6B, 0x72, 0x80);
                status.Text = "正在准备安装包…";
                ThreadPool.QueueUserWorkItem(delegate
                {
                    try
                    {
                        Log("gui install start v" + VER);
                        string msi = ExtractMsi();
                        form.Invoke((MethodInvoker)delegate { status.Text = "等待管理员授权（系统弹窗点「是」）…"; });
                        int rc = RunMsi(msi, "/qb");
                        Log("gui install exit=" + rc);
                        bool ok = (rc == 0 || rc == 3010) && File.Exists(APP_EXE);
                        form.Invoke((MethodInvoker)delegate
                        {
                            if (ok)
                            {
                                status.ForeColor = accent;
                                status.Text = "安装完成：" + APP_EXE + (rc == 3010 ? "（需重启系统）" : "");
                                btnOpen.Enabled = true;
                            }
                            else if (rc == 1223 || rc == 1602)
                            {
                                status.ForeColor = Color.FromArgb(0xB4, 0x53, 0x09);
                                status.Text = "已取消：你拒绝了管理员授权";
                                btnInstall.Enabled = true;
                            }
                            else
                            {
                                status.ForeColor = Color.FromArgb(0xB9, 0x1C, 0x1C);
                                status.Text = "安装失败，msiexec 返回 " + rc + "（日志：" + Path.Combine(LocalDir, "setup", "setup.log") + "）";
                                btnInstall.Enabled = true;
                            }
                        });
                    }
                    catch (Exception ex)
                    {
                        Log("gui error " + ex);
                        form.Invoke((MethodInvoker)delegate
                        {
                            status.ForeColor = Color.FromArgb(0xB9, 0x1C, 0x1C);
                            status.Text = "安装异常：" + ex.GetType().Name + "：" + ex.Message;
                            btnInstall.Enabled = true;
                        });
                    }
                });
            };

            Application.Run(form);
            return 0;
        }
#endif

        [STAThread]
        static int Main(string[] argv)
        {
            bool wantInstall = false, quiet = false;
            string quietUi = "/qn";
            foreach (var a in argv)
            {
                string x = a.ToLowerInvariant();
                if (x == "--install" || x == "/install" || x == "-install" || x == "/i") wantInstall = true;
                if (x == "/quiet" || x == "/qn" || x == "/s" || x == "--quiet") { quiet = true; wantInstall = true; }
                if (x == "/qb") { quietUi = "/qb"; }
            }
#if WITH_MSI
            if (wantInstall)
            {
                if (quiet)
                {
                    try
                    {
                        Log("quiet install start v" + VER);
                        string msi = ExtractMsi();
                        int rc = RunMsi(msi, quietUi);
                        Log("quiet install exit=" + rc);
                        return rc;
                    }
                    catch (Exception ex)
                    {
                        Log("quiet error " + ex);
                        return 1;
                    }
                }
                return RunInstallerGui();
            }
#else
            if (wantInstall)
            {
                MessageBox.Show("这是已安装版本，不需要再次安装。", "灵感续", MessageBoxButtons.OK, MessageBoxIcon.Information);
                return 0;
            }
#endif
            return RunPortable(argv);
        }
    }
}
