namespace MuseWrite.Core;

public static class DesktopMath
{
    public static (int x, int y) ClampToWorkArea(int x, int y, int width, int height, (int left, int top, int right, int bottom) area)
    {
        x = Math.Max(area.left + 8, Math.Min(x, area.right - width - 8));
        y = Math.Max(area.top + 8, Math.Min(y, area.bottom - height - 8));
        return (x, y);
    }

    public static (int x, int y) OverlayPosition(string? anchor, int width, int height,
        (int left, int top, int right, int bottom)? area = null, (int x, int y)? cursor = null)
    {
        var a = area ?? (0, 0, 1920, 1080);
        int x, y;
        if (string.IsNullOrWhiteSpace(anchor) || anchor == "cursor")
        {
            var (cx, cy) = cursor ?? (0, 0);
            x = cx + 18;
            y = cy + 22;
            if (x + width > a.right - 8) x = cx - width - 18;
            if (y + height > a.bottom - 8) y = cy - height - 22;
        }
        else
        {
            x = a.right - width - 24;
            y = a.bottom - height - 24;
        }
        return ClampToWorkArea(x, y, width, height, a);
    }
}
