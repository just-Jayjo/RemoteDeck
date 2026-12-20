@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package app.remotedeck.ui

import app.remotedeck.Lang
import app.remotedeck.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
import app.remotedeck.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.remotedeck.*
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.clip
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun AgentScreen(state: AppState, agent: AgentState, title: String, wide: Boolean) {
    LaunchedEffect(agent.backend, state.api) { state.refreshSessions(agent) }
    var showNew by remember { mutableStateOf(false) }
    if (showNew) NewSessionDialog(state, agent) { showNew = false }

    if (wide) {
        // Tablet: the chat list can be folded away (user asked) with the sidebar button at the chat's top-left.
        var listOpen by rememberSaveable { mutableStateOf(true) }
        val toggle = { listOpen = !listOpen }
        Row(Modifier.fillMaxSize()) {
            androidx.compose.animation.AnimatedVisibility(
                visible = listOpen,
                enter = androidx.compose.animation.expandHorizontally(), exit = androidx.compose.animation.shrinkHorizontally(),
            ) {
                Row {
                    SessionList(state, agent, title, Modifier.width(400.dp).fillMaxHeight()) { showNew = true }
                    VerticalDivider(color = Line)
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (agent.currentId != null) ChatView(state, agent, showBack = false, listOpen = listOpen, onToggleList = toggle)
                else if (listOpen) Text(tr("選一個對話，或按「新對話」", "Pick a chat, or tap New chat"), Modifier.align(Alignment.Center), color = Muted)
                else IconButton(onClick = toggle, modifier = Modifier.padding(4.dp).size(56.dp)) { Glyph(R.drawable.ic_sidebar, tint = Muted, size = 32) }
            }
        }
    } else {
        if (agent.currentId != null) ChatView(state, agent, showBack = true)
        else SessionList(state, agent, title, Modifier.fillMaxSize()) { showNew = true }
    }
}

private val timeFmt = SimpleDateFormat("M/d HH:mm", Locale.TAIWAN)

@Composable
private fun SessionList(state: AppState, agent: AgentState, title: String, modifier: Modifier, onCollapse: (() -> Unit)? = null, onNew: () -> Unit) {
    val ac = agentColor(agent.backend)
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val pinned = state.pins[agent.backend].orEmpty()
    var toDelete by remember { mutableStateOf<Session?>(null) }
    var menuFor by remember { mutableStateOf<Session?>(null) }
    var toRename by remember { mutableStateOf<Session?>(null) }
    menuFor?.let { s ->
        AlertDialog(
            onDismissRequest = { menuFor = null }, containerColor = PanelHi, shape = ChamferL,
            title = { Text(s.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    GhostButton(tr("重新命名", "Rename"), onClick = { toRename = s; menuFor = null }, color = ac, modifier = Modifier.fillMaxWidth())
                    GhostButton(tr("刪除", "Delete"), onClick = { toDelete = s; menuFor = null }, color = Danger, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { menuFor = null }) { Text(tr("取消", "Cancel"), color = Muted) } },
        )
    }
    toRename?.let { s -> RenameDialog(s.title, ac, onDismiss = { toRename = null }) { state.rename(agent, s.id, it); toRename = null } }
    toDelete?.let { s ->
        AlertDialog(
            onDismissRequest = { toDelete = null }, containerColor = PanelHi, shape = ChamferL,
            title = { Text(tr("刪除這段對話？", "Delete this chat?"), style = MaterialTheme.typography.titleLarge) },
            text = { Text(tr("「${s.title}」會從電腦上永久刪除，無法復原。", "\"${s.title}\" will be deleted from the PC for good. This cannot be undone."), color = Text1) },
            confirmButton = { PrimaryButton(tr("刪除", "Delete"), onClick = { state.deleteSession(agent, s.id); toDelete = null }, colors = listOf(Danger)) },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text(tr("取消", "Cancel"), color = Muted) } },
        )
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp, 8.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(agentIcon(agent.backend), tint = ac, size = 22)
            Spacer(Modifier.width(10.dp))
            GradientTitle(title, colors = listOf(ac, Text1), size = 22, modifier = Modifier.weight(1f))
            IconButton(onClick = { searching = !searching; if (!searching) query = "" }) { Glyph(if (searching) R.drawable.ic_x else R.drawable.ic_search, tint = if (searching) ac else Muted) }
            // Tablet only: fold the list away (the same button at the chat's top-left brings it back).
            IconButton(onClick = { state.refreshSessions(agent) }) { Glyph(R.drawable.ic_refresh, tint = Muted) }
            // One border, light tint inside, nothing else (user: the framed neon version had too many layers).
            Row(
                Modifier.clip(ChamferS).background(ac.copy(alpha = 0.12f)).border(1.5.dp, ac, ChamferS).clickable(onClick = onNew).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(R.drawable.ic_plus, tint = ac, size = 16)
                Spacer(Modifier.width(5.dp))
                Text(tr("新對話", "New chat"), color = ac, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.width(6.dp))
        }
        if (searching) {
            // Opening search puts the cursor in the box right away (keyboard comes up), ready to type a name.
            val focus = remember { androidx.compose.ui.focus.FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true, shape = ChamferM, colors = deckFieldColors(),
                placeholder = { Text(tr("搜尋對話名稱", "Search chats")) }, leadingIcon = { Glyph(R.drawable.ic_search, tint = Muted, size = 18) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                    .focusRequester(focus),
            )
        }
        if (agent.loading && agent.sessions.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth(), color = ac, trackColor = Line)
        val waiting = remember(agent.pending) { agent.pending.map { it.sessionId }.toSet() }
        val q = query.trim()
        // Recomputed only when the list, the search text or the pins change (not on every recomposition).
        val shown = remember(agent.sessions, q, pinned) {
            agent.sessions.filter { q.isEmpty() || it.title.contains(q, true) || it.cwd.contains(q, true) }
                .sortedByDescending { it.id in pinned } // pinned first; stable sort keeps newest-first inside each group
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (q.isNotEmpty() && shown.isEmpty()) item { Text(tr("找不到「$q」", "No chats match \"$q\""), color = Muted, modifier = Modifier.padding(16.dp)) }
            items(shown, key = { it.id }) { s ->
                val isPinned = s.id in pinned
                val selected = s.id == agent.currentId
                Column(
                    Modifier.fillMaxWidth()
                        .background(if (selected) PanelHi.copy(alpha = 0.9f) else if (isPinned) ac.copy(alpha = 0.06f) else Color.Transparent)
                        .drawBehind { if (selected) drawRect(agentColor(agent.backend), size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) }
                        .combinedClickable(onClick = { state.openSession(agent, s.id) }, onLongClick = { menuFor = s })
                        .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (s.busy) { CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp, color = Accent); Spacer(Modifier.width(8.dp)) }
                        if (s.id in waiting) { Box(Modifier.size(8.dp).background(Signal, DotShape)); Spacer(Modifier.width(8.dp)) }
                        Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), color = Text1)
                        IconButton(onClick = { state.togglePin(agent, s.id) }, modifier = Modifier.size(32.dp)) {
                            Glyph(R.drawable.ic_pin, tint = if (isPinned) ac else Muted.copy(alpha = 0.45f), size = 16)
                        }
                    }
                    Text(
                        listOfNotNull(if (s.updated > 0) timeFmt.format(Date(s.updated)) else null, s.cwd.substringAfterLast('\\').ifBlank { null }).joinToString("　"),
                        color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                    )
                }
                HorizontalDivider(color = Line)
            }
        }
    }
}

