using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Reflection;
using System.Threading;
using System.Windows.Forms;

namespace MuseWriteSetup
{
    static class Program
    {
        const string VER = "1.0.44";
        const string MSI_NAME = "MuseWrite-1.0.44.msi";
        const string RES_NAME = "MuseWrite.msi";
        const string APP_EXE = @"C:\Program Files\MuseWrite\MuseWrite.exe";

        static string WorkDir
        {
            get
            {
                return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MuseWrite", "setup");
            }
        }

        static void Log(string msg)
        {
            try
            {
                Directory.CreateDirectory(WorkDir);
                File.AppendAllText(Path.Combine(WorkDir, "setup.log"),
                    DateTime.Now.ToString("yyyy-MM-ddTHH:mm:ss") + "  " + msg + "\r\n");
            }
            catch { }
        }

        static string ExtractMsi()
        {
            Directory.CreateDirectory(WorkDir);
            string msi = Path.Combine(WorkDir, MSI_NAME);
            var asm = Assembly.GetExecutingAssembly();
            using (var s = asm.GetManifestResourceStream(RES_NAME))
            {
                if (s == null) throw new Exception("安装包内缺少 " + MSI_NAME);
                // 每次都重写：同名版本可能长度相同但内容不同，不能只比长度
                using (var f = File.Create(msi)) s.CopyTo(f);
            }
            return msi;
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
                Log("elevate cancelled or failed: " + ex.NativeErrorCode + " " + ex.Message);
                return ex.NativeErrorCode == 1223 ? 1223 : ex.NativeErrorCode;
            }
        }

        [STAThread]
        static int Main(string[] argv)
        {
            bool quiet = false;
            string quietUi = "/qn";
            foreach (var a in argv)
            {
                if (a.Equals("/quiet", StringComparison.OrdinalIgnoreCase) || a.Equals("/qn", StringComparison.OrdinalIgnoreCase)) quiet = true;
                if (a.Equals("/qb", StringComparison.OrdinalIgnoreCase)) quietUi = "/qb";
            }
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

            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);

            Color accent = Color.FromArgb(0x2F, 0x6F, 0x5B);
            var form = new Form();
            form.Text = "灵感续 安装向导 v" + VER;
            form.ClientSize = new Size(500, 300);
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
            sub.Text = "热键驱动的续写悬浮面板：Ctrl+Alt+Space 生成，Ctrl+Alt+S 设置";
            sub.ForeColor = Color.FromArgb(0x6B, 0x72, 0x80);
            sub.AutoSize = true;
            sub.Location = new Point(24, 56);
            form.Controls.Add(sub);

            var box = new GroupBox();
            box.Text = "安装信息";
            box.Location = new Point(20, 90);
            box.Size = new Size(460, 116);
            form.Controls.Add(box);

            var info = new Label();
            info.Text = "安装位置：C:\\Program Files\\MuseWrite\r\n会创建开始菜单与桌面快捷方式，可在「程序和功能」里卸载\r\n安装需要管理员权限，稍后会弹出系统授权窗口，请点「是」";
            info.AutoSize = false;
            info.Location = new Point(14, 24);
            info.Size = new Size(432, 80);
            box.Controls.Add(info);

            var status = new Label();
            status.Text = "准备就绪";
            status.ForeColor = Color.FromArgb(0x6B, 0x72, 0x80);
            status.AutoSize = true;
            status.Location = new Point(24, 216);
            form.Controls.Add(status);

            var btnInstall = new Button();
            btnInstall.Text = "开始安装";
            btnInstall.Size = new Size(112, 34);
            btnInstall.Location = new Point(364, 250);
            btnInstall.BackColor = accent;
            btnInstall.ForeColor = Color.White;
            btnInstall.FlatStyle = FlatStyle.Flat;
            btnInstall.FlatAppearance.BorderSize = 0;
            form.Controls.Add(btnInstall);

            var btnExit = new Button();
            btnExit.Text = "退出";
            btnExit.Size = new Size(84, 34);
            btnExit.Location = new Point(272, 250);
            btnExit.Click += delegate { form.Close(); };
            form.Controls.Add(btnExit);

            var btnOpen = new Button();
            btnOpen.Text = "打开程序";
            btnOpen.Size = new Size(100, 34);
            btnOpen.Location = new Point(22, 250);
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
                                status.Text = "安装失败，msiexec 返回 " + rc + "（日志：" + Path.Combine(WorkDir, "setup.log") + "）";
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
                            status.Text = "安装异常：" + ex.Message;
                            btnInstall.Enabled = true;
                        });
                    }
                });
            };

            Application.Run(form);
            return 0;
        }
    }
}
