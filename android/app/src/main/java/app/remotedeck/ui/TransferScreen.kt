package app.remotedeck.ui

import app.remotedeck.Lang
import app.remotedeck.tr
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.remotedeck.AppState
import app.remotedeck.PcFile
import app.remotedeck.R

/**
 * 傳輸 tab (v0.10.0): clipboard both ways and files through one shared PC folder (Downloads\RemoteDeck).
 * Nothing loads by itself: every network call starts from a button (user: no network use unless asked).
 */
@Composable
fun TransferScreen(state: AppState, wide: Boolean) {
    val ctx = LocalContext.current
    val cm = remember { ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    var fromPc by rememberSaveable { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> state.uploadFiles(uris) }
    val on = state.online

    val header: @Composable () -> Unit = {
        Column(Modifier.padding(top = 4.dp)) {
            Text(tr("REMOTEDECK // 傳輸", "REMOTEDECK // TRANSFER"), style = MaterialTheme.typography.labelSmall, color = Accent.copy(alpha = 0.8f), letterSpacing = 1.5.sp)
            GradientTitle(tr("手機 ⇄ 電腦", "Phone ⇄ PC"))
        }
    }
    // Moved here from the main menu in v0.11.0 (user asked). Watching the PC is Moonlight's job; typing Chinese
    // through Moonlight is unreliable, so this sends whole text as Unicode into whatever box is focused on the PC.
    val remote: @Composable () -> Unit = {
        Panel(accent = Lime) {
            SectionTitle(tr("遠端操作", "Remote control"), color = Lime, index = "01")
            PrimaryButton(tr("開 Moonlight 看電腦畫面", "Open Moonlight to see the PC screen"), onClick = { openMoonlight(ctx) }, colors = listOf(Lime, Accent), modifier = Modifier.fillMaxWidth())
            var text by rememberSaveable { mutableStateOf("") }
            OutlinedTextField(
                value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5,
                placeholder = { Text(tr("打字傳到電腦（中文也可以）", "Type here to send text to the PC (any language)"), color = Muted) }, shape = BtnShape,
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Lime, unfocusedBorderColor = Line, cursorColor = Lime),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton(tr("傳送", "Send"), enabled = on, onClick = { state.sendText(text, enter = false); text = "" }, color = Lime, modifier = Modifier.weight(1f))
                GhostButton(tr("傳送＋Enter", "Send + Enter"), enabled = on, onClick = { state.sendText(text, enter = true); text = "" }, color = Accent, modifier = Modifier.weight(1f))
            }
        }
    }
    val clipboard: @Composable () -> Unit = {
        Panel(accent = Amber) {
            SectionTitle(tr("剪貼簿", "Clipboard"), color = Amber, index = "02")
            PrimaryButton(tr("手機剪貼簿 → 電腦", "Phone clipboard → PC"), enabled = on, colors = listOf(Amber, Coral), modifier = Modifier.fillMaxWidth(), onClick = {
                val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: ""
                state.clipToPc(t)
            })
            GhostButton(tr("電腦剪貼簿 → 手機", "PC clipboard → phone"), enabled = on, color = Amber, modifier = Modifier.fillMaxWidth(), onClick = {
                state.clipFromPc { t -> fromPc = t; cm.setPrimaryClip(ClipData.newPlainText("RemoteDeck", t)) }
            })
            if (fromPc.isNotEmpty()) Text(fromPc, color = Text1, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
    val files: @Composable () -> Unit = {
        Panel(accent = Accent) {
            SectionTitle(tr("檔案", "Files"), color = Accent, index = "03")
            PrimaryButton(tr("選檔案傳到電腦", "Send files to the PC"), enabled = on && state.transfer == null, colors = listOf(Accent, Blue), modifier = Modifier.fillMaxWidth(), onClick = { pick.launch(arrayOf("*/*")) })
            state.transfer?.let { t ->
                Text(t, color = Accent, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = Line)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("電腦上的檔案", "Files on the PC"), color = Text1, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                GhostButton(if (state.pcFiles == null) tr("載入", "Load") else tr("重新整理", "Refresh"), enabled = on, color = Accent, onClick = { state.loadFiles() })
            }
            if (state.pcDir.isNotBlank()) Text(state.pcDir, color = Muted, style = MaterialTheme.typography.bodySmall)
            val list = state.pcFiles
            when {
                list == null -> {}
                list.isEmpty() -> Text(tr("資料夾是空的", "The folder is empty"), color = Muted, style = MaterialTheme.typography.bodySmall)
                else -> list.forEach { f -> FileRow(f, enabled = on && state.transfer == null) { state.downloadFile(f) } }
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (wide) {
            Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                header()
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) { remote(); clipboard() }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) { files() }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                header(); remote(); clipboard(); files()
            }
        }
    }
}

@Composable
private fun FileRow(f: PcFile, enabled: Boolean, onDownload: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onDownload).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(f.name, color = Text1, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sizeText(f.size) + " · " + fileTime.format(java.util.Date(f.mtime)), color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Icon(painterResource(R.drawable.ic_nav_transfer), contentDescription = tr("下載到手機", "Download to phone"), tint = if (enabled) Accent else Muted, modifier = Modifier.size(20.dp))
    }
}

private val fileTime = java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.TAIWAN)
private fun sizeText(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toDouble())
    b >= 1L shl 10 -> "%.0f KB".format(b / 1024.0)
    else -> "$b B"
}
