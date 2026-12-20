// RemoteDeck for Windows: one program that runs the RemoteDeck server in the background, sits in the tray, and shows
// the pairing QR code. Written for the C# 5 compiler that ships with Windows (.NET Framework 4.x), so anyone can
// rebuild it without installing an SDK:
//   %WINDIR%\Microsoft.NET\Framework64\v4.0.30319\csc.exe -nologo -optimize -target:winexe -win32icon:app.ico
//     -r:System.Web.Extensions.dll -out:RemoteDeck.exe RemoteDeck.cs
// Layout next to RemoteDeck.exe:  runtime\node.exe (bundled Node.js)  server\server.mjs (+ node_modules)
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Win32;

static class Program {
    [STAThread]
    static void Main(string[] args) {
        bool created;
        var mutex = new Mutex(true, "RemoteDeck.Desktop.Single", out created);
        var showSignal = new EventWaitHandle(false, EventResetMode.AutoReset, "RemoteDeck.Desktop.Show");
        if (!created) { showSignal.Set(); return; } // already running: ask it to show its window
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        bool tray = Array.IndexOf(args, "--tray") >= 0;
        Application.Run(new MainForm(tray, showSignal));
        GC.KeepAlive(mutex);
    }
}

static class L {
    // Default language is English (owner's choice); the user can switch to 繁體中文 in the window.
    public static bool Zh;
    static readonly Dictionary<string, string> zh = new Dictionary<string, string> {
        { "Running in the background", "在背景執行中" },
        { "Server running", "伺服器運作中" },
        { "Starting server…", "伺服器啟動中…" },
        { "Server stopped, restarting…", "伺服器停止了，重新啟動中…" },
        { "Tailscale connected", "Tailscale 已連線" },
        { "Tailscale is not connected. Open Tailscale and sign in.", "Tailscale 還沒連線，請打開 Tailscale 並登入。" },
        { "Scan with the RemoteDeck app (Scan to pair)", "用手機 RemoteDeck App 的「掃描配對」掃這裡" },
        { "PC address", "電腦位址" },
        { "Code", "連線碼" },
        { "Show", "顯示" },
        { "Hide", "隱藏" },
        { "Copy", "複製" },
        { "Copied", "已複製" },
        { "AI tools shown on the phone", "手機上要顯示的 AI 工具" },
        { "greyed out = not installed", "灰色＝這台電腦沒裝" },
        { "Start with Windows", "開機時自動啟動" },
        { "Language", "語言" },
        { "Open transfer folder", "打開傳輸資料夾" },
        { "Quit", "結束" },
        { "Open RemoteDeck", "打開 RemoteDeck" },
        { "Uninstall…", "解除安裝…" },
        { "Uninstall RemoteDeck? This removes auto-start and the firewall rule and quits. Delete the folder yourself afterwards.",
          "要解除安裝 RemoteDeck 嗎？會移除開機啟動和防火牆規則並結束程式，之後請自己刪除這個資料夾。" },
        { "RemoteDeck keeps running in the tray. Right-click the icon to quit.", "RemoteDeck 會在右下角繼續執行，要結束請在圖示上按右鍵。" },
        { "RemoteDeck needs a firewall rule so your phone can reach this PC through Tailscale (Tailscale addresses only). Windows will ask for permission once.",
          "RemoteDeck 需要一條防火牆規則，手機才能透過 Tailscale 連到這台電腦（只允許 Tailscale 位址）。Windows 會跳出一次權限確認。" },
        { "Server files not found next to RemoteDeck.exe.", "在 RemoteDeck.exe 旁邊找不到伺服器檔案。" },
        { "New version", "有新版本" },
    };
    public static string T(string en) { string v; return Zh && zh.TryGetValue(en, out v) ? v : en; }
}

class MainForm : Form {
    static readonly Color Ink = Color.FromArgb(12, 17, 24), Panel = Color.FromArgb(20, 28, 38), Line = Color.FromArgb(38, 50, 64);
    static readonly Color Cyan = Color.FromArgb(44, 229, 245), Pink = Color.FromArgb(255, 62, 165), Text1 = Color.FromArgb(216, 225, 236);
    static readonly Color Muted = Color.FromArgb(125, 138, 153), Good = Color.FromArgb(158, 240, 90), Warn = Color.FromArgb(255, 178, 56);
    const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run", AppKey = @"Software\RemoteDeck";

