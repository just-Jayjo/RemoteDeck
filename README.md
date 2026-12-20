# RemoteDeck

**English** · [繁體中文](README.zh-TW.md)

Control your Windows PC and its AI coding tools from your Android phone or tablet, from anywhere.

- **Chat with your AI tools**: continue OpenCode, Claude Code and Codex conversations running on your PC, answer their questions, approve tool use, switch models, rename and pin chats. Pins are shared between all your devices.
- **Get notified**: leave the app while the AI works and get a notification when it replies or asks you something.
- **Power**: hibernate the PC and wake it again (Wake-on-LAN), even away from home through an old phone left at home as a relay.
- **Transfer**: clipboard both ways, send files to the PC, download files from it.
- **Remote control**: type text into the PC (any language) and open Moonlight to see the screen.
- **Light on data**: no background traffic at all. The connection pauses itself after 10 idle minutes.
- English and 繁體中文 (switch in Settings).

The phone reaches the PC only through [Tailscale](https://tailscale.com) (a free private network), and every request needs the pairing code. Nothing goes through a third-party server.

## Install

### PC (Windows 10/11)

1. Install [Tailscale](https://tailscale.com/download) and sign in.
2. Download `RemoteDeck-Windows.zip` from [Releases](../../releases), unzip it anywhere (for example `Documents\RemoteDeck`).
3. Double-click `RemoteDeck.exe`. Allow the firewall prompt once (it only opens the port to Tailscale addresses).

RemoteDeck shows a pairing QR code and then keeps running in the tray. It starts with Windows (you can turn that off in its window).

The AI tabs need the tools themselves on the PC: [OpenCode](https://opencode.ai) and/or [Claude Code](https://claude.com/claude-code) and/or [Codex](https://openai.com/codex) (signed in). In the RemoteDeck window, tick which of them the phone should show; tools that are not installed are greyed out.

### Phone / tablet (Android 8+)

1. Install Tailscale and sign in with the same account.
2. Install `RemoteDeck.apk` from [Releases](../../releases).
3. Tap **Scan to pair** and scan the QR code on the PC.

### Optional: wake the PC from anywhere

Wake-on-LAN only works inside the home network. Put an old Android phone at home (Wi-Fi, Tailscale on, charging), install RemoteDeck on it and turn on **Use this phone as home wake relay** in Settings. The PC needs a network cable and Wake-on-LAN enabled in its BIOS/network adapter.

## Settings on the PC

`server\config.json` (created on first start):

| key | meaning |
| --- | --- |
| `port` | port the server listens on (default 7420) |
| `projects` | folders offered when starting a new chat; the first one is the default |
| `models` | optional local AI models shown on the main menu: `{ "id", "name", "port", "start": "path to a .bat" }` |

Never share `config.json`: it contains your pairing code.

## Build from source

- Phone app: Android Studio or `android\gradlew assembleRelease` (JDK 17). Put your own signing key in `android\keystore.properties`.
- PC program: `build-dist.ps1` builds the APK and `RemoteDeck-Windows.zip` (needs Node.js; `RemoteDeck.exe` is compiled with the C# compiler built into Windows).

## License

MIT. Fonts and icons: see `licenses/`.

## Troubleshooting

- **The phone keeps disconnecting / "relay offline":** Android battery saving can shut Tailscale down. Open Tailscale's App info → Battery and choose **Unrestricted** (the app has a button for this). Do the same on the relay phone.