@Composable
private fun ChatView(state: AppState, agent: AgentState, showBack: Boolean, listOpen: Boolean = true, onToggleList: (() -> Unit)? = null) {
    val session = agent.current
    val listState = rememberLazyListState()
    var input by rememberSaveable(agent.currentId) { mutableStateOf("") }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var attached by remember(agent.currentId) { mutableStateOf<List<Attachment>>(emptyList()) }
    // System photo picker: no storage permission needed. Up to 6 images per message.
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(6),
    ) { uris -> scope.launch { attached = (attached + uris.mapNotNull { loadAttachment(ctx, it) }).take(6) } }
    // Any file (PDF, Word, zip…): sent as-is, the AI opens it on the PC.
    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> scope.launch {
        val got = uris.map { loadFileAttachment(ctx, it) }
        attached = (attached + got.mapNotNull { it.first }).take(6)
        got.firstNotNullOfOrNull { it.second }?.let { state.message = it }
    } }
    var plusOpen by remember { mutableStateOf(false) }
    var skillsOpen by remember { mutableStateOf(false) }
    val canSend = (input.isNotBlank() || attached.isNotEmpty()) && !agent.sending
    fun doSend() {
        if (!canSend) return
        state.send(agent, input.trim(), attached) { t, imgs -> if (input.isBlank()) input = t; if (attached.isEmpty()) attached = imgs }
        input = ""; attached = emptyList()
    }
    val count = agent.messages.size + agent.pending.size
    LaunchedEffect(count) { if (count > 0) listState.animateScrollToItem(count - 1) }
    LaunchedEffect(agent.currentId) { state.followChat(agent) }

    Column(Modifier.fillMaxSize()) {
        // Header
        Row(Modifier.fillMaxWidth().padding(4.dp, 4.dp, 8.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showBack) IconButton(onClick = { state.openSession(agent, null) }) { Glyph(R.drawable.ic_back, tint = agentColor(agent.backend), size = 24) }
            if (onToggleList != null) IconButton(onClick = onToggleList, modifier = Modifier.size(56.dp)) {
                Glyph(R.drawable.ic_sidebar, tint = if (listOpen) agentColor(agent.backend) else Muted, size = 32)
            }
            var renaming by remember { mutableStateOf(false) }
            if (renaming && session != null) RenameDialog(session.title, agentColor(agent.backend), onDismiss = { renaming = false }) { state.rename(agent, session.id, it); renaming = false }
            Column(Modifier.weight(1f).padding(start = if (showBack || onToggleList != null) 0.dp else 12.dp).clickable(enabled = session != null) { renaming = true }) {
                Text(session?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, color = Text1)
                Text(session?.cwd ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, style = MaterialTheme.typography.labelSmall)
            }
            UsageChip(state, agent)
        }
        HorizontalDivider(color = Line)
        if (agent.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = Line)

        LazyColumn(
            state = listState, modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(agent.messages, key = { it.id + it.parts.size }) { m -> MessageBubble(state, m) }
            items(agent.pending, key = { it.id }) { p -> PendingCard(state, p) }
        }

        // Composer
        if (attached.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp, 6.dp, 8.dp, 0.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            attached.forEach { a ->
                Box {
                    if (a.preview != null) androidx.compose.foundation.Image(a.preview, tr("要傳的圖片", "Images to send"), contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.size(64.dp).clip(ChamferS).border(1.dp, Line, ChamferS))
                    else Column(Modifier.size(width = 120.dp, height = 64.dp).clip(ChamferS).border(1.dp, Line, ChamferS).background(PanelHi).padding(8.dp)) {
                        Glyph(R.drawable.ic_file, tint = agentColor(agent.backend), size = 18)
                        Text(a.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = Text1)
                    }
                    Box(Modifier.align(Alignment.TopEnd).size(22.dp).background(Ink.copy(alpha = 0.8f), DotShape).clickable { attached = attached - a }, contentAlignment = Alignment.Center) {
                        Glyph(R.drawable.ic_x, tint = Text1, size = 14)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom) {
            IconButton(onClick = { state.loadOptions(agent); state.loadModels(agent); plusOpen = true }, modifier = Modifier.size(48.dp)) {
                Glyph(R.drawable.ic_plus, tint = agentColor(agent.backend), size = 26)
            }
            OutlinedTextField(
                value = input, onValueChange = { input = it },
                // Hardware keyboard: Enter sends, Shift+Enter is a new line, Esc goes back to the list.
                modifier = Modifier.weight(1f).heightIn(max = 180.dp).onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when {
                        e.key == Key.Enter && !e.isShiftPressed -> {
                            doSend()
                            true
                        }
                        e.key == Key.Escape && showBack -> { state.openSession(agent, null); true }
                        else -> false
                    }
                },
                placeholder = { Text(tr("輸入訊息…", "Message…"), color = Muted) }, maxLines = 6, shape = ChamferM, colors = deckFieldColors(),
            )
            Spacer(Modifier.width(8.dp))
            if (session?.busy == true && input.isBlank() && attached.isEmpty()) {
                // User: tap once = ask first; tap twice quickly = stop right away.
                var askStop by remember { mutableStateOf(false) }
                var lastTap by remember { mutableStateOf(0L) }
                var tapJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
                GhostButton(tr("停止", "Stop"), icon = R.drawable.ic_stop, color = Danger, modifier = Modifier.height(48.dp), onClick = {
                    val now = System.currentTimeMillis()
                    if (now - lastTap < 400) { tapJob?.cancel(); askStop = false; lastTap = 0L; state.interrupt(agent) }
                    else { lastTap = now; tapJob = scope.launch { kotlinx.coroutines.delay(400); askStop = true } }
                })
                if (askStop) AlertDialog(
                    onDismissRequest = { askStop = false }, containerColor = PanelHi, shape = ChamferL,
                    title = { Text(tr("停止這次回覆？", "Stop this reply?")) },
                    text = { Text(tr("AI 會停在目前這一步，已經做完的不會還原。", "The AI stops where it is. Work already done is not undone."), color = Muted) },
                    confirmButton = { PrimaryButton(tr("停止", "Stop"), onClick = { askStop = false; state.interrupt(agent) }, colors = listOf(Danger)) },
                    dismissButton = { TextButton(onClick = { askStop = false }) { Text(tr("取消", "Cancel"), color = Muted) } },
                )
            } else {
                // Small square send key (user: the old one took too much room on a phone).
                val sc = agentColor(agent.backend)
                Box(
                    Modifier.size(48.dp).clip(ChamferM).background(if (canSend) sc else PanelHi).border(1.dp, if (canSend) sc else Line, ChamferM)
                        .clickable(enabled = canSend) { doSend() },
                    contentAlignment = Alignment.Center,
                ) { Glyph(R.drawable.ic_send, tint = if (canSend) Ink else Muted, size = 20) }
            }
        }
    }
    if (plusOpen) PlusSheet(state, agent, onDismiss = { plusOpen = false },
        onPhoto = { plusOpen = false; picker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        onFile = { plusOpen = false; filePicker.launch(arrayOf("*/*")) },
        onSkills = { plusOpen = false; state.loadCommands(agent); skillsOpen = true })
    if (skillsOpen) SkillsSheet(state, agent, onDismiss = { skillsOpen = false }) { cmd -> skillsOpen = false; input = cmd.insert + input }
}

private fun tokensShort(n: Long) = when { n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1e6); n >= 1000 -> "${n / 1000}k"; else -> "$n" }

private fun pctColor(p: Int?, base: Color) = when { p == null -> base; p >= 85 -> Danger; p >= 65 -> Warn; else -> base }

@Composable
private fun Ring(pct: Int?, color: Color, size: Int = 14) {
    androidx.compose.foundation.Canvas(Modifier.size(size.dp)) {
        val st = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5.dp.toPx())
        drawArc(Line, 0f, 360f, false, style = st)
        if (pct != null) drawArc(color, -90f, 360f * (pct / 100f), false, style = st)
    }
}

