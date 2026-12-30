using System.Text.RegularExpressions;

namespace MuseWrite.Core;

public static class Hotkeys
{
    public const int VkControl = 0x11;
    public const int VkC = 0x43;
    public const int VkV = 0x56;
    public const int ModAlt = 0x0001;
    public const int ModControl = 0x0002;
    public const int ModShift = 0x0004;
    public const int ModWin = 0x0008;
    public const int ModNoRepeat = 0x4000;

    public static readonly Dictionary<string, int> VkNameMap = new()
    {
        ["space"] = 0x20, ["enter"] = 0x0D, ["return"] = 0x0D, ["tab"] = 0x09, ["esc"] = 0x1B, ["escape"] = 0x1B,
        ["backspace"] = 0x08, ["delete"] = 0x2E, ["del"] = 0x2E, ["insert"] = 0x2D, ["ins"] = 0x2D,
        ["up"] = 0x26, ["down"] = 0x28, ["left"] = 0x25, ["right"] = 0x27,
        ["home"] = 0x24, ["end"] = 0x23, ["pageup"] = 0x21, ["pagedown"] = 0x22,
        ["minus"] = 0xBD, ["equal"] = 0xBB, ["plus"] = 0xBB, ["comma"] = 0xBC, ["period"] = 0xBE,
        ["slash"] = 0xBF, ["backslash"] = 0xDC, ["semicolon"] = 0xBA, ["quote"] = 0xDE,
        ["leftbracket"] = 0xDB, ["rightbracket"] = 0xDD, ["grave"] = 0xC0,
    };

    public static readonly Dictionary<string, int> ModNames = new()
    {
        ["alt"] = ModAlt, ["control"] = ModControl, ["ctrl"] = ModControl,
        ["shift"] = ModShift, ["win"] = ModWin, ["meta"] = ModWin, ["cmd"] = ModWin, ["super"] = ModWin,
    };

    /// <summary>Ctrl+Alt+Space → (mods|MOD_NOREPEAT, vk)。失败抛 ArgumentException（中文原因）。</summary>
    public static (int mods, int vk) ParseHotkey(string? spec)
    {
        var raw = (spec ?? "").Replace("＋", "+").Replace(" ", "");
        var parts = raw.Split('+', StringSplitOptions.RemoveEmptyEntries);
        int mods = 0, vk = -1;
        foreach (var part in parts)
        {
            var low = part.ToLowerInvariant();
            if (ModNames.TryGetValue(low, out var m)) { mods |= m; continue; }
            if (vk >= 0) throw new ArgumentException("组合键里只能有一个主键");
            if (Regex.IsMatch(part, "^[A-Za-z]$")) vk = char.ToUpperInvariant(part[0]);
            else if (Regex.IsMatch(part, "^[0-9]$")) vk = part[0];
            else if (Regex.IsMatch(part, "^[Ff]([1-9]|1[0-9]|2[0-4])$")) vk = 0x70 + int.Parse(part[1..]) - 1;
            else if (VkNameMap.TryGetValue(low, out var v)) vk = v;
            else throw new ArgumentException("认不出这个按键：" + part);
        }
        if (vk < 0) throw new ArgumentException("缺少主键（例如 Ctrl+Alt+Space）");
        if (mods == 0) throw new ArgumentException("至少要有一个修饰键（Ctrl / Alt / Shift / Win）");
        return (mods | ModNoRepeat, vk);
    }

    public static string FormatHotkey(int mods, int vk)
    {
        var names = new List<string>();
        if ((mods & ModControl) != 0) names.Add("Ctrl");
        if ((mods & ModAlt) != 0) names.Add("Alt");
        if ((mods & ModShift) != 0) names.Add("Shift");
        if ((mods & ModWin) != 0) names.Add("Win");
        var excluded = new HashSet<string> { "plus", "return", "del", "ins", "escape" };
        var found = false;
        foreach (var kv in VkNameMap)
        {
            if (kv.Value == vk && !excluded.Contains(kv.Key))
            {
                var n = kv.Key;
                names.Add(char.ToUpperInvariant(n[0]) + n[1..]);
                found = true;
                break;
            }
        }
        if (!found)
        {
            if ((vk >= 0x41 && vk <= 0x5A) || (vk >= 0x30 && vk <= 0x39)) names.Add(((char)vk).ToString());
            else if (vk >= 0x70 && vk <= 0x87) names.Add("F" + (vk - 0x70 + 1));
            else names.Add("VK" + vk);
        }
        return string.Join("+", names);
    }
}
