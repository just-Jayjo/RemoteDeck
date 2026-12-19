// RemoteDeck input helper: reads one command per line on stdin and injects it with SendInput.
// Started once by server.mjs and kept alive (no per-event process start).
// Coordinates are normalized 0..1 over the whole virtual desktop (same area ffmpeg gdigrab captures).
//
//   move X Y            pointer to (X,Y)
//   down|up BTN         BTN = left | right | middle
//   click X Y BTN [2]   move + press/release (2 = double click)
//   scroll DY [DX]      wheel notches (positive = up / right)
//   key VK down|up      virtual-key code
//   tap VK [MODS]       press+release VK with modifier VKs held, e.g. "tap 86 17" = Ctrl+V
//   text BASE64         type UTF-8 text as Unicode keystrokes (works for Chinese too)
//   screenoff           turn the display off; on Modern Standby (S0ix) PCs this is what puts the PC to sleep,
//                       because SetSuspendState only knows S3/hibernate and is silently ignored there
using System;
using System.Runtime.InteropServices;
using System.Text;

static class RemoteInput {
    [StructLayout(LayoutKind.Sequential)] struct MOUSEINPUT { public int dx, dy; public uint mouseData, dwFlags, time; public IntPtr extra; }
    [StructLayout(LayoutKind.Sequential)] struct KEYBDINPUT { public ushort wVk, wScan; public uint dwFlags, time; public IntPtr extra; }
    [StructLayout(LayoutKind.Explicit)] struct UNION { [FieldOffset(0)] public MOUSEINPUT mi; [FieldOffset(0)] public KEYBDINPUT ki; }
    [StructLayout(LayoutKind.Sequential)] struct INPUT { public uint type; public UNION u; }

    [DllImport("user32.dll", SetLastError = true)] static extern uint SendInput(uint n, INPUT[] inputs, int size);
    [DllImport("user32.dll")] static extern int GetSystemMetrics(int i);
    [DllImport("user32.dll")] static extern bool SetProcessDPIAware();
    [DllImport("user32.dll")] static extern bool PostMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);
    [DllImport("kernel32.dll")] static extern uint SetThreadExecutionState(uint flags);

    const uint MOVE = 0x1, LDOWN = 0x2, LUP = 0x4, RDOWN = 0x8, RUP = 0x10, MDOWN = 0x20, MUP = 0x40, WHEEL = 0x800, HWHEEL = 0x1000, VIRTUALDESK = 0x4000, ABSOLUTE = 0x8000;
    const uint KEYUP = 0x2, UNICODE = 0x4, EXTENDED = 0x1;

    static void Send(params INPUT[] a) { SendInput((uint)a.Length, a, Marshal.SizeOf(typeof(INPUT))); }
    static INPUT M(uint flags, int dx = 0, int dy = 0, int data = 0) {
        var i = new INPUT { type = 0 }; i.u.mi.dx = dx; i.u.mi.dy = dy; i.u.mi.mouseData = (uint)data; i.u.mi.dwFlags = flags; return i;
    }
    static INPUT K(ushort vk, ushort scan, uint flags) {
        var i = new INPUT { type = 1 }; i.u.ki.wVk = vk; i.u.ki.wScan = scan; i.u.ki.dwFlags = flags; return i;
    }
    static bool IsExtended(int vk) {
        // arrows, Insert/Delete/Home/End/PgUp/PgDn, right Ctrl/Alt, Win keys, NumLock, Divide
        return (vk >= 0x21 && vk <= 0x28) || vk == 0x2D || vk == 0x2E || vk == 0x5B || vk == 0x5C || vk == 0xA3 || vk == 0xA5 || vk == 0x90 || vk == 0x6F;
    }
    static void Key(int vk, bool down) { Send(K((ushort)vk, 0, (down ? 0u : KEYUP) | (IsExtended(vk) ? EXTENDED : 0u))); }

    static void MoveTo(double x, double y) {
        // VIRTUALDESK absolute coords: 0..65535 across the whole virtual screen.
        int ax = (int)Math.Round(Math.Max(0, Math.Min(1, x)) * 65535), ay = (int)Math.Round(Math.Max(0, Math.Min(1, y)) * 65535);
        Send(M(MOVE | ABSOLUTE | VIRTUALDESK, ax, ay));
    }
    static uint[] Btn(string b) {
        if (b == "right") return new[] { RDOWN, RUP };
        if (b == "middle") return new[] { MDOWN, MUP };
        return new[] { LDOWN, LUP };
    }
    static double D(string s) { return double.Parse(s, System.Globalization.CultureInfo.InvariantCulture); }

    static void Main() {
        SetProcessDPIAware();
        Console.InputEncoding = Encoding.UTF8;
        string line;
        while ((line = Console.ReadLine()) != null) {
            try {
                var p = line.Trim().Split(' ');
                switch (p[0]) {
                    case "move": MoveTo(D(p[1]), D(p[2])); break;
                    case "down": Send(M(Btn(p[1])[0])); break;
                    case "up": Send(M(Btn(p[1])[1])); break;
                    case "click": {
                        MoveTo(D(p[1]), D(p[2]));
                        var b = Btn(p.Length > 3 ? p[3] : "left");
                        int n = p.Length > 4 && p[4] == "2" ? 2 : 1;
                        for (int i = 0; i < n; i++) Send(M(b[0]), M(b[1]));
                        break;
                    }
                    case "scroll": {
                        int dy = (int)Math.Round(D(p[1]) * 120);
                        if (dy != 0) Send(M(WHEEL, 0, 0, dy));
                        if (p.Length > 2) { int dx = (int)Math.Round(D(p[2]) * 120); if (dx != 0) Send(M(HWHEEL, 0, 0, dx)); }
                        break;
                    }
                    // "awake 1": an AI task is running, keep Windows from idle-sleeping/hibernating (screen may still turn off).
                    // "awake 0": back to normal. ES_CONTINUOUS | ES_SYSTEM_REQUIRED, held by this long-lived thread.
                    case "awake": SetThreadExecutionState(p.Length > 1 && p[1] == "1" ? 0x80000001u : 0x80000000u); break;
                    case "screenoff": PostMessage((IntPtr)0xFFFF, 0x0112 /*WM_SYSCOMMAND*/, (IntPtr)0xF170 /*SC_MONITORPOWER*/, (IntPtr)2 /*off*/); break;
                    case "key": Key(int.Parse(p[1]), p[2] == "down"); break;
                    case "tap": {
                        int vk = int.Parse(p[1]);
                        for (int i = 2; i < p.Length; i++) Key(int.Parse(p[i]), true);
                        Key(vk, true); Key(vk, false);
                        for (int i = p.Length - 1; i >= 2; i--) Key(int.Parse(p[i]), false);
                        break;
                    }
                    case "text": {
                        string t = Encoding.UTF8.GetString(Convert.FromBase64String(p[1]));
                        foreach (char c in t) {
                            if (c == '\n') { Key(0x0D, true); Key(0x0D, false); continue; }
                            Send(K(0, c, UNICODE), K(0, c, UNICODE | KEYUP));
                        }
                        break;
                    }
                }
            } catch (Exception e) { Console.Error.WriteLine("bad command: " + line + " (" + e.Message + ")"); }
        }
    }
}
