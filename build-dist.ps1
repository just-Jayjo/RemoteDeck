# Builds everything people download into RemoteDeck\dist:
#   RemoteDeck.apk          the phone / tablet app (signed with android\keystore.properties)
#   RemoteDeck-Windows.zip  the PC program: RemoteDeck.exe + bundled Node.js + server. Unzip, double-click RemoteDeck.exe.
# Never packs config.json (connection code), relay.json, pins.json, uploads or logs.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$dist = Join-Path $root 'dist'
New-Item -ItemType Directory -Force $dist | Out-Null

# ---- phone app ----
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = (Get-ChildItem 'C:\Program Files\Microsoft\jdk-17*' | Select-Object -First 1).FullName }
Push-Location (Join-Path $root 'android')
& .\gradlew.bat assembleRelease --console=plain -q
if ($LASTEXITCODE -ne 0) { throw 'APK build failed' }
Pop-Location
Copy-Item (Join-Path $root 'android\app\build\outputs\apk\release\app-release.apk') (Join-Path $dist 'RemoteDeck.apk') -Force

# ---- PC program ----
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$stage = Join-Path $env:TEMP 'RemoteDeck-Windows'
Remove-Item $stage -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory "$stage\server\input", "$stage\runtime" | Out-Null

Push-Location (Join-Path $root 'desktop')
& $csc -nologo -optimize -target:winexe -win32icon:app.ico -r:System.Web.Extensions.dll "-out:$stage\RemoteDeck.exe" RemoteDeck.cs
if ($LASTEXITCODE -ne 0) { throw 'RemoteDeck.exe build failed' }
Copy-Item app.ico $stage
Pop-Location

Push-Location (Join-Path $root 'server\input')
& $csc -nologo -optimize -target:exe "-out:$stage\server\input\RemoteInput.exe" RemoteInput.cs
if ($LASTEXITCODE -ne 0) { throw 'RemoteInput.exe build failed' }
Copy-Item RemoteInput.cs "$stage\server\input"
Pop-Location

foreach ($f in 'server.mjs', 'package.json', 'package-lock.json') { Copy-Item (Join-Path $root "server\$f") "$stage\server" }
Push-Location "$stage\server"
& npm ci --omit=dev --no-audit --no-fund
if ($LASTEXITCODE -ne 0) { throw 'npm ci failed' }
# The SDK's own 300+ MB Claude Code copy: left out, the server uses the Claude Code installed on the user's PC.
Remove-Item 'node_modules\@anthropic-ai\claude-agent-sdk-win32-x64' -Recurse -Force -ErrorAction SilentlyContinue
Pop-Location

# Node.js runtime (same official build that is installed on the build PC) and its license.
$node = (Get-Command node).Source
Copy-Item $node "$stage\runtime\node.exe"
$nodeLicense = Join-Path (Split-Path $node) 'LICENSE'
if (Test-Path $nodeLicense) { Copy-Item $nodeLicense "$stage\runtime\NODE-LICENSE.txt" }

Copy-Item (Join-Path $root 'licenses') $stage -Recurse
Copy-Item (Join-Path $root 'LICENSE') $stage -ErrorAction SilentlyContinue
Copy-Item (Join-Path $root 'README.md'), (Join-Path $root 'README.zh-TW.md') $stage -ErrorAction SilentlyContinue

$zip = Join-Path $dist 'RemoteDeck-Windows.zip'
Remove-Item $zip -ErrorAction SilentlyContinue
Compress-Archive -Path (Join-Path $stage '*') -DestinationPath $zip -CompressionLevel Optimal
Remove-Item $stage -Recurse -Force
Write-Host 'dist ready:'; Get-ChildItem $dist | Format-Table Name, Length
