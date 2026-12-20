# RemoteDeck

[English](README.md) · **繁體中文**

用 Android 手機或平板，在任何地方遙控你的 Windows 電腦和電腦上的 AI 寫程式工具。

- **和 AI 工具對話**：接著電腦上的 OpenCode、Claude Code、Codex 對話繼續聊，回答它們的問題、允許工具操作、換模型、重新命名、釘選對話。釘選會在你所有裝置之間同步。
- **完成通知**：AI 在跑的時候離開 App，回覆好了或有問題要問你時會通知你。
- **電源**：讓電腦休眠、再把它叫醒（Wake-on-LAN）。在外面也能叫醒，只要家裡留一支舊手機當中繼。
- **傳輸**：剪貼簿雙向互傳、傳檔案到電腦、從電腦下載檔案。
- **遠端操作**：打字傳到電腦（中文也可以），或打開 Moonlight 看電腦畫面。
- **省流量**：不用的時候完全不連網，放著 10 分鐘沒碰會自動暫停連線。
- 支援 English 和繁體中文（在設定裡切換）。

手機只透過 [Tailscale](https://tailscale.com)（免費的私人網路）連到電腦，每個請求都要配對碼，不經過任何第三方伺服器。

## 安裝

### 電腦（Windows 10／11）

1. 安裝 [Tailscale](https://tailscale.com/download) 並登入。
2. 從 [Releases](../../releases) 下載 `RemoteDeck-Windows.zip`，解壓縮到任何地方（例如「文件\RemoteDeck」）。
3. 點兩下 `RemoteDeck.exe`，防火牆詢問時按允許一次（只對 Tailscale 位址開放）。

RemoteDeck 會顯示配對用的 QR code，之後在右下角工作列繼續執行，開機會自動啟動（可以在視窗裡關掉）。

AI 分頁需要電腦上本來就有那些工具：[OpenCode](https://opencode.ai) 和／或 [Claude Code](https://claude.com/claude-code)、[Codex](https://openai.com/codex)（要先登入）。在 RemoteDeck 視窗裡勾選手機要顯示哪些；沒裝的會變灰色不能勾。

### 手機／平板（Android 8 以上）

1. 安裝 Tailscale，登入同一個帳號。
2. 從 [Releases](../../releases) 安裝 `RemoteDeck.apk`。
3. 按「掃描配對」，掃電腦上的 QR code。

### 選用：在外面叫醒電腦

Wake-on-LAN 只在家裡的網路裡有效。把一支舊 Android 手機留在家（連 Wi-Fi、開 Tailscale、插著充電），裝 RemoteDeck，在設定裡打開「這台當家中喚醒中繼」。電腦要插網路線，並在 BIOS／網路卡設定裡開啟 Wake-on-LAN。

## 電腦端設定

`server\config.json`（第一次啟動時自動建立）：

| 欄位 | 用途 |
| --- | --- |
| `port` | 伺服器使用的連接埠（預設 7420） |
| `projects` | 開新對話時可選的資料夾，第一個是預設 |
| `models` | 選用：顯示在主選單的本機 AI 模型 `{ "id", "name", "port", "start": ".bat 啟動檔路徑" }` |

不要把 `config.json` 給別人，裡面有你的配對碼。

## 自己建置

- 手機 App：Android Studio，或 `android\gradlew assembleRelease`（JDK 17）。簽章金鑰放在 `android\keystore.properties`。
- 電腦程式：`build-dist.ps1` 會建出 APK 和 `RemoteDeck-Windows.zip`（需要 Node.js；`RemoteDeck.exe` 用 Windows 內建的 C# 編譯器編譯）。

## 授權

MIT。字型與圖示的授權見 `licenses/`。

## 常見問題

- **手機常斷線、顯示「中繼離線」**：Android 省電會把 Tailscale 關掉。到 Tailscale 的「應用程式資訊 → 電池」改成「**不受限制**」（App 裡有按鈕可以直接打開）。中繼手機也要這樣設定。
