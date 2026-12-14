# -*- coding: utf-8 -*-
"""灵感续 安装向导（自建 bootstrapper，替代 IExpress）

行为：
  1) 把内嵌的 MuseWrite-x.y.z.msi 解到 %TEMP%\\MuseWriteSetup\\
  2) 用 ShellExecuteExW("runas") 拉起 msiexec /i ... /qb（会弹 UAC）
  3) 等安装结束，按返回码和文件落地情况给出「安装完成 / 已取消 / 失败」
全程日志写到 %TEMP%\\musewrite-setup.log，出问题可直接发日志。
"""
import ctypes
import os
import shutil
import sys
import tempfile
import threading
import time
import tkinter as tk
from tkinter import ttk

APP_NAME = "灵感续"
VERSION = "1.0.41"
MSI_NAME = "MuseWrite-1.0.41.msi"
TARGET_DIR = r"C:\Program Files\MuseWrite"
APP_EXE = os.path.join(TARGET_DIR, "MuseWrite.exe")
LOG_PATH = os.path.join(tempfile.gettempdir(), "musewrite-setup.log")

ACCENT = "#2F6F5B"
MUTED = "#6b7280"


def log(msg):
    try:
        line = time.strftime("%Y-%m-%dT%H:%M:%S") + "  " + str(msg)
        with open(LOG_PATH, "a", encoding="utf-8") as f:
            f.write(line + "\n")
    except Exception:
        pass


def resource(name):
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, name)


class SHELLEXECUTEINFOW(ctypes.Structure):
    _fields_ = [
        ("cbSize", ctypes.c_ulong),
        ("fMask", ctypes.c_ulong),
        ("hwnd", ctypes.c_void_p),
        ("lpVerb", ctypes.c_wchar_p),
        ("lpFile", ctypes.c_wchar_p),
        ("lpParameters", ctypes.c_wchar_p),
        ("lpDirectory", ctypes.c_wchar_p),
        ("nShow", ctypes.c_int),
        ("hInstApp", ctypes.c_void_p),
        ("lpIDList", ctypes.c_void_p),
        ("lpClass", ctypes.c_wchar_p),
        ("hkeyClass", ctypes.c_void_p),
        ("dwHotKey", ctypes.c_ulong),
        ("hIcon", ctypes.c_void_p),
        ("hProcess", ctypes.c_void_p),
    ]


SEE_MASK_NOCLOSEPROCESS = 0x00000040
SEE_MASK_NOASYNC = 0x00000100


def run_elevated(file, params, cwd=None):
    """以管理员身份启动并等待结束；返回 (exit_code, error_code)。"""
    sei = SHELLEXECUTEINFOW()
    sei.cbSize = ctypes.sizeof(sei)
    sei.fMask = SEE_MASK_NOCLOSEPROCESS | SEE_MASK_NOASYNC
    sei.lpVerb = "runas"
    sei.lpFile = file
    sei.lpParameters = params
    sei.lpDirectory = cwd or ""
    sei.nShow = 1
    ok = ctypes.windll.shell32.ShellExecuteExW(ctypes.byref(sei))
    if not ok:
        return None, ctypes.get_last_error()
    kernel32 = ctypes.windll.kernel32
    kernel32.WaitForSingleObject(sei.hProcess, 0xFFFFFFFF)
    code = ctypes.c_ulong(0)
    kernel32.GetExitCodeProcess(sei.hProcess, ctypes.byref(code))
    kernel32.CloseHandle(sei.hProcess)
    return code.value, 0