@Composable
private fun UsageBar(label: String, pct: Int?, detail: String, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Text1, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(pct?.let { "$it%" } ?: "—", color = color, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
        LinearProgressIndicator(progress = { (pct ?: 0) / 100f }, modifier = Modifier.fillMaxWidth().height(8.dp).clip(ChamferS), color = color, trackColor = Line, drawStopIndicator = {})
        if (detail.isNotBlank()) Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

private val resetFmt = SimpleDateFormat("M/d HH:mm", Locale.TAIWAN)

/**
 * Top-right of a chat. Takes turns every few seconds between the chat's length (tokens, k/M, ring = share of
 * the limit) and the plan quota (percent of the fullest window). Tap for both as bars, plus Compact.
 */
@Composable
private fun UsageChip(state: AppState, agent: AgentState) {
    val session = agent.current ?: return
    val ac = agentColor(agent.backend)
    LaunchedEffect(agent.currentId, session.busy) { state.loadContext(agent); state.loadLimits(agent) }
    val c = agent.context
    val ctxPct = c?.max?.let { ((c.used * 100) / it).toInt().coerceIn(0, 100) }
    val top = agent.limits?.maxByOrNull { it.percent }
    var showQuota by remember { mutableStateOf(false) }
    LaunchedEffect(top != null) { showQuota = false; while (top != null) { kotlinx.coroutines.delay(4000); showQuota = !showQuota } }
    val quota = showQuota && top != null
    val pct = if (quota) top!!.percent else ctxPct
    val color = pctColor(pct, ac)
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.border(1.dp, color.copy(alpha = 0.5f), ChamferS).clickable { state.loadContext(agent); state.loadLimits(agent); open = true }.padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ring(pct, color)
        Spacer(Modifier.width(6.dp))
        androidx.compose.animation.AnimatedContent(quota, label = "usage") { q ->
            Text(
                if (q) "${top!!.percent}%" else c?.takeIf { it.used > 0 }?.let { tokensShort(it.used) } ?: "—",
                style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.SemiBold,
            )
        }
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false }, containerColor = PanelHi, shape = ChamferL,
        title = { Text(tr("用量", "Usage")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                UsageBar(
                    tr("對話長度", "Chat length"), ctxPct,
                    when {
                        c == null -> tr("讀取中…", "Loading…")
                        c.max != null -> "${"%,d".format(c.used)} / ${"%,d".format(c.max)} tokens"
                        c.used > 0 -> tr("約 ${"%,d".format(c.used)} tokens（查不到上限）", "About ${"%,d".format(c.used)} tokens (limit unknown)")
                        else -> tr("還沒有資料", "No data yet")
                    },
                    pctColor(ctxPct, ac),
                )
                val lim = agent.limits
                when {
                    lim == null -> Text(tr("額度讀取中…", "Loading quota…"), color = Muted, style = MaterialTheme.typography.bodySmall)
                    lim.isEmpty() -> Text(tr("這個工具沒有額度資料（例如用自己的 API 或本機模型）。", "No quota info for this tool (for example your own API key or a local model)."), color = Muted, style = MaterialTheme.typography.bodySmall)
                    else -> lim.forEach { l ->
                        UsageBar(tr("額度 · ${l.name}", "Quota · ${l.name}"), l.percent,
                            l.resetsAt?.let { tr("${resetFmt.format(Date(it))} 重置", "Resets ${resetFmt.format(Date(it))}") } ?: "", pctColor(l.percent, ac))
                    }
                }
                Text(tr("對話太長時 AI 會變慢、忘記前面的內容。「壓縮」會把前面的對話整理成摘要，可以接著聊，但細節會少一些。",
                    "Long chats make the AI slower and forgetful. Compact summarises the earlier chat so you can keep going, with fewer details."), color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            val ok = !agent.sending && session.busy != true
            Text(tr("壓縮", "Compact"), color = if (ok) ac else Muted, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(ChamferS).background(if (ok) ac.copy(alpha = 0.12f) else Color.Transparent).border(1.5.dp, if (ok) ac else Line, ChamferS)
                    .clickable(enabled = ok) { open = false; state.send(agent, "/compact") }.padding(horizontal = 16.dp, vertical = 10.dp))
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text(tr("關閉", "Close"), color = Muted) } },
    )
}

@Composable
private fun SheetLabel(text: String) = Text(text, color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))

