package app.remotedeck.ui

import app.remotedeck.Lang
import app.remotedeck.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import app.remotedeck.AgentState
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.saveable.rememberSaveable
import app.remotedeck.AppState
import app.remotedeck.R
import app.remotedeck.BuildConfig

@Composable
fun deckFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Accent, unfocusedBorderColor = Line, cursorColor = Accent,
    focusedLabelColor = Accent, unfocusedLabelColor = Muted, focusedContainerColor = Panel, unfocusedContainerColor = Panel,
)

@Composable
fun SetupScreen(state: AppState) {
    var host by remember { mutableStateOf(state.host.ifBlank { "100." }) }
    var token by remember { mutableStateOf(state.token) }
    var busy by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) { state.message?.let { snackbar.showSnackbar(it); state.message = null } }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }, containerColor = Ink) { p ->
        Column(
            Modifier.padding(p).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp).widthIn(max = 520.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(32.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.ic_nav_home, tint = Accent, size = 28)
                Spacer(Modifier.width(12.dp))
                Text("REMOTEDECK", style = MaterialTheme.typography.headlineMedium, color = Text1, letterSpacing = 2.sp)
            }
            Text(tr("在電腦上裝好 RemoteDeck 伺服器後，會出現一個配對 QR code，用下面的按鈕掃描。", "Open RemoteDeck on your PC. It shows a pairing QR code: scan it with the button below."), color = Muted)
            val scan = androidx.activity.compose.rememberLauncherForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r ->
                r.contents?.let { busy = true; state.pairFromLink(it) { busy = false } }
            }
            PrimaryButton(tr("掃描配對", "Scan to pair"), enabled = !busy, modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
                scan.launch(com.journeyapps.barcodescanner.ScanOptions()
                    .setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                    .setPrompt(tr("對準電腦上 RemoteDeck 視窗的 QR code", "Point at the QR code in the RemoteDeck window on your PC"))
                    .setBeepEnabled(false).setOrientationLocked(false))
            })
            Text(tr("或手動輸入", "Or enter manually"), color = Muted, style = MaterialTheme.typography.labelMedium)
            OutlinedTextField(
                value = host, onValueChange = { host = it.trim() }, singleLine = true, shape = ChamferM, colors = deckFieldColors(),
                label = { Text(tr("電腦位址", "PC address")) }, placeholder = { Text("100.x.y.z") },
                textStyle = Readout, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = token, onValueChange = { token = it.trim() }, singleLine = true, shape = ChamferM, colors = deckFieldColors(),
                label = { Text(tr("連線碼", "Code")) }, visualTransformation = PasswordVisualTransformation(), textStyle = Readout, modifier = Modifier.fillMaxWidth(),
            )
            GhostButton(
                if (busy) tr("連線中…", "Connecting…") else tr("連線", "Connect"), onClick = { busy = true; state.saveConnection(host, token) { busy = false } },
                enabled = !busy && host.length > 4 && token.isNotBlank(), modifier = Modifier.fillMaxWidth().height(52.dp),
            )
            Text(tr("手機和電腦都要開著 Tailscale，並登入同一個帳號。", "Both the phone and the PC need Tailscale on, signed in to the same account."), color = Muted, style = MaterialTheme.typography.bodySmall)
            TailscaleBatteryHint()
        }
    }
}

