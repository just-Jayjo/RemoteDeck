package app.remotedeck.ui

import app.remotedeck.Lang
import app.remotedeck.tr
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.remotedeck.AppState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

// ---------- links ----------

private val URL_RX = Regex("""https?://[^\s<>()\[\]{}"'，。、「」）]+""")

/** Opens a link in Chrome; falls back to whatever browser the phone has. */
fun openLink(ctx: Context, url: String) {
    val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(Intent(i).setPackage("com.android.chrome")) }
        .onFailure { runCatching { ctx.startActivity(i) } }
}

/** Markdown link `[text](url)`: shown as just the text, tappable. */
private val MD_LINK = Regex("""\[([^\]\n]+)]\((https?://[^)\s]+)\)""")

/**
 * Text with every http(s) URL turned into a tappable, underlined link (opens in Chrome). v0.11.0: markdown links
 * show only their text, and `url` in backticks or **url** no longer swallows the trailing ` or * into the link.
 */
fun linkify(text: String, ctx: Context, color: androidx.compose.ui.graphics.Color): AnnotatedString = buildAnnotatedString {
    val style = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline))
    // Markdown links first, then bare URLs in the text between them.
    var last = 0
    fun bare(seg: String) {
        var l = 0
        for (m in URL_RX.findAll(seg)) {
            val url = m.value.trimEnd('.', ',', ';', ':', '!', '?', '`', '*', '_', '>')
            append(seg.substring(l, m.range.first))
            pushLink(LinkAnnotation.Clickable(url, style) { openLink(ctx, url) })
            append(url)
            pop()
            l = m.range.first + url.length
        }
        append(seg.substring(l))
    }
    for (m in MD_LINK.findAll(text)) {
        bare(text.substring(last, m.range.first))
        val url = m.groupValues[2]
        pushLink(LinkAnnotation.Clickable(url, style) { openLink(ctx, url) })
        append(m.groupValues[1])
        pop()
        last = m.range.last + 1
    }
    bare(text.substring(last))
}

// ---------- images in chat ----------

/** Something picked on the phone, ready to send. An image has a preview; any other file (PDF, zip…) has only a name. */
data class Attachment(val id: String, val mime: String, val base64: String, val preview: ImageBitmap?, val name: String = "")

/** Reads any picked file as-is (up to 20 MB). Returns null and the reason when it can't. */
suspend fun loadFileAttachment(ctx: Context, uri: Uri): Pair<Attachment?, String?> = withContext(Dispatchers.IO) {
    runCatching {
        var name = "file"; var size = -1L
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) ?: name }
                c.getColumnIndex(android.provider.OpenableColumns.SIZE).takeIf { it >= 0 }?.let { if (!c.isNull(it)) size = c.getLong(it) }
            }
        }
        if (size > 20L * 1024 * 1024) return@runCatching null to tr("「$name」超過 20 MB", "\"$name\" is over 20 MB")
        val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        if (bytes.size > 20 * 1024 * 1024) return@runCatching null to tr("「$name」超過 20 MB", "\"$name\" is over 20 MB")
        Attachment("file-" + System.nanoTime(), ctx.contentResolver.getType(uri) ?: "application/octet-stream",
            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP), null, name) to null
    }.getOrElse { null to (it.message ?: tr("讀不到檔案", "Could not read the file")) }
}

/** Reads a picked image, shrinks it to at most 1600 px on the long side and encodes it as JPEG (about 200–500 KB). */
suspend fun loadAttachment(ctx: Context, uri: Uri): Attachment? = withContext(Dispatchers.IO) {
    runCatching {
        val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val bmp = decodeScaled(bytes, 1600) ?: return@runCatching null
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        Attachment("img-" + System.nanoTime(), "image/jpeg", android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP), bmp.asImageBitmap())
    }.getOrNull()
}

private fun decodeScaled(bytes: ByteArray, maxSide: Int): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    var sample = 1
    while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2
    val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val scale = maxSide.toFloat() / maxOf(b.width, b.height)
    return if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt(), (b.height * scale).toInt(), true) else b
}

private val imageCache = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}

/**
 * A picture inside a chat bubble. `src` is a PC path (served by the RemoteDeck server), an http(s) URL,
 * or "local:<id>" for an image just sent from this phone. Tap to see it full screen.
 */
@Composable
fun ChatImage(state: AppState, src: String) {
    val ctx = LocalContext.current
    var img by remember(src) { mutableStateOf(state.localImages[src.removePrefix("local:")] ?: imageCache.get(src)) }
    var failed by remember(src) { mutableStateOf(false) }
    var full by remember { mutableStateOf(false) }
    // Images from the PC load by themselves only on Wi-Fi; on mobile data they wait for a tap (user: save data).
    val unmetered = remember { runCatching { !ctx.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered }.getOrDefault(false) }
    var allowed by remember(src) { mutableStateOf(unmetered) }
    LaunchedEffect(src, allowed) {
        if (img != null || src.startsWith("local:") || !allowed) return@LaunchedEffect
        val a = state.api ?: return@LaunchedEffect
        runCatching { withContext(Dispatchers.IO) { decodeScaled(a.imageBytes(src), 1600)?.asImageBitmap() } }
            .onSuccess { b -> if (b != null) { imageCache.put(src, b); img = b } else failed = true }
            .onFailure { failed = true }
    }
    val shape = ChamferS
    val b = img
    when {
        b != null -> Image(
            b, contentDescription = tr("圖片", "Image"), contentScale = ContentScale.Fit,
            modifier = Modifier.widthIn(max = 360.dp).heightIn(max = 360.dp).clip(shape).border(1.dp, Line, shape).clickable { full = true },
        )
        failed -> Text(
            tr("圖片載入失敗：", "Image failed to load: ") + src.substringAfterLast('\\').substringAfterLast('/'), color = Muted, style = MaterialTheme.typography.bodySmall,
            modifier = if (src.startsWith("http")) Modifier.clickable { openLink(ctx, src) } else Modifier,
        )
        !allowed && !src.startsWith("local:") -> Box(
            Modifier.size(160.dp, 110.dp).background(Panel, shape).border(1.dp, Line, shape).clickable { allowed = true },
            contentAlignment = Alignment.Center,
        ) { Text(tr("點一下載入圖片", "Tap to load image"), color = Accent, style = MaterialTheme.typography.bodySmall) }
        else -> Box(Modifier.size(160.dp, 110.dp).background(Panel, shape).border(1.dp, Line, shape), contentAlignment = Alignment.Center) {
            Text(tr("圖片載入中…", "Loading image…"), color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (full && b != null) Dialog(onDismissRequest = { full = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Ink).clickable { full = false }, contentAlignment = Alignment.Center) {
            Image(b, contentDescription = tr("圖片", "Image"), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(8.dp))
        }
    }
}

/** Markdown image `![alt](src)` or a line that is just an image path / URL → its src; otherwise null. */
private val MD_IMG = Regex("""!\[[^\]]*]\(([^)\s]+)\)""")
private val IMG_FILE = Regex("""(?i)\.(png|jpe?g|webp|gif|bmp)(\?.*)?$""")
fun imageSources(line: String): List<String> {
    val md = MD_IMG.findAll(line).map { it.groupValues[1] }.toList()
    if (md.isNotEmpty()) return md
    val t = line.trim().trim('`', '"', '\'')
    val isPath = Regex("""^[A-Za-z]:\\.+""").matches(t) || t.startsWith("http://") || t.startsWith("https://")
    return if (isPath && IMG_FILE.containsMatchIn(t) && !t.contains(' ')) listOf(t) else emptyList()
}