    readonly string baseDir = AppDomain.CurrentDomain.BaseDirectory, serverDir, nodeExe;
    readonly bool startHidden;
    readonly NotifyIcon tray = new NotifyIcon();
    readonly System.Windows.Forms.Timer poll = new System.Windows.Forms.Timer();
    Process server; volatile bool quitting; bool hintShown, tokenShown, building;
    int port = 7420; string host = "", token = "", shareDir = "", qrFor = null;

    Label title, status, tsLine, hint, addrValue, codeValue, tools, version;
    readonly List<CheckBox> toolBoxes = new List<CheckBox>(); bool applying;
    PictureBox qr; Button showBtn, copyBtn, openShare, quitBtn; CheckBox autoStart; ComboBox lang; LinkLabel uninstall;
    Label addrLabel, codeLabel, langLabel;

    public MainForm(bool tray0, EventWaitHandle showSignal) {
        startHidden = tray0;
        foreach (var d in new[] { Path.Combine(baseDir, "server"), Path.Combine(baseDir, @"..\server") })
            if (File.Exists(Path.Combine(d, "server.mjs"))) { serverDir = Path.GetFullPath(d); break; }
        var bundled = Path.Combine(baseDir, @"runtime\node.exe");
        nodeExe = File.Exists(bundled) ? bundled : "node";
        using (var k = Registry.CurrentUser.CreateSubKey(AppKey)) {
            L.Zh = (k.GetValue("Lang") as string) == "zh";
            if (k.GetValue("FirstRun") == null) { SetAutoStart(true); k.SetValue("FirstRun", "done"); }
        }

        Text = "RemoteDeck"; ClientSize = new Size(440, 724); FormBorderStyle = FormBorderStyle.FixedSingle; MaximizeBox = false;
        BackColor = Ink; ForeColor = Text1; StartPosition = FormStartPosition.CenterScreen;
        try { Icon = new Icon(Path.Combine(baseDir, "app.ico")); } catch { Icon = SystemIcons.Application; }
        BuildUi(); ApplyLanguage();

        tray.Icon = Icon; tray.Text = "RemoteDeck"; tray.Visible = true;
        tray.DoubleClick += delegate { ShowMain(); };
        RebuildTrayMenu();

        // A second RemoteDeck.exe start brings this window up instead.
        var t = new Thread(() => { while (true) { showSignal.WaitOne(); try { BeginInvoke((Action)ShowMain); } catch { } } });
        t.IsBackground = true; t.Start();

        var shot = Array.IndexOf(Environment.GetCommandLineArgs(), "--shot");
        if (shot > 0) {
            var file = Environment.GetCommandLineArgs()[shot + 1];
            var st = new System.Windows.Forms.Timer { Interval = 5000 };
            st.Tick += delegate { st.Stop(); using (var bmp = new Bitmap(Width, Height)) { DrawToBitmap(bmp, new Rectangle(0, 0, Width, Height)); bmp.Save(file); } quitting = true; tray.Visible = false; Application.Exit(); };
            st.Start();
        }
        poll.Interval = 3000; poll.Tick += delegate { Reload(); }; poll.Start();
        if (serverDir == null) { status.Text = L.T("Server files not found next to RemoteDeck.exe."); status.ForeColor = Pink; return; }
        EnsureFirewall();
    }

    protected override void SetVisibleCore(bool value) {
        if (startHidden && !IsHandleCreated) { CreateHandle(); value = false; }
        base.SetVisibleCore(value);
    }

    // ---------- UI ----------
    Label Lbl(int x, int y, int w, int h, float size, Color c, FontStyle st = FontStyle.Regular) {
        var l = new Label { Left = x, Top = y, Width = w, Height = h, ForeColor = c, BackColor = Color.Transparent, Font = UiFont(size, st) };
        Controls.Add(l); return l;
    }
    static Font UiFont(float size, FontStyle st = FontStyle.Regular) { return new Font(L.Zh ? "Microsoft JhengHei UI" : "Segoe UI", size, st); }
    Button Btn(int x, int y, int w, Color c) {
        var b = new Button { Left = x, Top = y, Width = w, Height = 34, FlatStyle = FlatStyle.Flat, ForeColor = c, BackColor = Panel, Cursor = Cursors.Hand };
        b.FlatAppearance.BorderColor = c; b.FlatAppearance.MouseOverBackColor = Line; Controls.Add(b); return b;
    }