/** Main menu: what needs you, recent chats, quick actions, PC health. Tablet: two columns. */
@Composable
fun HomeScreen(state: AppState, onAgent: (backend: String) -> Unit) {
    val s = state.status
    val ctx = LocalContext.current
    var askSleep by remember { mutableStateOf(false) }
    if (askSleep) AlertDialog(
        onDismissRequest = { askSleep = false }, containerColor = PanelHi, shape = ChamferL,
        title = { Text(tr("讓電腦休眠？", "Hibernate the PC?")) },
        // Relay is checked right here (not in the background): this is the moment it matters.
        text = {
            LaunchedEffect(Unit) { state.checkRelay(force = true) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (state.relay != null) tr("休眠後用「喚醒電腦」叫醒（約 30 秒～1 分鐘），在外面也可以（透過家裡的中繼手機）。打開的程式都會保留。", "Wake it later with Wake PC (30 s to 1 min), even away from home through your relay phone. Open programs are kept.") else tr("休眠後用「喚醒電腦」叫醒，但手機必須在家裡 Wi-Fi。在外面要喚醒，先把一支舊手機設成家中喚醒中繼。", "Wake it later with Wake PC, but only from home Wi-Fi. To wake it from anywhere, set up an old phone as a home wake relay."), color = Muted)
                if (state.relay != null && state.relayOnline == false) Text(tr("家裡的中繼手機現在連不到：休眠後在外面會叫不醒電腦。", "The home relay phone can't be reached: you won't be able to wake the PC from outside."), color = Danger, fontWeight = FontWeight.Bold)
                else if (state.relay != null && !state.relayReady) Text(tr("中繼手機還沒拿到喚醒資訊，休眠後可能叫不醒。", "The relay phone doesn't have the wake info yet, so waking may fail."), color = Warn)
            }
        },
        confirmButton = { PrimaryButton(tr("休眠", "Hibernate"), onClick = { askSleep = false; state.sleep() }, colors = listOf(Blue, Violet)) },
        dismissButton = { TextButton(onClick = { askSleep = false }) { Text(tr("取消", "Cancel"), color = Muted) } },
    )
    // Load chat lists once so "recent" has something to show (cheap: one request per backend).
    LaunchedEffect(state.online) {
        if (state.online) state.agents.values.forEach { if (it.sessions.isEmpty()) state.refreshSessions(it) }
    }

    val header: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(tr("REMOTEDECK // 主選單", "REMOTEDECK // HOME"), style = MaterialTheme.typography.labelSmall, color = Accent.copy(alpha = 0.8f), letterSpacing = 1.5.sp)
                GradientTitle(s?.host ?: tr("電腦", "PC"))
            }
            LinkToggle(state)
        }
    }
    // New version on GitHub (the PC checks once a day; the phone itself never asks). Tap to download.
    val update: @Composable () -> Unit = {
        val l = s?.latest
        val appOld = l != null && app.remotedeck.newerVersion(l.version, BuildConfig.VERSION_NAME)
        val pcOld = l != null && s.pcVersion.isNotBlank() && app.remotedeck.newerVersion(l.version, s.pcVersion)
        var hide by rememberSaveable(l?.version) { mutableStateOf(false) }
        if (l != null && (appOld || pcOld) && !hide) Panel(accent = Lime) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("有新版本 v${l.version}", "New version v${l.version}"), color = Lime, fontWeight = FontWeight.SemiBold)
                    Text(
                        when {
                            appOld && pcOld -> tr("手機 App 和電腦端都可以更新。", "Update both this app and the PC.")
                            appOld -> tr("這支手機的 App 可以更新。", "This app can be updated.")
                            else -> tr("電腦端可以更新：從工作列圖示結束 RemoteDeck，解壓縮新版覆蓋舊資料夾。", "Update the PC: quit RemoteDeck from the tray and unzip the new version over the old folder.")
                        },
                        color = Muted, style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("✕", color = Muted, modifier = Modifier.clip(BtnShape).clickable { hide = true }.padding(8.dp))
            }
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (appOld && l.apk.isNotBlank()) PrimaryButton(tr("下載 App", "Download app"), onClick = { runCatching { uri.openUri(l.apk) } }, colors = listOf(Lime))
                GhostButton(tr("更新內容", "What's new"), onClick = { runCatching { uri.openUri(l.url) } }, color = Lime)
            }
        }
    }
    val wake: @Composable () -> Unit = {
        if (!state.online && !state.paused) Panel(highlight = true) {
            Text(tr("連不上電腦", "Can't reach the PC"), fontWeight = FontWeight.SemiBold, color = Signal)
            // Tell which side is broken (user: away from home it said relay and PC offline, and Tailscale showed a
            // DNS error). Both addresses are IPs, so a DNS error comes from this phone's Tailscale, not from home.
            LaunchedEffect(Unit) { state.checkRelay(force = true) }
            val tsIp = remember(state.relayChecked) { app.remotedeck.tailscaleIp() }
            val ctx = LocalContext.current
            val diag = when {
                tsIp == null -> tr("這支手機的 Tailscale 沒有連線。打開 Tailscale 按連線，再回來重試。",
                    "Tailscale isn't connected on this phone. Open Tailscale, connect, then try again.")
                state.relay != null && state.relayOnline == false -> tr("Tailscale 有開，但家裡的電腦和中繼手機都沒回應，多半是這支手機的 Tailscale 其實沒連通。Tailscale 裡有 DNS 或連線警告時，把它關掉再打開；學校網路可能擋 Tailscale，換行動網路試試。",
                    "Tailscale is on, but neither the PC nor the relay phone answers, so this phone's Tailscale is probably not really through. If Tailscale shows a DNS or connection warning, turn it off and on again; school networks may block it, so try mobile data.")
                else -> null
            }
            if (diag != null) {
                Text(diag, color = Danger, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                GhostButton(tr("打開 Tailscale", "Open Tailscale"), onClick = {
                    ctx.packageManager.getLaunchIntentForPackage("com.tailscale.ipn")?.let { i -> runCatching { ctx.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                }, modifier = Modifier.fillMaxWidth())
            }
            Text(tr("可能在休眠、伺服器還沒啟動，或手機 Tailscale 沒連線。電腦重新開機後約一分鐘會自動連回。", "It may be asleep, RemoteDeck may not be running yet, or Tailscale is off on this phone. After a restart it reconnects in about a minute."), color = Muted, style = MaterialTheme.typography.bodyMedium)
            TailscaleBatteryHint()
            Text(
                when {
                    state.wol == null -> tr("電腦醒著時先連線一次，App 才會記住喚醒資訊。", "Connect once while the PC is awake so the app learns how to wake it.")
                    state.relay != null -> tr("按「喚醒電腦」會透過家裡的中繼手機叫醒電腦，在外面也可以。電腦要插網路線。", "Wake PC goes through your home relay phone, so it works from anywhere. The PC needs a network cable.")
                    else -> tr("按「喚醒電腦」時手機要連家裡 Wi-Fi，電腦要插網路線。", "Wake PC needs this phone on home Wi-Fi and the PC on a network cable.")
                },
                color = Muted, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    val pending: @Composable () -> Unit = {
        val waiting = state.agents.values.filter { (state.pendingCount[it.backend] ?: 0) > 0 }
        if (waiting.isNotEmpty()) Panel(highlight = true) {
            SectionTitle(tr("等你回覆", "Waiting for you"), color = Signal)
            waiting.forEach { ag ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Glyph(agentIcon(ag.backend), tint = agentColor(ag.backend), size = 22)
                    Spacer(Modifier.width(12.dp))
                    Text(tr("${agentName(ag.backend)} 有 ${state.pendingCount[ag.backend]} 個問題", "${agentName(ag.backend)} has ${state.pendingCount[ag.backend]} question(s)"), color = Text1, modifier = Modifier.weight(1f))
                    GhostButton(tr("前往", "Go"), onClick = { onAgent(ag.backend) }, color = Signal)
                }
            }
        }
    }
    val actions: @Composable () -> Unit = {
        Panel(accent = Magenta) {
            SectionTitle(tr("電源", "Power"), color = Magenta, index = "01")
            // User's list: wake (WoL via the home relay) and hibernate. 點亮螢幕 removed once remote wake worked (user asked).
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionTile(tr("喚醒電腦", "Wake PC"), R.drawable.ic_power, Accent, Modifier.weight(1f), enabled = state.wol != null || state.relay != null, lit = !state.online && (state.wol != null || state.relay != null)) { state.wakeOnLan() }
                ActionTile(tr("休眠", "Hibernate"), R.drawable.ic_moon, Violet, Modifier.weight(1f), state.online) { askSleep = true }
            }
            RelayStatus(state)
        }
    }
    // hardware / footer take a modifier: on tablets the last panel of each column stretches so both columns end level.
    val hardware: @Composable (Modifier) -> Unit = { m ->
        if (s != null) Panel(m, accent = Accent) {
            SectionTitle(tr("硬體", "Hardware"), color = Accent, index = "02")
            Meter("CPU", Accent, s.cpu / 100f, "${s.cpu}%")
            Meter(tr("記憶體", "Memory"), Violet, s.ramUsedMB.toFloat() / s.ramTotalMB.coerceAtLeast(1), "%.1f / %.0f GB".format(s.ramUsedMB / 1024f, s.ramTotalMB / 1024f))
            s.gpu?.let { g ->
                Meter("GPU", Blue, g.util / 100f, "${g.util}%  ${g.tempC}°C")
                Meter(tr("顯示記憶體", "GPU memory"), Coral, g.memUsedMB.toFloat() / g.memTotalMB.coerceAtLeast(1), "%.1f / %.0f GB".format(g.memUsedMB / 1024f, g.memTotalMB / 1024f))
            }
        }
    }
    val models: @Composable () -> Unit = {
        if (s != null && s.models.isNotEmpty()) Panel(accent = Blue) {
            SectionTitle(tr("本機模型", "Local models"), color = Blue, index = "04")
            s.models.forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    StatusDot(m.running)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(m.name, color = Text1)
                        Text(if (m.running) tr("執行中 · :${m.port}", "Running · :${m.port}") else tr("已關閉", "Off"), color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    if (m.running) GhostButton(tr("關閉", "Off"), onClick = { state.stopModel(m.id) }, color = Danger)
                    else PrimaryButton(tr("啟動", "Start"), onClick = { state.startModel(m.id) }, colors = listOf(Lime, Accent))
                }
            }
            Text(tr("一次只開一個本機模型比較不會記憶體不夠。開了之後，在 OpenCode 選這個模型就會用它。", "Run one local model at a time to save memory. Once it is running, pick it in OpenCode."), color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    // Recent chats from both AI tools: one tap jumps into the conversation. Fills the tablet's right column too.
    val recent: @Composable () -> Unit = {
        val shown = state.agents.values.filter { state.toolShown(it.backend) }
        LaunchedEffect(shown.size) { shown.filter { it.sessions.isEmpty() }.forEach { state.refreshSessions(it) } }
        val list = shown.flatMap { ag -> ag.sessions.map { ag to it } }.sortedByDescending { it.second.updated }.take(5)
        if (list.isNotEmpty()) Panel(accent = Violet) {
            SectionTitle(tr("最近的對話", "Recent chats"), color = Violet, index = "03")
            list.forEach { (ag, se) ->
                Row(
                    Modifier.fillMaxWidth().clip(BtnShape).clickable { state.openSession(ag, se.id); onAgent(ag.backend) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(agentIcon(ag.backend), tint = agentColor(ag.backend), size = 18)
                    Spacer(Modifier.width(10.dp))
                    Text(se.title, color = Text1, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (se.busy) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp, color = Accent)
                    else if (se.updated > 0) Text(recentFmt.format(java.util.Date(se.updated)), color = Muted, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    // Home wake relay: its own panel (user: keep it apart from the settings list).
    val relayPanel: @Composable (Modifier) -> Unit = { m ->
        Panel(m, accent = Lime) {
            SectionTitle(tr("家中喚醒中繼", "Home wake relay"), color = Lime, index = "05")
            Text(tr("舊手機留在家裡 Wi-Fi、開 Tailscale、插牆上的充電器，在外面也能喚醒電腦。不要插在電腦上充電：電腦休眠時 USB 不供電，中繼會跟著進入省電而斷線。",
                "Leave an old phone at home on Wi-Fi with Tailscale on and plugged into a wall charger, and you can wake the PC from anywhere. Don't charge it from the PC: its USB has no power while the PC sleeps, and the relay drops into battery saving."), color = Muted, style = MaterialTheme.typography.bodySmall)
            SettingRow(tr("這台當中繼", "Use this phone as relay"), "", if (state.relayMode) Lime else Muted, action = if (state.relayMode) tr("已開啟", "On") else tr("關閉", "Off")) { state.toggleRelayMode(!state.relayMode) }
            HorizontalDivider(color = Line)
            SettingRow(tr("目前的中繼", "Current relay"), "", Muted, value2 = state.relay?.let { it.name.ifBlank { it.addr.substringBefore(':') } } ?: tr("還沒有", "None yet")) {}
            if (state.relayMode) {
                // Found by the user: the relay charged from the PC's USB, lost power when the PC slept, and Android's
                // battery saving (Doze) then cut its network. Show charging and the battery exemption right here.
                val ctx = LocalContext.current
                var tick by remember { mutableStateOf(0) }
                LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2000); tick++ } } // local checks only, no network
                val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
                val exempt = remember(tick) { pm.isIgnoringBatteryOptimizations(ctx.packageName) }
                val charging = remember(tick) { (ctx.getSystemService(android.content.Context.BATTERY_SERVICE) as android.os.BatteryManager).isCharging }
                HorizontalDivider(color = Line)
                SettingRow(tr("充電", "Charging"), "", if (charging) Lime else Warn, value2 = if (charging) tr("充電中", "Charging") else tr("沒在充電", "Not charging")) {}
                HorizontalDivider(color = Line)
                SettingRow(tr("RemoteDeck 省電限制", "RemoteDeck battery saving"), "", if (exempt) Lime else Danger,
                    action = if (exempt) tr("不受限制", "Unrestricted") else tr("解除", "Turn off")) {
                    if (!exempt) runCatching {
                        ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:${ctx.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                if (!exempt) Text(tr("沒解除的話，中繼沒插電時手機省電會停掉它。", "Without this, battery saving stops the relay whenever it's unplugged."), color = Danger, style = MaterialTheme.typography.bodySmall)
                TailscaleBatteryHint()
            }
        }
    }
    val footer: @Composable (Modifier) -> Unit = { m ->
        Panel(m, accent = Warn) {
            SectionTitle(tr("設定", "Settings"), color = Warn, index = "06")
            val ctx = LocalContext.current
            val rows = mutableListOf<@Composable () -> Unit>()
            rows += { SettingRow(tr("語言", "Language"), "", Accent, action = if (Lang.zh) "繁體中文" else "English") { Lang.set(ctx, !Lang.zh) } }
            // Which AI tools get a tab. A tool the PC does not have is always hidden.
            listOf("opencode" to "OpenCode", "codex" to "Codex", "claude" to "Claude").filter { it.first in state.backends }.forEach { (b, name) ->
                val on = b !in state.hidden
                rows += { SettingRow(tr("顯示 $name", "Show $name"), "", if (on) Accent else Muted, action = if (on) tr("顯示", "Shown") else tr("隱藏", "Hidden")) { state.setShown(b, !on) } }
            }
            rows += { SettingRow(tr("連線的電腦", "Connected PC"), s?.host ?: tr("已儲存", "Saved"), Violet, action = tr("更換", "Change")) { state.forget() } }
            rows += { SettingRow(tr("版本", "Version"), "", Muted, value2 = "v${BuildConfig.VERSION_NAME}") {} }
            rows.forEachIndexed { i, r -> if (i > 0) HorizontalDivider(color = Line); r() }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 720.dp) {
            // One scroll for the page; the two columns share the taller one's height and their last panels stretch
            // to fill it, so left and right always end at the same line (user: avoid one side long, one short).
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                header(); update()
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(14.dp)) { wake(); pending(); actions(); models(); hardware(Modifier); relayPanel(Modifier.weight(1f)) }
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(14.dp)) { recent(); footer(Modifier.weight(1f)) }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                header(); update(); wake(); pending(); actions(); recent(); hardware(Modifier); models(); relayPanel(Modifier); footer(Modifier)
            }
        }
    }
}

private val homeTime = java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.TAIWAN)
fun agentIcon(backend: String) = when (backend) { "claude" -> R.drawable.ic_nav_claude; "codex" -> R.drawable.ic_nav_codex; else -> R.drawable.ic_nav_opencode }
/**
 * Home wake relay at a glance: is there an old phone at home that can wake the PC from outside?
 * Checked straight from this phone over Tailscale once a minute, so it stays true while the PC sleeps.
 */
@Composable
private fun RelayStatus(state: AppState) {
    val r = state.relay
    LaunchedEffect(r?.addr) { state.checkRelay(force = true) }
    val (dot, title, detail) = when {
        r == null -> Triple(Muted, tr("沒有中繼手機", "No relay phone"), tr("在外面無法喚醒電腦。把舊手機設成「家中喚醒中繼」就可以。", "You can't wake the PC from outside. Set up an old phone as a home wake relay."))
        state.relayOnline == null -> Triple(Muted, tr("中繼確認中…", "Checking relay…"), r.name.ifBlank { tr("家裡的中繼手機", "Home relay phone") })
        state.relayOnline == true && state.relayReady -> Triple(Lime, tr("中繼在線", "Relay online"), r.name.ifBlank { tr("家裡的中繼手機", "Home relay phone") }.let { n -> tr("$n，在外面也能喚醒電腦", "$n can wake the PC from anywhere") })
        state.relayOnline == true -> Triple(Warn, tr("中繼在線，但還不能喚醒", "Relay online, but it can't wake the PC yet"), tr("電腦醒著時，中繼會自動取得喚醒資訊（最多 10 分鐘）", "The relay picks up the wake info while the PC is awake (within 10 minutes)"))
        else -> Triple(Danger, tr("中繼離線", "Relay offline"), r.name.ifBlank { tr("家裡的中繼手機", "Home relay phone") }.let { n -> tr("${n}沒回應：確認它開著、連家裡 Wi-Fi、Tailscale 已連線", "$n is not answering: check it is on, on home Wi-Fi, with Tailscale connected") })
    }
    val ago = if (state.relayChecked > 0) ((System.currentTimeMillis() - state.relayChecked) / 60_000).let { if (it < 1) tr("剛剛確認", "Just checked") else tr("$it 分鐘前確認", "Checked $it min ago") } else ""
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // Not tappable: users read a tap that briefly showed 離線 as "it disconnected the relay". Checks run by themselves.
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
    ) {
        Box(Modifier.size(10.dp).background(dot, DotShape))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = if (dot == Muted) Text1 else dot, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (ago.isNotEmpty()) Text(ago, color = Muted, style = MaterialTheme.typography.labelSmall)
    }
}

fun agentName(backend: String) = when (backend) { "claude" -> "Claude"; "codex" -> "Codex"; else -> "OpenCode" }

/** One button: shows the link state and toggles pause. Pausing keeps the address and code (no logout). */
@Composable
private fun LinkToggle(state: AppState) {
    val (c, text) = when {
        state.autoPaused -> Warn to tr("閒置暫停", "Idle pause")
        state.paused -> Warn to tr("已暫停", "Paused")
        state.online -> Accent to tr("連線中", "Online")
        else -> Danger to tr("離線", "Offline")
    }
    Row(
        Modifier.padding(5.dp).doubleFrame(c, gap = 5.dp).neonGlow(c, BtnShape, radius = 10.dp, alpha = 0.6f).clip(BtnShape)
            .background(Brush.horizontalGradient(listOf(c.copy(alpha = 0.14f), gradPartner(c).copy(alpha = 0.05f))), BtnShape).border(1.5.dp, hGrad(c), BtnShape)
            .clickable { state.pauseConnection(!state.paused) }.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.paused) Glyph(R.drawable.ic_pause, tint = c, size = 14)
        else Box(Modifier.size(8.dp).background(c, DotShape))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelMedium.copy(shadow = neonShadow(c, 10f)), color = c)
    }
}

@Composable
// One line of a settings list: label (+ small note) on the left; a tappable action, or plain value2 text, on the right.
private fun SettingRow(label: String, value: String, color: Color, action: String? = null, value2: String? = null, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Text1)
            if (value.isNotBlank()) Text(value, color = Muted, style = MaterialTheme.typography.labelSmall)
        }
        if (value2 != null) { Text(value2, color = Muted, style = MaterialTheme.typography.labelMedium); return@Row }
        Text(
            action ?: value, color = color, style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.clip(BtnShape).border(1.dp, hGrad(color, 0.85f), BtnShape)
                .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
// lit = drawn in color; enabled = tappable. 喚醒電腦 stays tappable but dim while the PC is awake (tap explains why).
private fun ActionTile(label: String, icon: Int, color: Color, modifier: Modifier, enabled: Boolean, lit: Boolean = enabled, onClick: () -> Unit) {
    Column(
        modifier.heightIn(min = 76.dp).then(if (lit) Modifier.neonGlow(color) else Modifier).clip(ChamferM)
            .then(if (lit) Modifier.background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.14f), gradPartner(color).copy(alpha = 0.05f))), ChamferM) else Modifier.background(Panel, ChamferM))
            .then(if (lit) Modifier.border(1.5.dp, hGrad(color), ChamferM) else Modifier.border(1.5.dp, Line, ChamferM))
            .clickable(enabled = enabled, onClick = onClick).padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Glyph(icon, tint = if (lit) color else Muted, size = 22)
        Text(label, color = if (lit) Text1 else Muted, maxLines = 1,
            style = MaterialTheme.typography.bodySmall.copy(shadow = if (lit) neonShadow(color, 12f) else null))
    }
}

