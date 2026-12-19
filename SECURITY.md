# Security Policy

RemoteDeck can control a PC remotely, so security reports are taken seriously.

## Supported versions

Only the [latest release](../../releases/latest) receives fixes.

## Reporting a vulnerability

**Please do not open a public issue.** Report it privately through
[GitHub private vulnerability reporting](../../security/advisories/new).

Include what an attacker could do, the steps to reproduce, and the version you tested.
You should get a reply within a week. Once a fix is released, the advisory will be published with credit to you (unless you prefer not).

## How RemoteDeck protects your PC

- The server only accepts connections from Tailscale addresses (100.64.0.0/10, fd7a:115c:a1e0::/48) and the PC itself.
- Every request needs the connection code (a random token stored only on the PC and paired devices).
- PC-only pages (the pairing QR, settings) answer only to the PC itself.
- AI tools still ask before running commands or editing files; the phone shows those questions to you.

If you think your connection code has leaked, delete `server/config.json` and restart RemoteDeck to get a new one, then pair your devices again.

## 中文

發現安全問題請**不要開公開 issue**，改用上方的「private vulnerability reporting」私下回報。若懷疑連線碼外洩，刪除 `server/config.json` 後重開 RemoteDeck 就會產生新的，再重新配對。
