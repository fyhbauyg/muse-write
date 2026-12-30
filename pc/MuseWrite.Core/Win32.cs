using System.Runtime.InteropServices;
using System.Text;

namespace MuseWrite.Core;

/// <summary>Win32 P/Invoke：剪贴板、取选区、回填、悬浮窗样式、热键等（对应 muse_write.py Win32 段）。</summary>
public static class Win32
{
    public const int VkControl = 0x11;
    public const int VkC = 0x43;
    public const int VkV = 0x56;
    public const int VkA = 0x41;
    public const int VkRight = 0x27;
    public const int CfUnicodeText = 13;
    public const uint GmemMoveable = 0x0002;
    public const uint InputKeyboard = 1;
    public const uint KeyeventfKeyup = 0x0002;
    public const uint WmHotkey = 0x0312;
    public const uint WmQuit = 0x0012;
    public const uint WmCopy = 0x0301;
    public const uint WmGetText = 0x000D;
    public const uint WmGetTextLength = 0x000E;
    public const uint SmtoAbortIfHung = 0x0002;
    public const int GwlExstyle = -20;
    public const int WsExNoactivate = 0x08000000;
    public const int WsExToolwindow = 0x00000080;
    public const int WsExTopmost = 0x00000008;
    public const int WsExAppwindow = 0x00040000;
    public static readonly IntPtr HwndTopmost = new(-1);
    public const uint SwpNosize = 0x0001;
    public const uint SwpNomove = 0x0002;
    public const uint SwpNoactivate = 0x0010;
    public const uint SwpShowwindow = 0x0040;
    public const uint SwpFramechanged = 0x0020;
    public const uint SwpHideWindow = 0x0080;
    public const uint GaRoot = 2;
    public const int SwRestore = 9;
    public const uint SpiGetWorkarea = 0x0030;

    [StructLayout(LayoutKind.Sequential)]
    public struct POINT { public int X; public int Y; }