@Composable
fun StatusDot(on: Boolean) {
    Box(Modifier.size(8.dp).background(if (on) Accent else Danger, DotShape))
}

@Composable
private fun Meter(label: String, color: Color, frac: Float, value: String) {
    val f = frac.coerceIn(0f, 1f)
    val c: Color = when { f > 0.9f -> Rose; f > 0.75f -> Warn; else -> color }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(label, Modifier.weight(1f), color = Text1, style = MaterialTheme.typography.bodyMedium)
            Text(value, style = Readout, color = if (f > 0.75f) c else Text1)
        }
        // Segmented bar: 24 cells, reads like an instrument rather than a progress spinner.
        Row(Modifier.fillMaxWidth().height(6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            val cells = 24
            val lit = (f * cells).let { if (it > 0f && it < 1f) 1 else it.toInt() }
            repeat(cells) { i -> Box(Modifier.weight(1f).fillMaxHeight().background(if (i < lit) c else Line)) }
        }
    }
}

/** Opens Moonlight (watch and control the PC at 60 fps); sends to the Play Store if it isn't installed. */
fun openMoonlight(ctx: android.content.Context) {
    val i = ctx.packageManager.getLaunchIntentForPackage("com.limelight")
        ?: android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://play.google.com/store/apps/details?id=com.limelight"))
    ctx.startActivity(i)
}

private val recentFmt = java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.US)

/**
 * Phones (Samsung especially) put Tailscale to sleep to save battery, which silently cuts the link to the PC and the
 * relay. Found by the user: their phone showed "relay offline" until Tailscale's battery limit was turned off.
 * The button opens Tailscale's own App info page, where Battery → Unrestricted is one tap away.
 */
@Composable
fun TailscaleBatteryHint() {
    val ctx = LocalContext.current
    Text(
        tr("如果常常斷線：到 Tailscale 的「應用程式資訊 → 電池」改成「不受限制」，不然手機省電時會把它關掉。",
            "Keeps disconnecting? In Tailscale's App info → Battery, choose Unrestricted, or the phone shuts it down to save power."),
        color = Muted, style = MaterialTheme.typography.bodySmall,
    )
    GhostButton(tr("打開 Tailscale 設定", "Open Tailscale settings"), onClick = {
        val i = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:com.tailscale.ipn"))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(i) }
    }, modifier = Modifier.fillMaxWidth())
}