    void BuildUi() {
        title = Lbl(24, 18, 300, 40, 20, Cyan, FontStyle.Bold); title.Text = "RemoteDeck";
        status = Lbl(26, 62, 390, 22, 10, Muted);
        tsLine = Lbl(26, 86, 390, 22, 10, Muted);
        var frame = new Panel { Left = 90, Top = 120, Width = 260, Height = 260, BackColor = Color.White };
        qr = new PictureBox { Dock = DockStyle.Fill, SizeMode = PictureBoxSizeMode.CenterImage, BackColor = Color.White };
        frame.Controls.Add(qr); Controls.Add(frame);
        hint = Lbl(24, 388, 392, 22, 9.5f, Muted); hint.TextAlign = ContentAlignment.MiddleCenter;
        addrLabel = Lbl(26, 422, 110, 22, 10, Muted);
        addrValue = Lbl(136, 422, 280, 22, 10.5f, Cyan); addrValue.Font = new Font("Consolas", 11);
        codeLabel = Lbl(26, 452, 110, 22, 10, Muted);
        codeValue = Lbl(136, 452, 150, 22, 10.5f, Cyan); codeValue.Font = new Font("Consolas", 11);
        showBtn = Btn(290, 446, 60, Muted); showBtn.Height = 28; showBtn.Click += delegate { tokenShown = !tokenShown; ShowToken(); };
        copyBtn = Btn(356, 446, 60, Cyan); copyBtn.Height = 28;
        copyBtn.Click += delegate { if (token != "") { Clipboard.SetText(token); copyBtn.Text = L.T("Copied"); } };
        tools = Lbl(26, 488, 390, 22, 9.5f, Muted);
        // One switch per AI tool: the phone shows a tab for each one that is on. Not installed = greyed out.
        int x = 26;
        foreach (var kv in new[] { new[] { "opencode", "OpenCode" }, new[] { "claude", "Claude Code" }, new[] { "codex", "Codex" } }) {
            var cb = new CheckBox { Left = x, Top = 512, Width = 130, Height = 26, Text = kv[1], ForeColor = Text1, BackColor = Color.Transparent, Tag = kv[0], Enabled = false };
            cb.CheckedChanged += delegate { if (!applying) SetTool((string)cb.Tag, cb.Checked); };
            toolBoxes.Add(cb); Controls.Add(cb); x += 132;
        }
        autoStart = new CheckBox { Left = 26, Top = 554, Width = 250, Height = 26, ForeColor = Text1, BackColor = Color.Transparent };
        autoStart.Checked = IsAutoStart(); autoStart.CheckedChanged += delegate { SetAutoStart(autoStart.Checked); };
        Controls.Add(autoStart);
        langLabel = Lbl(26, 590, 110, 24, 10, Muted);
        lang = new ComboBox { Left = 136, Top = 586, Width = 150, DropDownStyle = ComboBoxStyle.DropDownList, BackColor = Panel, ForeColor = Text1, FlatStyle = FlatStyle.Flat };
        lang.Items.AddRange(new object[] { "English", "繁體中文" }); lang.SelectedIndex = L.Zh ? 1 : 0;
        lang.SelectedIndexChanged += delegate {
            L.Zh = lang.SelectedIndex == 1;
            using (var k = Registry.CurrentUser.CreateSubKey(AppKey)) k.SetValue("Lang", L.Zh ? "zh" : "en");
            ApplyLanguage(); RebuildTrayMenu(); Reload();
        };
        Controls.Add(lang);
        openShare = Btn(26, 634, 190, Cyan);
        openShare.Click += delegate { if (shareDir != "") { Directory.CreateDirectory(shareDir); Process.Start("explorer.exe", "\"" + shareDir + "\""); } };
        quitBtn = Btn(226, 634, 190, Pink); quitBtn.Click += delegate { Quit(); };
        uninstall = new LinkLabel { Left = 26, Top = 686, Width = 200, Height = 22, LinkColor = Muted, ActiveLinkColor = Pink, BackColor = Color.Transparent };
        uninstall.Click += delegate { Uninstall(); }; Controls.Add(uninstall);
        version = Lbl(226, 686, 190, 22, 9, Line); version.TextAlign = ContentAlignment.TopRight;
        // Newer release on GitHub (the server checks once a day): the label turns green and opens the release page.
        version.Click += delegate { if (latestUrl != null) try { Process.Start(latestUrl); } catch { } };
    }