class App:
    def __init__(self, root):
        self.root = root
        root.title(APP_NAME + " 安装向导 v" + VERSION)
        root.geometry("480x300")
        root.resizable(False, False)
        root.configure(bg="#f3f4f6")
        try:
            ico = resource("musewrite.ico")
            if os.path.exists(ico):
                root.iconbitmap(ico)
        except Exception:
            pass

        head = tk.Label(root, text=APP_NAME + "  v" + VERSION, font=("Microsoft YaHei UI", 15, "bold"),
                        bg="#f3f4f6", fg=ACCENT)
        head.pack(anchor="w", padx=18, pady=(16, 2))
        sub = tk.Label(root, text="热键驱动的续写悬浮面板：Ctrl+Alt+Space 生成，Ctrl+Alt+S 设置",
                       font=("Microsoft YaHei UI", 9), bg="#f3f4f6", fg=MUTED)
        sub.pack(anchor="w", padx=18)

        box = tk.LabelFrame(root, text="安装信息", bg="#f3f4f6", fg="#374151",
                            font=("Microsoft YaHei UI", 9))
        box.pack(fill="both", expand=True, padx=18, pady=12)
        for text in (
            "安装位置：" + TARGET_DIR,
            "会创建开始菜单与桌面快捷方式，可直接卸载（控制面板 → 程序和功能）",
            "安装过程需要管理员权限，会弹出系统授权窗口，请点「是」",
        ):
            tk.Label(box, text=text, bg="#f3f4f6", fg="#374151", anchor="w",
                     justify="left", wraplength=420,
                     font=("Microsoft YaHei UI", 9)).pack(fill="x", padx=10, pady=3)

        self.status = tk.Label(root, text="准备就绪", bg="#f3f4f6", fg=MUTED,
                               font=("Microsoft YaHei UI", 9), anchor="w")
        self.status.pack(fill="x", padx=18)

        bar = tk.Frame(root, bg="#f3f4f6")
        bar.pack(fill="x", padx=18, pady=12)
        self.install_btn = tk.Button(bar, text="开始安装", command=self.start_install,
                                     bg=ACCENT, fg="white", relief="flat", width=12,
                                     font=("Microsoft YaHei UI", 10, "bold"), cursor="hand2")
        self.install_btn.pack(side="right")
        tk.Button(bar, text="退出", command=root.destroy, width=8,
                  font=("Microsoft YaHei UI", 9)).pack(side="right", padx=(0, 8))
        self.launch_btn = tk.Button(bar, text="打开程序", command=self.launch_app, width=10,
                                    font=("Microsoft YaHei UI", 9), state="disabled")
        self.launch_btn.pack(side="left")

        log("setup start version=" + VERSION)

    def set_status(self, text, color=MUTED):
        try:
            self.status.configure(text=text, fg=color)
        except Exception:
            pass

    def start_install(self):
        self.install_btn.configure(state="disabled")
        threading.Thread(target=self._install, daemon=True).start()

    def _install(self):
        try:
            msi_src = resource(MSI_NAME)
            if not os.path.exists(msi_src):
                self.set_status("安装包缺失：" + MSI_NAME, "#b91c1c")
                log("missing msi " + msi_src)
                return
            work = os.path.join(tempfile.gettempdir(), "MuseWriteSetup")
            os.makedirs(work, exist_ok=True)
            msi = os.path.join(work, MSI_NAME)
            shutil.copyfile(msi_src, msi)
            log("msi copied to " + msi)
            self.set_status("正在请求管理员权限…")
            code, err = run_elevated("msiexec.exe", '/i "%s" /qb' % msi, work)
            log("msiexec exit=%s err=%s" % (code, err))
            if code is None:
                if err == 1223:      # 用户点了「否」
                    self.set_status("已取消（你拒绝了管理员授权）", "#b45309")
                else:
                    self.set_status("启动安装失败，错误码 %s（见 %s）" % (err, LOG_PATH), "#b91c1c")
                self.install_btn.configure(state="normal")
                return
            if code == 0 and os.path.exists(APP_EXE):
                self.set_status("安装完成：" + APP_EXE, ACCENT)
                self.launch_btn.configure(state="normal")
                log("install ok")
            elif code == 1602:
                self.set_status("已取消安装", "#b45309")
                self.install_btn.configure(state="normal")
            elif code == 3010:
                self.set_status("安装完成，需要重启系统", ACCENT)
                self.launch_btn.configure(state="normal")
            else:
                self.set_status("安装失败，msiexec 返回 %s（日志：%s）" % (code, LOG_PATH), "#b91c1c")
                self.install_btn.configure(state="normal")
        except Exception as exc:
            log("exception " + repr(exc))
            self.set_status("安装异常：%s" % exc, "#b91c1c")
            try:
                self.install_btn.configure(state="normal")
            except Exception:
                pass

    def launch_app(self):
        try:
            os.startfile(APP_EXE)
        except Exception as exc:
            self.set_status("启动失败：%s" % exc, "#b91c1c")


def main():
    root = tk.Tk()
    App(root)
    root.mainloop()


if __name__ == "__main__":
    main()
