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
            PrimaryButton(tr("新對話", "New chat"), onClick = onNew, icon = R.drawable.ic_plus, colors = listOf(ac), framed = true, compact = true)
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
    val canSend = (input.isNotBlank() || attached.isNotEmpty()) && !agent.sending
    fun doSend() {
        if (!canSend) return
        state.send(agent, input.trim(), attached) { t, imgs -> if (input.isBlank()) input = t; if (attached.isEmpty()) attached = imgs }
        input = ""; attached = emptyList()
    }
    var modelMenu by remember { mutableStateOf(false) }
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
            Box {
                Text(
                    session?.model?.substringAfterLast('/')?.ifBlank { null } ?: tr("選模型", "Choose model"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium, color = agentColor(agent.backend),
                    modifier = Modifier.widthIn(max = 150.dp).border(1.dp, agentColor(agent.backend).copy(alpha = 0.5f), ChamferS).clickable { state.loadModels(agent); modelMenu = true }.padding(horizontal = 10.dp, vertical = 8.dp),
                )
                DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }, modifier = Modifier.heightIn(max = 420.dp)) {
                    if (agent.models.isEmpty()) DropdownMenuItem(text = { Text(tr("載入中…", "Loading…")) }, onClick = {})
                    // Common models first; everything else under "More models" (nothing is left out).
                    val (common, more) = agent.models.partition { it.common }
                    common.forEach { m -> DropdownMenuItem(text = { Text(m.name) }, onClick = { modelMenu = false; state.setModel(agent, m.id) }) }
                    if (more.isNotEmpty()) {
                        if (common.isNotEmpty()) HorizontalDivider(color = Line)
                        Text(tr("更多模型", "More models"), color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                        more.forEach { m -> DropdownMenuItem(text = { Text(m.name, color = Muted) }, onClick = { modelMenu = false; state.setModel(agent, m.id) }) }
                    }
                }
            }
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
                    androidx.compose.foundation.Image(a.preview, tr("要傳的圖片", "Images to send"), contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.size(64.dp).clip(ChamferS).border(1.dp, Line, ChamferS))
                    Box(Modifier.align(Alignment.TopEnd).size(22.dp).background(Ink.copy(alpha = 0.8f), DotShape).clickable { attached = attached - a }, contentAlignment = Alignment.Center) {
                        Glyph(R.drawable.ic_x, tint = Text1, size = 14)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom) {
            IconButton(onClick = { picker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly)) }, modifier = Modifier.size(56.dp)) {
                Glyph(R.drawable.ic_image, tint = agentColor(agent.backend), size = 24)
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
                GhostButton(tr("停止", "Stop"), icon = R.drawable.ic_stop, color = Danger, modifier = Modifier.height(56.dp), onClick = {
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
                PrimaryButton(tr("送出", "Send"), onClick = { doSend() },
                    enabled = canSend, icon = R.drawable.ic_send, modifier = Modifier.height(56.dp))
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