    void ApplyLanguage() {
        foreach (Control c in Controls) if (c != title && c != addrValue && c != codeValue) c.Font = UiFont(c.Font.Size, c.Font.Style);
        hint.Text = L.T("Scan with the RemoteDeck app (Scan to pair)");
        addrLabel.Text = L.T("PC address"); codeLabel.Text = L.T("Code"); copyBtn.Text = L.T("Copy");
        autoStart.Text = L.T("Start with Windows"); langLabel.Text = L.T("Language");
        openShare.Text = L.T("Open transfer folder"); quitBtn.Text = L.T("Quit"); uninstall.Text = L.T("Uninstall…");
        ShowToken();
    }
    void ShowToken() {
        showBtn.Text = L.T(tokenShown ? "Hide" : "Show");
        codeValue.Text = token == "" ? "-" : tokenShown ? token : new string('•', 10);
    }
    void RebuildTrayMenu() {
        var m = new ContextMenuStrip();
        m.Items.Add(L.T("Open RemoteDeck"), null, delegate { ShowMain(); });
        m.Items.Add(L.T("Open transfer folder"), null, delegate { openShare.PerformClick(); });
        m.Items.Add(new ToolStripSeparator());
        m.Items.Add(L.T("Quit"), null, delegate { Quit(); });
        tray.ContextMenuStrip = m;
    }
    void ShowMain() { Show(); WindowState = FormWindowState.Normal; Activate(); Reload(); }

    protected override void OnFormClosing(FormClosingEventArgs e) {
        if (!quitting && e.CloseReason == CloseReason.UserClosing) {
            e.Cancel = true; Hide();
            if (!hintShown) { hintShown = true; tray.ShowBalloonTip(4000, "RemoteDeck", L.T("RemoteDeck keeps running in the tray. Right-click the icon to quit."), ToolTipIcon.Info); }
            return;
        }
        base.OnFormClosing(e);
    }

    // ---------- server ----------
    bool Ping() {
        try {
            var r = (HttpWebRequest)WebRequest.Create("http://127.0.0.1:" + port + "/api/ping"); r.Timeout = 1500;
            using (r.GetResponse()) return true;
        } catch { return false; }
    }
    void StartServer() {
        if (quitting || serverDir == null) return;
        ReadPort();
        if (Ping()) return; // already running (started some other way); just show it
        var psi = new ProcessStartInfo(nodeExe, "server.mjs") { WorkingDirectory = serverDir, UseShellExecute = false, CreateNoWindow = true };
        try {
            server = Process.Start(psi);
            server.EnableRaisingEvents = true;
            server.Exited += delegate {
                if (quitting) return;
                try { BeginInvoke((Action)delegate { status.Text = L.T("Server stopped, restarting…"); status.ForeColor = Warn; }); } catch { }
                Thread.Sleep(5000); StartServer();
            };
        } catch (Exception ex) { status.Text = ex.Message; status.ForeColor = Pink; }
    }
    void ReadPort() {
        try {
            var cfg = new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(File.ReadAllText(Path.Combine(serverDir, "config.json")));
            port = Convert.ToInt32(cfg["port"]);
        } catch { }
    }