@Composable
private fun Choice(text: String, selected: Boolean, color: Color, onClick: () -> Unit) {
    Text(text, maxLines = 1, style = MaterialTheme.typography.labelLarge, color = if (selected) Ink else Text1, fontWeight = if (selected) FontWeight.SemiBold else null,
        modifier = Modifier.clip(ChamferS).background(if (selected) color else Color.Transparent).border(1.dp, if (selected) color else Line, ChamferS)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp))
}

@Composable
private fun SheetTile(text: String, icon: Int, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clip(ChamferM).border(1.dp, Line, ChamferM).clickable(onClick = onClick).padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Glyph(icon, tint = color, size = 24)
        Spacer(Modifier.height(6.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = Text1, maxLines = 1)
    }
}

/** The + menu: attach a photo or file, pick a skill, and set model, thinking effort and mode for this chat. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PlusSheet(state: AppState, agent: AgentState, onDismiss: () -> Unit, onPhoto: () -> Unit, onFile: () -> Unit, onSkills: () -> Unit) {
    val ac = agentColor(agent.backend)
    val session = agent.current
    var modelsOpen by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Panel, shape = ChamferL) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SheetTile(tr("照片", "Photo"), R.drawable.ic_image, ac, Modifier.weight(1f), onPhoto)
                SheetTile(tr("檔案", "File"), R.drawable.ic_file, ac, Modifier.weight(1f), onFile)
                SheetTile(tr("技能", "Skills"), R.drawable.ic_zap, ac, Modifier.weight(1f), onSkills)
            }
            SheetLabel(tr("模型", "Model"))
            Row(Modifier.fillMaxWidth().clip(ChamferS).border(1.dp, Line, ChamferS).clickable { modelsOpen = !modelsOpen }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val cur = session?.model?.ifBlank { null }
                val same = agent.options?.lastModel?.ifBlank { null }
                Text(cur?.let { id -> agent.models.firstOrNull { it.id == id }?.name ?: id.substringAfterLast('/') }
                    ?: same?.let { tr("與原對話相同（$it）", "Same as this chat ($it)") }
                    ?: agent.models.firstOrNull { it.id == "default" }?.name ?: tr("預設", "Default"), color = Text1, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (modelsOpen) "▲" else "▼", color = Muted)
            }
            if (modelsOpen) {
                if (agent.models.isEmpty()) Text(tr("載入中…", "Loading…"), color = Muted, modifier = Modifier.padding(12.dp))
                val (common, more) = agent.models.partition { it.common }
                agent.options?.lastModel?.ifBlank { null }?.let { same ->
                    Text(tr("與原對話相同（$same）", "Same as this chat ($same)"), color = Text1, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clickable { modelsOpen = false; state.setModel(agent, "") }.padding(horizontal = 12.dp, vertical = 10.dp))
                }
                (common + more).forEach { m ->
                    Text(m.name, color = if (m.common) Text1 else Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clickable { modelsOpen = false; state.setModel(agent, m.id) }.padding(horizontal = 12.dp, vertical = 10.dp))
                }
            }
            val o = agent.options
            if (o == null) Text(tr("載入中…", "Loading…"), color = Muted, modifier = Modifier.padding(top = 14.dp))
            if (o != null && o.efforts.isNotEmpty()) {
                SheetLabel(tr("思考強度", "Thinking effort"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    (listOf("") + o.efforts).forEach { e -> Choice(effortLabel(e), o.effort == e, ac) { state.setEffort(agent, e) } }
                }
            }
            if (o != null && o.modes.isNotEmpty()) {
                SheetLabel(tr("模式", "Mode"))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    o.modes.forEach { m ->
                        val sel = o.mode == m.id
                        Row(Modifier.fillMaxWidth().clip(ChamferS).border(1.dp, if (sel) ac else Line, ChamferS).background(if (sel) ac.copy(alpha = 0.12f) else Color.Transparent)
                            .clickable { state.setMode(agent, m) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(m.name, color = if (sel) ac else Text1, fontWeight = FontWeight.SemiBold)
                                if (m.description.isNotBlank()) Text(m.description, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Skills and slash commands this AI tool has on the PC (the user's own included); tap one to put it in the message box. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SkillsSheet(state: AppState, agent: AgentState, onDismiss: () -> Unit, onPick: (AgentCommand) -> Unit) {
    val ac = agentColor(agent.backend)
    var q by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Panel, shape = ChamferL) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(max = 560.dp)) {
            OutlinedTextField(q, { q = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = ChamferM, colors = deckFieldColors(),
                placeholder = { Text(tr("搜尋技能或指令", "Search skills and commands"), color = Muted) }, leadingIcon = { Glyph(R.drawable.ic_search, tint = Muted, size = 18) })
            val list = agent.commands
            if (list == null) Text(tr("讀取中…（第一次要幾秒）", "Loading… (a few seconds the first time)"), color = Muted, modifier = Modifier.padding(vertical = 16.dp))
            else {
                val shown = list.filter { q.isBlank() || it.name.contains(q, true) || it.description.contains(q, true) }
                if (shown.isEmpty()) Text(tr("沒有符合的項目", "Nothing matches"), color = Muted, modifier = Modifier.padding(vertical = 16.dp))
                LazyColumn(Modifier.fillMaxWidth().padding(top = 8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(shown, key = { it.kind + it.name }) { c ->
                        Column(Modifier.fillMaxWidth().clickable { onPick(c) }.padding(vertical = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(c.insert.trim(), color = ac, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                Spacer(Modifier.width(8.dp))
                                Text(if (c.kind == "skill") tr("技能", "skill") else tr("指令", "command"), color = Muted, style = MaterialTheme.typography.labelSmall)
                            }
                            if (c.description.isNotBlank()) Text(c.description, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        HorizontalDivider(color = Line)
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(state: AppState, m: Message) {
    val isUser = m.role == "user"
    // User bubbles hug their text on the right (short message = short bubble), capped at 85% / 560 dp.
    // Assistant replies keep the full width.
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            Modifier
                .then(if (isUser) Modifier.widthIn(max = minOf(maxWidth * 0.85f, 560.dp)) else Modifier.widthIn(max = 720.dp).fillMaxWidth())
                .background(
                    if (isUser) PanelHi else Ink,
                    ChamferM,
                )
                .padding(if (isUser) 12.dp else 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            m.parts.forEach { p ->
                when (p.type) {
                    "text" -> RichText(state, p.text)
                    "image" -> ChatImage(state, p.src)
                    "reasoning" -> if (p.text.isNotBlank()) Collapsible(tr("思考過程", "Thinking"), p.text, dim = true)
                    "tool" -> ToolCard(p)
                }
            }
        }
    }
}

@Composable
private fun Collapsible(label: String, body: String, dim: Boolean) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text((if (open) "▾ " else "▸ ") + label, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.clickable { open = !open }.padding(vertical = 2.dp))
        if (open) SelectionContainer { Text(body, color = if (dim) Muted else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun ToolCard(p: Part) {
    var open by remember { mutableStateOf(false) }
    val color = when (p.status) { "error", "failed" -> Danger; "running", "pending" -> Warn; else -> Muted }
    Column(
        Modifier.fillMaxWidth().background(Panel, ChamferS).border(1.dp, Line, ChamferS).clickable { open = !open }.padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(color, DotShape))
            Spacer(Modifier.width(8.dp))
            Text(p.tool, fontFamily = Mono, fontWeight = FontWeight.Medium, fontSize = 13.sp, color = Accent)
            Spacer(Modifier.width(8.dp))
            Text(p.input.lineSequence().firstOrNull() ?: "", color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = FontFamily.Monospace)
        }
        if (open) {
            Spacer(Modifier.height(6.dp))
            CodeBlock(p.input)
            if (p.output.isNotBlank()) { Spacer(Modifier.height(6.dp)); CodeBlock(p.output) }
        }
    }
}

/** Minimal markdown: ``` code fences become monospace blocks, **bold** stays readable as-is. */
@Composable
fun RichText(state: AppState, text: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val chunks = remember(text) { text.split("```") }
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            chunks.forEachIndexed { i, c ->
                if (i % 2 == 1) CodeBlock(c.substringAfter('\n', c))
                else if (c.isNotBlank()) {
                    // Split into runs of plain lines and image lines (markdown images, or a line that is just an image path/URL).
                    val lines = c.trim('\n').replace("**", "").split('\n')
                    val buf = StringBuilder()
                    @Composable fun flush() {
                        if (buf.isNotBlank()) Text(linkify(buf.toString().trimEnd('\n'), ctx, Accent), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
                        buf.clear()
                    }
                    lines.forEach { line ->
                        val imgs = imageSources(line)
                        if (imgs.isEmpty()) buf.append(line).append('\n')
                        else { flush(); imgs.forEach { ChatImage(state, it) } }
                    }
                    flush()
                }
            }
        }
    }
}