    [StructLayout(LayoutKind.Sequential)]
    public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }

    [StructLayout(LayoutKind.Sequential)]
    public struct GUITHREADINFO
    {
        public uint cbSize;
        public uint flags;
        public IntPtr hwndActive;
        public IntPtr hwndFocus;
        public IntPtr hwndCapture;
        public IntPtr hwndMenuOwner;
        public IntPtr hwndMoveSize;
        public IntPtr hwndCaret;
        public RECT rcCaret;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct MOUSEINPUT
    {
        public int dx;
        public int dy;
        public uint mouseData;
        public uint dwFlags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct KEYBDINPUT
    {
        public ushort wVk;
        public ushort wScan;
        public uint dwFlags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct HARDWAREINPUT
    {
        public uint uMsg;
        public ushort wParamL;
        public ushort wParamH;
    }

    [StructLayout(LayoutKind.Explicit)]
    public struct INPUTUNION
    {
        [FieldOffset(0)] public MOUSEINPUT mi;
        [FieldOffset(0)] public KEYBDINPUT ki;
        [FieldOffset(0)] public HARDWAREINPUT hi;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct INPUT
    {
        public uint type;
        public INPUTUNION u;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct MSG
    {
        public IntPtr hwnd;
        public uint message;
        public IntPtr wParam;
        public IntPtr lParam;
        public uint time;
        public POINT pt;
    }

    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool BringWindowToTop(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")] public static extern bool IsWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);
    [DllImport("user32.dll")] public static extern bool AttachThreadInput(uint idAttach, uint idAttachTo, bool fAttach);
    [DllImport("user32.dll")] public static extern bool GetCursorPos(out POINT lpPoint);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern bool SystemParametersInfoW(uint uiAction, uint uiParam, out RECT pvParam, uint fWinIni);
    [DllImport("user32.dll")] public static extern IntPtr GetAncestor(IntPtr hwnd, uint gaFlags);
    [DllImport("user32.dll")] public static extern int GetWindowLongW(IntPtr hWnd, int nIndex);
    [DllImport("user32.dll")] public static extern int SetWindowLongW(IntPtr hWnd, int nIndex, int dwNewLong);
    [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetClassNameW(IntPtr hWnd, StringBuilder lpClassName, int nMaxCount);
    [DllImport("user32.dll", SetLastError = true)] public static extern bool OpenClipboard(IntPtr hWndNewOwner);
    [DllImport("user32.dll")] public static extern bool CloseClipboard();
    [DllImport("user32.dll")] public static extern bool EmptyClipboard();
    [DllImport("user32.dll")] public static extern IntPtr GetClipboardData(uint uFormat);
    [DllImport("user32.dll")] public static extern IntPtr SetClipboardData(uint uFormat, IntPtr hMem);
    [DllImport("user32.dll")] public static extern uint GetClipboardSequenceNumber();
    [DllImport("user32.dll")] public static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);
    [DllImport("user32.dll", SetLastError = true)] public static extern bool RegisterHotKey(IntPtr hWnd, int id, uint fsModifiers, uint vk);
    [DllImport("user32.dll", SetLastError = true)] public static extern bool UnregisterHotKey(IntPtr hWnd, int id);
    [DllImport("user32.dll")] public static extern bool GetGUIThreadInfo(uint idThread, ref GUITHREADINFO lpgui);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    public static extern IntPtr SendMessageTimeoutW(IntPtr hWnd, uint Msg, IntPtr wParam, IntPtr lParam, uint fuFlags, uint uTimeout, out IntPtr lpdwResult);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetWindowTextLengthW(IntPtr hWnd);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetWindowTextW(IntPtr hWnd, StringBuilder lpString, int nMaxCount);
    [DllImport("user32.dll")] public static extern bool PostMessageW(IntPtr hWnd, uint Msg, IntPtr wParam, IntPtr lParam);
    [DllImport("user32.dll", SetLastError = true)] public static extern IntPtr FindWindowW(string? lpClassName, string? lpWindowName);
    [DllImport("user32.dll")] public static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);
    [DllImport("kernel32.dll")] public static extern uint GetCurrentThreadId();
    [DllImport("kernel32.dll")] public static extern IntPtr GlobalAlloc(uint uFlags, UIntPtr dwBytes);
    [DllImport("kernel32.dll")] public static extern IntPtr GlobalLock(IntPtr hMem);
    [DllImport("kernel32.dll")] public static extern bool GlobalUnlock(IntPtr hMem);
    [DllImport("kernel32.dll")] public static extern IntPtr GlobalFree(IntPtr hMem);

    public static bool IsWindows => OperatingSystem.IsWindows();

    public static string ClipboardGetText()
    {
        for (int i = 0; i < 3; i++)
        {
            if (OpenClipboard(IntPtr.Zero))
            {
                try
                {
                    var handle = GetClipboardData(CfUnicodeText);
                    if (handle == IntPtr.Zero) return "";
                    var ptr = GlobalLock(handle);
                    if (ptr == IntPtr.Zero) return "";
                    try { return Marshal.PtrToStringUni(ptr) ?? ""; }
                    finally { GlobalUnlock(handle); }
                }
                finally { CloseClipboard(); }
            }
            Thread.Sleep(50);
        }
        return "";
    }

    public static bool ClipboardSetText(string text, int retries = 3)
    {
        var data = Encoding.Unicode.GetBytes((text ?? "") + "\0");
        for (int attempt = 0; attempt < Math.Max(1, retries); attempt++)
        {
            if (!OpenClipboard(IntPtr.Zero))
            {
                Thread.Sleep(50);
                continue;
            }
            try
            {
                if (!EmptyClipboard())
                {
                    Thread.Sleep(50);
                    continue;
                }
                var handle = GlobalAlloc(GmemMoveable, (UIntPtr)data.Length);
                if (handle == IntPtr.Zero)
                {
                    Thread.Sleep(50);
                    continue;
                }
                var ptr = GlobalLock(handle);
                if (ptr == IntPtr.Zero)
                {
                    GlobalFree(handle);
                    Thread.Sleep(50);
                    continue;
                }
                Marshal.Copy(data, 0, ptr, data.Length);
                GlobalUnlock(handle);
                if (SetClipboardData(CfUnicodeText, handle) == IntPtr.Zero)
                {
                    GlobalFree(handle);
                    Thread.Sleep(50);
                    continue;
                }
                return true;
            }
            finally { CloseClipboard(); }
        }
        return false;
    }

    public static uint ClipboardSequenceNumber()
    {
        try { return GetClipboardSequenceNumber(); } catch { return 0; }
    }

    private static INPUT KeyInput(int vk, bool up)
    {
        var item = new INPUT { type = InputKeyboard };
        item.u.ki.wVk = (ushort)vk;
        item.u.ki.wScan = 0;
        item.u.ki.dwFlags = up ? KeyeventfKeyup : 0;
        item.u.ki.time = 0;
        item.u.ki.dwExtraInfo = IntPtr.Zero;
        return item;
    }

    public static bool PressCombo(int[] modifiers, int vk)
    {
        if (!IsWindows) return false;
        var items = new List<INPUT>();
        foreach (var m in modifiers) items.Add(KeyInput(m, false));
        items.Add(KeyInput(vk, false));
        items.Add(KeyInput(vk, true));
        for (int i = modifiers.Length - 1; i >= 0; i--) items.Add(KeyInput(modifiers[i], true));
        var arr = items.ToArray();
        var sent = SendInput((uint)arr.Length, arr, Marshal.SizeOf<INPUT>());
        return sent == arr.Length;
    }

    public static bool SendCtrl(int vk) => PressCombo(new[] { VkControl }, vk);

    public static GUITHREADINFO? GetGuiThreadInfo()
    {
        if (!IsWindows) return null;
        var fg = GetForegroundWindow();
        if (fg == IntPtr.Zero) return null;
        var tid = GetWindowThreadProcessId(fg, out _);
        if (tid == 0) return null;
        var info = new GUITHREADINFO { cbSize = (uint)Marshal.SizeOf<GUITHREADINFO>() };
        return GetGUIThreadInfo(tid, ref info) ? info : null;
    }

    public static IntPtr FocusedEditHwnd()
    {
        var info = GetGuiThreadInfo();
        return info is { hwndFocus: var h } && h != IntPtr.Zero ? h : IntPtr.Zero;
    }

    private static (bool ok, IntPtr result) SendMessageTimeout(IntPtr hwnd, uint message, IntPtr wparam, IntPtr lparam, uint timeoutMs = 300)
    {
        if (!IsWindows || hwnd == IntPtr.Zero) return (false, IntPtr.Zero);
        var ok = SendMessageTimeoutW(hwnd, message, wparam, lparam, SmtoAbortIfHung, timeoutMs, out var result);
        return (ok != IntPtr.Zero, result);
    }

    public static string ReadFocusedEditText(int maxChars = 8000)
    {
        var hwnd = FocusedEditHwnd();
        if (hwnd == IntPtr.Zero) return "";
        var (ok, length) = SendMessageTimeout(hwnd, WmGetTextLength, IntPtr.Zero, IntPtr.Zero);
        if (!ok || length.ToInt64() <= 0) return "";
        var capacity = (int)Math.Min(length.ToInt64(), (long)maxChars * 2) + 2;
        var buffer = Marshal.AllocHGlobal(capacity * 2);
        try
        {
            var (ok2, got) = SendMessageTimeout(hwnd, WmGetText, (IntPtr)capacity, buffer);
            if (!ok2 || got.ToInt64() <= 0) return "";
            var s = Marshal.PtrToStringUni(buffer, (int)Math.Min(got.ToInt64(), capacity)) ?? "";
            return s.Length > maxChars ? s[..maxChars] : s;
        }
        finally { Marshal.FreeHGlobal(buffer); }
    }

    public static bool WindowAlive(IntPtr hwnd) => IsWindows && hwnd != IntPtr.Zero && IsWindow(hwnd);

    public static bool ActivateWindow(IntPtr hwnd)
    {
        if (!IsWindows || hwnd == IntPtr.Zero || !IsWindow(hwnd)) return false;
        if (IsIconic(hwnd)) ShowWindow(hwnd, SwRestore);
        if (GetForegroundWindow() == hwnd) return true;
        if (SetForegroundWindow(hwnd)) return true;
        try
        {
            var targetTid = GetWindowThreadProcessId(hwnd, out _);
            var fg = GetForegroundWindow();
            var fgTid = fg != IntPtr.Zero ? GetWindowThreadProcessId(fg, out _) : 0;
            var curTid = GetCurrentThreadId();
            var attached = false;
            if (fgTid != 0 && fgTid != targetTid) attached = AttachThreadInput(curTid, fgTid, true);
            BringWindowToTop(hwnd);
            var ok = SetForegroundWindow(hwnd);
            if (attached) AttachThreadInput(curTid, fgTid, false);
            return ok;
        }
        catch { return false; }
    }

    public static (string text, IntPtr hwnd) CaptureSelection(MwLogger? log = null, int timeoutMs = 900)
    {
        if (!IsWindows) return ("", IntPtr.Zero);
        var hwnd = GetForegroundWindow();
        var before = ClipboardGetText();
        var beforeSeq = ClipboardSequenceNumber();
        SendCtrl(VkC);
        var text = "";
        var deadline = Environment.TickCount64 + Math.Max(150, timeoutMs);
        while (Environment.TickCount64 < deadline)
        {
            Thread.Sleep(40);
            var current = ClipboardGetText();
            if (!string.IsNullOrEmpty(current) && ClipboardSequenceNumber() != beforeSeq)
            {
                text = current;
                break;
            }
        }
        if (!string.IsNullOrEmpty(before) && before != text) ClipboardSetText(before);
        var markSeq = ClipboardSequenceNumber();
        var method = "ctrl_c";
        if (string.IsNullOrEmpty(text))
        {
            var fallback = ReadFocusedEditText();
            if (!string.IsNullOrEmpty(fallback)) { text = fallback; method = "wm_gettext"; }
        }
        if (string.IsNullOrEmpty(text))
        {
            var focus = FocusedEditHwnd();
            if (focus != IntPtr.Zero)
            {
                SendMessageTimeout(focus, WmCopy, IntPtr.Zero, IntPtr.Zero);
                Thread.Sleep(80);
                var current = ClipboardGetText();
                if (!string.IsNullOrEmpty(current) && ClipboardSequenceNumber() != markSeq)
                {
                    text = current;
                    method = "wm_copy";
                }
            }
        }
        log?.Info("capture", "hwnd=" + (hwnd == IntPtr.Zero ? "0" : "0x" + hwnd.ToInt64().ToString("x")) +
                              " method=" + method + " " + log.ContextBrief(text));
        return (text, hwnd);
    }

    public static string WindowClassName(IntPtr hwnd)
    {
        try
        {
            var sb = new StringBuilder(256);
            GetClassNameW(hwnd, sb, 256);
            return sb.ToString();
        }
        catch { return ""; }
    }

    public static int WindowPid(IntPtr hwnd)
    {
        try
        {
            GetWindowThreadProcessId(hwnd, out var pid);
            return (int)pid;
        }
        catch { return 0; }
    }

    public static bool RefocusWindow(IntPtr hwnd)
    {
        if (!IsWindows || hwnd == IntPtr.Zero) return false;
        try
        {
            if (!IsWindow(hwnd)) return false;
            if (GetForegroundWindow() == hwnd) return true;
            var curTid = GetCurrentThreadId();
            var targetTid = GetWindowThreadProcessId(hwnd, out _);
            var attached = false;
            if (curTid != 0 && targetTid != 0 && curTid != targetTid)
                attached = AttachThreadInput(curTid, targetTid, true);
            try
            {
                // 模拟一下 Alt，绕过部分前台锁定策略
                keybd_event(0x12, 0, 0, UIntPtr.Zero);
                keybd_event(0x12, 0, 2, UIntPtr.Zero);
            }
            catch { }
            if (IsIconic(hwnd)) ShowWindow(hwnd, SwRestore);
            BringWindowToTop(hwnd);
            SetForegroundWindow(hwnd);
            Thread.Sleep(120);
            return GetForegroundWindow() == hwnd;
        }
        catch { return false; }
    }

    public static string CopyTextFromWindow(IntPtr hwnd, bool selectAll = false, MwLogger? log = null, int timeoutMs = 800)
    {
        if (!IsWindows) return "";
        var okFocus = hwnd != IntPtr.Zero && RefocusWindow(hwnd);
        var before = ClipboardGetText();
        var beforeSeq = ClipboardSequenceNumber();
        var text = "";
        try
        {
            if (selectAll)
            {
                SendCtrl(VkA);
                Thread.Sleep(70);
            }
            SendCtrl(VkC);
            var deadline = Environment.TickCount64 + Math.Max(150, timeoutMs);
            while (Environment.TickCount64 < deadline)
            {
                Thread.Sleep(40);
                var curSeq = ClipboardSequenceNumber();
                var current = ClipboardGetText();
                if (!string.IsNullOrEmpty(current) && (curSeq != beforeSeq || current != before))
                {
                    text = current;
                    break;
                }
            }
        }
        finally
        {
            if (selectAll)
            {
                try
                {
                    PressCombo(Array.Empty<int>(), VkRight);
                    Thread.Sleep(50);
                }
                catch { }
            }
            if (!string.IsNullOrEmpty(before) && before != text) ClipboardSetText(before);
        }
        log?.Info("capture", "copy hwnd=" + (hwnd == IntPtr.Zero ? "0" : "0x" + hwnd.ToInt64().ToString("x")) +
                              " focus=" + (okFocus ? "ok" : "fail") + " mode=" + (selectAll ? "all" : "selection") +
                              " " + log.ContextBrief(text) + " chars=" + text.Length);
        return text;
    }

    public static (int x, int y) PointerPos()
    {
        if (!IsWindows) return (0, 0);
        return GetCursorPos(out var pt) ? (pt.X, pt.Y) : (0, 0);
    }

    public static (int left, int top, int right, int bottom) WorkArea()
    {
        if (!IsWindows) return (0, 0, 1920, 1080);
        if (SystemParametersInfoW(SpiGetWorkarea, 0, out var rect, 0))
            return (rect.Left, rect.Top, rect.Right, rect.Bottom);
        return (0, 0, 1920, 1080);
    }

    public static bool WinSetOverlayStyles(IntPtr hwnd)
    {
        if (!IsWindows || hwnd == IntPtr.Zero) return false;
        try
        {
            var root = GetAncestor(hwnd, GaRoot);
            if (root == IntPtr.Zero) root = hwnd;
            var style = GetWindowLongW(root, GwlExstyle);
            style |= WsExNoactivate | WsExToolwindow | WsExTopmost;
            style &= ~WsExAppwindow;
            SetWindowLongW(root, GwlExstyle, style);
            SetWindowPos(root, HwndTopmost, 0, 0, 0, 0, SwpNomove | SwpNosize | SwpNoactivate | SwpFramechanged);
            return true;
        }
        catch { return false; }
    }

    public static bool WinShowNoActivate(IntPtr hwnd, int x, int y, int width, int height)
    {
        if (!IsWindows || hwnd == IntPtr.Zero) return false;
        try
        {
            var root = GetAncestor(hwnd, GaRoot);
            if (root == IntPtr.Zero) root = hwnd;
            return SetWindowPos(root, HwndTopmost, x, y, width, height, SwpNoactivate | SwpShowwindow);
        }
        catch { return false; }
    }

    public static bool WinHide(IntPtr hwnd)
    {
        if (!IsWindows || hwnd == IntPtr.Zero) return false;
        try
        {
            var root = GetAncestor(hwnd, GaRoot);
            if (root == IntPtr.Zero) root = hwnd;
            return SetWindowPos(root, HwndTopmost, -32000, -32000, 0, 0, SwpNosize | SwpNoactivate | SwpHideWindow);
        }
        catch { return false; }
    }

    public static Mutex? AcquireSingleInstance()
    {
        if (!IsWindows) return null;
        try
        {
            var mutex = new Mutex(true, @"Local\MuseWrite.PC.Instance", out var created);
            if (!created)
            {
                mutex.Dispose();
                return null;
            }
            return mutex;
        }
        catch { return null; }
    }
}