    void Reload() {
        if (building || serverDir == null) return;
        building = true;
        ThreadPool.QueueUserWorkItem(delegate {
            Dictionary<string, object> info = null; Image img = null;
            try {
                using (var wc = new WebClient { Encoding = Encoding.UTF8 })
                    info = new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(wc.DownloadString("http://127.0.0.1:" + port + "/local/info"));
                var h = (string)info["host"];
                if (h != "" && h != qrFor && Visible)
                    using (var wc = new WebClient()) img = Image.FromStream(new MemoryStream(wc.DownloadData("http://127.0.0.1:" + port + "/local/qr.png?w=260")));
            } catch { }
            try { BeginInvoke((Action)delegate { Apply(info, img); building = false; }); } catch { building = false; }
        });
    }
    void Apply(Dictionary<string, object> info, Image img) {
        if (info == null) {
            status.Text = "●  " + L.T("Starting server…"); status.ForeColor = Warn; tsLine.Text = ""; return;
        }
        status.Text = "●  " + L.T("Server running") + "  ·  " + L.T("Running in the background"); status.ForeColor = Good;
        host = (string)info["host"]; token = (string)info["token"]; shareDir = (string)info["shareDir"];
        bool ts = (bool)info["tailscale"];
        tsLine.Text = ts ? "●  " + L.T("Tailscale connected") : "●  " + L.T("Tailscale is not connected. Open Tailscale and sign in.");
        tsLine.ForeColor = ts ? Good : Warn;
        addrValue.Text = host == "" ? "-" : host;
        if (img != null) { qr.Image = img; qrFor = host; }
        if (!ts) { qr.Image = null; qrFor = null; }
        tools.Text = L.T("AI tools shown on the phone") + "  (" + L.T("greyed out = not installed") + ")";
        var tl = info.ContainsKey("tools") ? info["tools"] as Dictionary<string, object> : null;
        if (tl != null) {
            applying = true;
            foreach (var cb in toolBoxes) {
                var st = tl.ContainsKey((string)cb.Tag) ? tl[(string)cb.Tag] as Dictionary<string, object> : null;
                bool installed = st != null && (bool)st["installed"];
                cb.Enabled = installed; cb.Checked = installed && (bool)st["enabled"];
            }
            applying = false;
        }
        var lt = info.ContainsKey("latest") ? info["latest"] as Dictionary<string, object> : null;
        var lv = lt != null ? lt["version"] as string : null;
        if (lv != null && Newer(lv, info["version"] as string)) {
            latestUrl = lt["url"] as string;
            version.Text = L.T("New version") + " v" + lv + " ›"; version.ForeColor = Good; version.Cursor = Cursors.Hand;
        } else { latestUrl = null; version.Text = "v" + info["version"]; version.ForeColor = Line; version.Cursor = Cursors.Default; }
        ShowToken();
    }

    string latestUrl;
    static bool Newer(string a, string b) {
        var x = (a ?? "").Split('.'); var y = (b ?? "").Split('.');
        for (int i = 0; i < Math.Max(x.Length, y.Length); i++) {
            int p = 0, q = 0;
            if (i < x.Length) int.TryParse(x[i], out p);
            if (i < y.Length) int.TryParse(y[i], out q);
            if (p != q) return p > q;
        }
        return false;
    }

    void SetTool(string name, bool on) {
        ThreadPool.QueueUserWorkItem(delegate {
            try {
                using (var wc = new WebClient { Encoding = Encoding.UTF8 }) {
                    wc.Headers[HttpRequestHeader.ContentType] = "application/json";
                    wc.UploadString("http://127.0.0.1:" + port + "/local/tools", "{\"name\":\"" + name + "\",\"on\":" + (on ? "true" : "false") + "}");
                }
            } catch { }
        });
    }

