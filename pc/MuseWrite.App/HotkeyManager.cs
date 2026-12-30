using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Windows.Interop;
using MuseWrite.Core;

namespace MuseWrite.App;

public sealed class HotkeyError
{
    public int Id { get; set; }
    public string Label { get; set; } = "";
    public int Code { get; set; }
}

/// <summary>独立隐藏窗口接收 WM_HOTKEY（在 WPF UI 线程创建 HwndSource，不需要额外消息循环）。</summary>
public sealed class HotkeyManager : IDisposable
{
    private HwndSource? _source;
    private readonly Dictionary<int, (int mods, int vk, Action callback)> _bindings = new();
    private readonly List<int> _registered = new();

    public void Start(Dictionary<int, (int mods, int vk, Action callback)> bindings)
    {
        Stop();
        _bindings.Clear();
        foreach (var kv in bindings) _bindings[kv.Key] = kv.Value;
        var parameters = new HwndSourceParameters("MuseWriteHotkeyWindow")
        {
            Width = 0, Height = 0, PositionX = 0, PositionY = 0, WindowStyle = 0, ParentWindow = IntPtr.Zero,
        };
        _source = new HwndSource(parameters);
        _source.AddHook(WndProc);
        var handle = _source.Handle;
        foreach (var kv in _bindings)
        {
            var (mods, vk, _) = kv.Value;
            if (Win32.RegisterHotKey(handle, kv.Key, (uint)mods, (uint)vk))
                _registered.Add(kv.Key);
        }
    }

    public List<HotkeyError> StartWithErrors(Dictionary<int, (int mods, int vk, Action callback)> bindings)
    {
        Stop();
        _bindings.Clear();
        foreach (var kv in bindings) _bindings[kv.Key] = kv.Value;
        var errors = new List<HotkeyError>();
        var parameters = new HwndSourceParameters("MuseWriteHotkeyWindow")
        {
            Width = 0, Height = 0, PositionX = 0, PositionY = 0, WindowStyle = 0, ParentWindow = IntPtr.Zero,
        };
        _source = new HwndSource(parameters);
        _source.AddHook(WndProc);
        var handle = _source.Handle;
        foreach (var kv in _bindings)
        {
            var (mods, vk, _) = kv.Value;
            if (Win32.RegisterHotKey(handle, kv.Key, (uint)mods, (uint)vk))
            {
                _registered.Add(kv.Key);
            }
            else
            {
                var code = Marshal.GetLastWin32Error();
                string label;
                try { label = Hotkeys.FormatHotkey(mods, vk); } catch { label = "id=" + kv.Key; }
                errors.Add(new HotkeyError { Id = kv.Key, Label = label, Code = code });
            }
        }
        return errors;
    }

    public void Stop()
    {
        if (_source is not null)
        {
            foreach (var id in _registered)
            {
                try { Win32.UnregisterHotKey(_source.Handle, id); } catch { }
            }
            _registered.Clear();
            _source.RemoveHook(WndProc);
            try { _source.Dispose(); } catch { }
            _source = null;
        }
    }

    private IntPtr WndProc(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if (msg == (int)Win32.WmHotkey)
        {
            var id = wParam.ToInt32();
            if (_bindings.TryGetValue(id, out var entry))
            {
                try { entry.callback(); } catch { }
                handled = true;
            }
        }
        return IntPtr.Zero;
    }

    public void Dispose() => Stop();
}
