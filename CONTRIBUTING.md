# Contributing

Thanks for helping with RemoteDeck! Bug reports, ideas, translations and code are all welcome.

## Reporting bugs and ideas

Open an [issue](../../issues/new/choose) and pick a template. Please include your RemoteDeck version
(shown in the PC window and in the app's Settings) and what you expected to happen.

**Never paste your connection code, Tailscale address, or anything from `server/config.json`** into an issue.

## Project layout

| Folder | What it is | Built with |
|---|---|---|
| `android/` | Phone / tablet app | Kotlin, Jetpack Compose (JDK 17, `./gradlew assembleDebug`) |
| `server/` | PC server the app talks to | Node.js (`npm ci`, `node server.mjs`) |
| `desktop/` | Windows tray program that runs the server and shows the pairing QR | C# 5, built with the `csc.exe` in .NET Framework 4 |
| `build-dist.ps1` | Builds `RemoteDeck.apk` and `RemoteDeck-Windows.zip` | PowerShell |

## Pull requests

1. Fork the repo and create a branch from `main`.
2. Keep each pull request to one change, and explain *why* in the description.
3. Make sure it builds: `./gradlew assembleDebug` for the app, `node --check server/server.mjs` for the server.
4. UI text goes through `tr("中文", "English")` so both languages stay in sync.
5. The server must only accept Tailscale and local connections with the token. Changes that weaken this will not be merged.

## 中文

歡迎回報問題、提供想法或送 PR。開 issue 時請附上版本號；**不要貼出連線碼、Tailscale 位址或 `server/config.json` 的內容**。介面文字一律用 `tr("中文", "English")`，兩種語言都要有。