@Composable
fun CodeBlock(code: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val shown = remember(code) { linkify(code.trimEnd(), ctx, Accent) } // URLs in code / tool output are tappable too
    Box(Modifier.fillMaxWidth().background(CodeBg, ChamferS).border(1.dp, Line, ChamferS).horizontalScroll(rememberScrollState()).padding(10.dp)) {
        Text(shown, fontFamily = Mono, fontSize = 12.sp, lineHeight = 17.sp, color = Text1)
    }
}

@Composable
private fun PendingCard(state: AppState, p: Pending) {
    Panel(highlight = true) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(p.title, fontWeight = FontWeight.SemiBold, color = Signal)
            if (p.kind == "permission") {
                if (p.detail.isNotBlank()) Box(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) { CodeBlock(p.detail) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    p.options.forEach { o ->
                        if (o.id == "reject") GhostButton(o.label, onClick = { state.answerPermission(p, o.id) }, color = Danger)
                        else if (o.id == "once") PrimaryButton(o.label, onClick = { state.answerPermission(p, o.id) }, colors = listOf(Violet, Rose))
                        else GhostButton(o.label, onClick = { state.answerPermission(p, o.id) }, color = Violet)
                    }
                }
            } else {
                FormFields(p) { answers -> state.answerForm(p, answers) }
            }
        }
    }
}