    // ---------- Windows integration ----------
    string ExePath() { return Application.ExecutablePath; }
    bool IsAutoStart() { using (var k = Registry.CurrentUser.OpenSubKey(RunKey)) return k != null && k.GetValue("RemoteDeck") != null; }
    void SetAutoStart(bool on) {
        using (var k = Registry.CurrentUser.CreateSubKey(RunKey)) {
            if (on) k.SetValue("RemoteDeck", "\"" + ExePath() + "\" --tray"); else k.DeleteValue("RemoteDeck", false);
        }
    }
    static int Run(string exe, string args) {
        try {
            var p = Process.Start(new ProcessStartInfo(exe, args) { UseShellExecute = false, CreateNoWindow = true });
            p.WaitForExit(); return p.ExitCode;
        } catch { return -1; }
    }
    static void RunAdmin(string cmd) {
        try {
            var p = Process.Start(new ProcessStartInfo("cmd.exe", "/c " + cmd) { Verb = "runas", UseShellExecute = true, WindowStyle = ProcessWindowStyle.Hidden });
            p.WaitForExit();
        } catch { } // the user said no to the admin prompt
    }
    // Two inbound rules, Tailscale addresses only:
    //  "RemoteDeck"      = the port (survives moving the folder)
    //  "RemoteDeck Node" = the node.exe we run, so Windows never shows its own "allow node.exe?" prompt.
    // If someone pressed Cancel on that prompt earlier, Windows left a Block rule for node.exe;
    // Block beats Allow, so those are removed too. Checking takes a few seconds, so it runs off the UI thread.
    string NodeFullPath() {
        if (Path.IsPathRooted(nodeExe)) return Path.GetFullPath(nodeExe);
        foreach (var d in (Environment.GetEnvironmentVariable("PATH") ?? "").Split(';')) {
            try { var f = Path.Combine(d.Trim(), "node.exe"); if (File.Exists(f)) return f; } catch { }
        }
        return null;
    }
    static string Ps(string script) {
        return "powershell -NoProfile -ExecutionPolicy Bypass -EncodedCommand " + Convert.ToBase64String(Encoding.Unicode.GetBytes(script));
    }
    static string RunOut(string cmdline) {
        try {
            var p = Process.Start(new ProcessStartInfo("cmd.exe", "/c " + cmdline) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true });
            var o = p.StandardOutput.ReadToEnd(); p.WaitForExit(); return o.Trim();
        } catch { return ""; }
    }
    void EnsureFirewall() {
        ReadPort();
        var node = (NodeFullPath() ?? "").Replace("'", "''");
        var check = "$n='" + node + "';$ok=$true;" +
            "if(-not (Get-NetFirewallRule -DisplayName 'RemoteDeck' -EA 0)){$ok=$false};" +
            "if($n){$r=Get-NetFirewallRule -DisplayName 'RemoteDeck Node' -EA 0;" +
            " if(-not $r -or (($r|Get-NetFirewallApplicationFilter).Program -ne $n)){$ok=$false};" +
            " if(Get-NetFirewallApplicationFilter -Program $n -EA 0|Get-NetFirewallRule|?{$_.Direction -eq 'Inbound' -and $_.Action -eq 'Block'}){$ok=$false}};" +
            "if($ok){'ok'}else{'fix'}";
        var fix = "$n='" + node + "';$a='100.64.0.0/10','fd7a:115c:a1e0::/48';" +
            "Remove-NetFirewallRule -DisplayName 'RemoteDeck','RemoteDeck Node' -EA 0;" +
            "New-NetFirewallRule -DisplayName 'RemoteDeck' -Direction Inbound -Action Allow -Protocol TCP -LocalPort " + port + " -RemoteAddress $a -Profile Any|Out-Null;" +
            "if($n){Get-NetFirewallApplicationFilter -Program $n -EA 0|Get-NetFirewallRule|?{$_.Direction -eq 'Inbound' -and $_.Action -eq 'Block'}|Remove-NetFirewallRule;" +
            " New-NetFirewallRule -DisplayName 'RemoteDeck Node' -Direction Inbound -Action Allow -Program $n -Protocol TCP -LocalPort " + port + " -RemoteAddress $a -Profile Any|Out-Null}";
        // Rule already there: start at once and re-check in the background.
        // First run: set the rules up before node.exe starts listening, so Windows' own prompt never appears.
        bool have = Run("netsh", "advfirewall firewall show rule name=\"RemoteDeck Node\"") == 0;
        if (have) StartServer();
        ThreadPool.QueueUserWorkItem(delegate {
            Action start = delegate { if (!have) try { BeginInvoke((Action)StartServer); } catch { } };
            if (RunOut(Ps(check)) == "ok") { start(); return; }
            try {
                Invoke((Action)delegate {
                    // Topmost: at Windows start-up the main window is hidden and the box would hide behind other windows.
                    MessageBox.Show(L.T("RemoteDeck needs a firewall rule so your phone can reach this PC through Tailscale (Tailscale addresses only). Windows will ask for permission once."),
                        "RemoteDeck", MessageBoxButtons.OK, MessageBoxIcon.Information, MessageBoxDefaultButton.Button1, MessageBoxOptions.DefaultDesktopOnly);
                });
            } catch { start(); return; }
            RunAdmin(Ps(fix));
            start();
        });
    }
    void Uninstall() {
        if (MessageBox.Show(L.T("Uninstall RemoteDeck? This removes auto-start and the firewall rule and quits. Delete the folder yourself afterwards."),
            "RemoteDeck", MessageBoxButtons.OKCancel, MessageBoxIcon.Question) != DialogResult.OK) return;
        SetAutoStart(false);
        Registry.CurrentUser.DeleteSubKeyTree(AppKey, false);
        RunAdmin(Ps("Remove-NetFirewallRule -DisplayName 'RemoteDeck','RemoteDeck Node' -EA 0"));
        Quit();
    }
    void Quit() {
        quitting = true; poll.Stop(); tray.Visible = false;
        try { if (server != null && !server.HasExited) server.Kill(); } catch { }
        foreach (var p in Process.GetProcessesByName("RemoteInput")) {
            try { if (serverDir != null && p.MainModule.FileName.StartsWith(serverDir, StringComparison.OrdinalIgnoreCase)) p.Kill(); } catch { }
        }
        Application.Exit();
    }
}