@Composable
private fun FormFields(p: Pending, onSubmit: (Map<String, Any>) -> Unit) {
    val single = remember(p.id) { mutableStateMapOf<String, String>() }
    val multi = remember(p.id) { mutableStateMapOf<String, Set<String>>() }
    val custom = remember(p.id) { mutableStateMapOf<String, String>() }
    val bools = remember(p.id) { mutableStateMapOf<String, Boolean>() }

    p.fields.forEach { f ->
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (f.description.isNotBlank() && f.description != f.title) Text(f.description, color = Accent, style = MaterialTheme.typography.labelMedium)
            Text(f.title, style = MaterialTheme.typography.bodyLarge)
            when (f.type) {
                "single", "multi" -> f.options.forEach { o ->
                    val checked = if (f.type == "single") single[f.key] == o.id else (multi[f.key] ?: emptySet()).contains(o.id)
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (checked) Accent.copy(alpha = 0.12f) else Panel, ChamferS)
                            .border(1.dp, if (checked) Accent else Line, ChamferS)
                            .clickable {
                                if (f.type == "single") { single[f.key] = o.id; custom.remove(f.key) }
                                else multi[f.key] = (multi[f.key] ?: emptySet()).let { if (o.id in it) it - o.id else it + o.id }
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (checked) (if (f.type == "single") "◉" else "☑") else (if (f.type == "single") "○" else "☐"), color = if (checked) Accent else Muted)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(o.label)
                            if (o.description.isNotBlank()) Text(o.description, color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                "boolean" -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = bools[f.key] ?: false, onCheckedChange = { bools[f.key] = it }); Spacer(Modifier.width(8.dp)); Text(if (bools[f.key] == true) tr("是", "Yes") else tr("否", "No"))
                }
                else -> {}
            }
            if (f.custom || f.type == "text" || f.type == "number") {
                OutlinedTextField(
                    value = custom[f.key] ?: "", onValueChange = { custom[f.key] = it; if (f.type == "single" && it.isNotBlank()) single.remove(f.key) },
                    placeholder = { Text(if (f.options.isEmpty()) tr("輸入回答", "Your answer") else tr("其他（自己打）", "Other (type your own)"), color = Muted) }, modifier = Modifier.fillMaxWidth(),
                    shape = ChamferM, colors = deckFieldColors(),
                )
            }
        }
    }
    Button(onClick = {
        val answers = mutableMapOf<String, Any>()
        p.fields.forEach { f ->
            val typed = custom[f.key]?.trim().orEmpty()
            when (f.type) {
                "single" -> (typed.ifBlank { null } ?: single[f.key])?.let { answers[f.key] = it }
                "multi" -> { val l = (multi[f.key] ?: emptySet()).toMutableList(); if (typed.isNotBlank()) l += typed; if (l.isNotEmpty()) answers[f.key] = l }
                "boolean" -> answers[f.key] = bools[f.key] ?: false
                "number" -> typed.toDoubleOrNull()?.let { answers[f.key] = it }
                else -> if (typed.isNotBlank()) answers[f.key] = typed
            }
        }
        onSubmit(answers)
    }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = ChamferM, colors = ButtonDefaults.buttonColors(containerColor = Violet, contentColor = Ink)) { Text(tr("送出回答", "Send answer"), fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun NewSessionDialog(state: AppState, agent: AgentState, onDismiss: () -> Unit) {
    val projects = state.status?.projects ?: emptyList()
    var cwd by remember { mutableStateOf(projects.firstOrNull() ?: "") }
    var text by remember { mutableStateOf("") }
    var model by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { state.loadModels(agent) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = PanelHi, shape = ChamferL,
        title = { Text(tr("新對話", "New chat"), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(tr("資料夾", "Folder"), color = Muted, style = MaterialTheme.typography.labelMedium)
                projects.forEach { pth ->
                    Row(Modifier.fillMaxWidth().clickable { cwd = pth }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = cwd == pth, onClick = { cwd = pth }, colors = RadioButtonDefaults.colors(selectedColor = Accent))
                        Text(pth.substringAfterLast('\\'), maxLines = 1)
                    }
                }
                OutlinedTextField(value = cwd, onValueChange = { cwd = it }, label = { Text(tr("或輸入完整路徑", "or type a full path")) }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = ChamferM, colors = deckFieldColors(), textStyle = Readout)
                Box {
                    GhostButton(tr("模型：", "Model: ") + (agent.models.firstOrNull { it.id == model }?.name ?: tr("預設", "Default")), onClick = { menu = true }, modifier = Modifier.fillMaxWidth())
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, modifier = Modifier.heightIn(max = 400.dp)) {
                        DropdownMenuItem(text = { Text(tr("預設", "Default")) }, onClick = { model = null; menu = false })
                        agent.models.forEach { m -> DropdownMenuItem(text = { Text(m.name) }, onClick = { model = m.id; menu = false }) }
                    }
                }
                OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text(tr("第一句話", "First message")) }, minLines = 3, modifier = Modifier.fillMaxWidth(), shape = ChamferM, colors = deckFieldColors())
            }
        },
        confirmButton = {
            PrimaryButton(tr("開始", "Start"), onClick = { state.newSession(agent, cwd, text.trim(), model); onDismiss() }, enabled = text.isNotBlank() && cwd.isNotBlank())
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("取消", "Cancel"), color = Muted) } },
    )
}

/** Rename a chat; the new name is written on the PC, so the desktop app shows it too. */
@Composable
private fun RenameDialog(current: String, color: Color, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(current, androidx.compose.ui.text.TextRange(0, current.length))) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = PanelHi, shape = ChamferL,
        title = { Text(tr("重新命名", "Rename")) },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it }, singleLine = true, shape = ChamferM, colors = deckFieldColors(),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (name.text.isNotBlank()) onSave(name.text) }),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
            )
        },
        confirmButton = { PrimaryButton(tr("儲存", "Save"), onClick = { onSave(name.text) }, enabled = name.text.isNotBlank(), colors = listOf(color)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("取消", "Cancel"), color = Muted) } },
    )
}
