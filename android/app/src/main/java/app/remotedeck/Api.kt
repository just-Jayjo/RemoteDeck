package app.remotedeck

import app.remotedeck.ui.Attachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// ---------- data shapes (mirror server.mjs) ----------
data class ModelInfo(val id: String, val name: String, val port: Int, val running: Boolean)
data class Gpu(val name: String, val util: Int, val memUsedMB: Int, val memTotalMB: Int, val tempC: Int)
data class Wol(val mac: String, val broadcast: String, val lanIp: String)
/** Home wake relay: an old phone at home that sends the WoL packet for us (see RelayService). */
data class Relay(val addr: String, val name: String, val seen: Long)
data class Status(
    val host: String, val cpu: Int, val ramUsedMB: Int, val ramTotalMB: Int, val gpu: Gpu?,
    val models: List<ModelInfo>, val opencodeRunning: Boolean, val projects: List<String>, val wol: Wol?, val relay: Relay? = null,
    /** Which AI tools the PC has installed (older servers send nothing: assume both). */
    val backends: Map<String, Boolean> = mapOf("opencode" to true, "claude" to true, "codex" to false),
    /** RemoteDeck version on the PC, and the newest release the PC found on GitHub (null = not checked / older PC). */
    val pcVersion: String = "", val latest: Latest? = null,
)
data class Latest(val version: String, val url: String, val apk: String)
data class Session(val id: String, val title: String, val updated: Long, val cwd: String, val model: String, val busy: Boolean)
/** type: text / reasoning / tool / image. For image, `src` is a PC file path (fetched via /api/image) or an http(s) URL. */
data class Part(val type: String, val text: String = "", val tool: String = "", val input: String = "", val status: String = "", val output: String = "", val src: String = "")
data class Message(val id: String, val role: String, val parts: List<Part>, val model: String = "")
data class Option(val id: String, val label: String, val description: String = "")
data class Field(val key: String, val title: String, val description: String, val type: String, val options: List<Option>, val custom: Boolean)
data class Pending(
    val id: String, val backend: String, val sessionId: String, val kind: String, val title: String,
    val detail: String, val options: List<Option>, val fields: List<Field>,
)
data class PcFile(val name: String, val size: Long, val mtime: Long)

data class AgentModel(val id: String, val name: String, val common: Boolean = true)

class ApiError(msg: String) : Exception(msg)

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
private fun JSONObject.str(k: String) = if (isNull(k)) "" else optString(k, "")

class Api(val host: String, private val token: String) {
    private val base = "http://" + normalizeHost(host)
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val sseClient = client.newBuilder().readTimeout(0, TimeUnit.SECONDS).build()
    private val json = "application/json; charset=utf-8".toMediaType()

    private fun req(path: String) = Request.Builder().url(base + path).header("Authorization", "Bearer $token").header("X-Lang", if (Lang.zh) "zh" else "en")

    private suspend fun call(path: String, body: JSONObject? = null, method: String = if (body == null) "GET" else "POST"): String =
        withContext(Dispatchers.IO) {
            val r = req(path).method(method, if (method == "GET" || (method == "DELETE" && body == null)) null else (body ?: JSONObject()).toString().toRequestBody(json)).build()
            client.newCall(r).execute().use { res: Response ->
                val text = res.body?.string() ?: ""
                if (!res.isSuccessful) {
                    val msg = runCatching { JSONObject(text).optString("error") }.getOrNull()
                    throw ApiError(if (!msg.isNullOrBlank()) msg else "HTTP ${res.code}")
                }
                text
            }
        }

    suspend fun status(): Status {
        val o = JSONObject(call("/api/status"))
        val g = o.optJSONObject("gpu")
        return Status(
            host = o.str("host"), cpu = o.optInt("cpu"),
            ramUsedMB = o.optInt("ramUsedMB"), ramTotalMB = o.optInt("ramTotalMB"),
            gpu = g?.let { Gpu(it.str("name"), it.optInt("util"), it.optInt("memUsedMB"), it.optInt("memTotalMB"), it.optInt("tempC")) },
            models = o.getJSONArray("models").objects().map { ModelInfo(it.str("id"), it.str("name"), it.optInt("port"), it.optBoolean("running")) },
            opencodeRunning = o.optJSONObject("opencode")?.optBoolean("running") ?: false,
            projects = o.optJSONArray("projects")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            wol = o.optJSONObject("wol")?.let { Wol(it.str("mac"), it.str("broadcast"), it.str("lanIp")) },
            relay = o.optJSONObject("relay")?.let { Relay(it.str("addr"), it.str("name"), it.optLong("seen")) },
            backends = o.optJSONObject("backends")?.let { b -> b.keys().asSequence().associateWith { k -> b.optBoolean(k, false) } } ?: mapOf("opencode" to true, "claude" to true),
            pcVersion = o.str("version"),
            latest = o.optJSONObject("latest")?.let { Latest(it.str("version"), it.str("url"), it.str("apk")) }?.takeIf { it.version.isNotBlank() },
        )
    }

    suspend fun lock() { call("/api/lock", JSONObject()) }
    /** The relay phone tells the PC where it can be reached (its Tailscale address). */
    suspend fun registerRelay(addr: String, name: String) { call("/api/relay", JSONObject().put("addr", addr).put("name", name)) }
    /** Keyboard/mouse commands for the PC (see server/input/RemoteInput.cs for the format). */
    suspend fun input(cmds: List<String>) { call("/api/input", JSONObject().put("cmds", org.json.JSONArray(cmds))) }
    suspend fun sleep() { call("/api/sleep", JSONObject()) }
    /** How many AI replies are still running / waiting for an answer (decides whether the watch service is needed). */
    suspend fun busy(): Pair<Int, Int> = JSONObject(call("/api/busy")).let { it.optInt("busy") to it.optInt("pending") }
    /** Pinned chats kept on the PC: (opencode ids, claude ids, whether the PC has a list yet). */
    private fun pinsOf(o: JSONObject) = Triple(
        o.optJSONArray("opencode")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
        o.optJSONArray("claude")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
        o.optBoolean("set"))
    suspend fun pins() = pinsOf(JSONObject(call("/api/pins")))
    suspend fun seedPins(opencode: Collection<String>, claude: Collection<String>) =
        pinsOf(JSONObject(call("/api/pins", JSONObject().put("seed", true).put("opencode", JSONArray(opencode)).put("claude", JSONArray(claude)))))
    suspend fun setPin(backend: String, id: String, pinned: Boolean) =
        pinsOf(JSONObject(call("/api/pins", JSONObject().put("backend", backend).put("id", id).put("pinned", pinned))))
    suspend fun clipboard(): String = JSONObject(call("/api/clipboard")).optString("text", "")
    suspend fun setClipboard(text: String) { call("/api/clipboard", JSONObject().put("text", text)) }
    suspend fun files(): Pair<String, List<PcFile>> = JSONObject(call("/api/files")).let { o ->
        o.optString("dir") to o.getJSONArray("files").objects().map { PcFile(it.str("name"), it.optLong("size"), it.optLong("mtime")) }
    }
    /** Files can be big: no read/write timeout, only the connect timeout. */
    private val bulk = client.newBuilder().readTimeout(0, TimeUnit.SECONDS).writeTimeout(0, TimeUnit.SECONDS).build()
    /** Streams [body] to the PC's shared folder; returns the name it was saved as. */
    suspend fun upload(name: String, body: okhttp3.RequestBody): String = withContext(Dispatchers.IO) {
        val url = base + "/api/files?name=" + java.net.URLEncoder.encode(name, "UTF-8")
        bulk.newCall(Request.Builder().url(url).header("Authorization", "Bearer $token").header("X-Lang", if (Lang.zh) "zh" else "en").post(body).build()).execute().use { res ->
            val text = res.body?.string() ?: ""
            if (!res.isSuccessful) throw ApiError(runCatching { JSONObject(text).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP ${res.code}")
            JSONObject(text).optString("name", name)
        }
    }
    /** Downloads one file from the shared folder into [out]. */
    suspend fun download(name: String, out: java.io.OutputStream) = withContext(Dispatchers.IO) {
        val url = base + "/api/files/" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        bulk.newCall(req("").url(url).build()).execute().use { res ->
            if (!res.isSuccessful) throw ApiError(tr("下載失敗（HTTP ${res.code}）", "Download failed (HTTP ${res.code})"))
            res.body!!.byteStream().use { it.copyTo(out) }
        }
    }
    suspend fun modelStart(id: String) { call("/api/models/$id/start", JSONObject()) }
    suspend fun modelStop(id: String) { call("/api/models/$id/stop", JSONObject()) }

    suspend fun sessions(backend: String): List<Session> =
        JSONArray(call("/api/agents/$backend/sessions")).objects().map {
            Session(it.str("id"), it.str("title"), it.optLong("updated"), it.str("cwd"), it.str("model"), it.optBoolean("busy"))
        }

    suspend fun messages(backend: String, sid: String): List<Message> =
        JSONArray(call("/api/agents/$backend/sessions/$sid/messages")).objects().map { m ->
            Message(
                id = m.str("id"), role = m.str("role"), model = m.str("model"),
                parts = m.getJSONArray("parts").objects().map {
                    Part(it.str("type"), it.str("text"), it.str("tool"), it.str("input"), it.str("status"), it.str("output"), it.str("src"))
                },
            )
        }

    suspend fun createSession(backend: String, cwd: String, text: String, model: String?): String {
        val b = JSONObject().put("cwd", cwd).put("text", text)
        if (!model.isNullOrBlank()) b.put("model", model)
        return JSONObject(call("/api/agents/$backend/sessions", b)).str("id")
    }

    suspend fun prompt(backend: String, sid: String, text: String, images: List<Attachment> = emptyList()) {
        val b = JSONObject().put("text", text)
        val (pics, files) = images.partition { it.preview != null }
        if (pics.isNotEmpty()) b.put("images", JSONArray().apply { pics.forEach { put(JSONObject().put("mime", it.mime).put("data", it.base64)) } })
        if (files.isNotEmpty()) b.put("files", JSONArray().apply { files.forEach { put(JSONObject().put("name", it.name).put("mime", it.mime).put("data", it.base64)) } })
        call("/api/agents/$backend/sessions/$sid/prompt", b)
    }
    /** Image bytes: a PC path goes through the server (/api/image), an http(s) URL is fetched directly. */
    suspend fun imageBytes(src: String): ByteArray = withContext(Dispatchers.IO) {
        val r = if (src.startsWith("http://") || src.startsWith("https://")) Request.Builder().url(src).build()
            else req("/api/image?path=" + java.net.URLEncoder.encode(src, "UTF-8")).build()
        client.newCall(r).execute().use { if (!it.isSuccessful) throw ApiError(tr("圖片 HTTP ${it.code}", "Image HTTP ${it.code}")); it.body!!.bytes() }
    }
    suspend fun deleteSession(backend: String, sid: String) { call("/api/agents/$backend/sessions/$sid", method = "DELETE") }
    suspend fun rename(backend: String, sid: String, title: String) { call("/api/agents/$backend/sessions/$sid/title", JSONObject().put("title", title)) }
    suspend fun interrupt(backend: String, sid: String) { call("/api/agents/$backend/sessions/$sid/interrupt", JSONObject()) }
    suspend fun setModel(backend: String, sid: String, model: String) { call("/api/agents/$backend/sessions/$sid/model", JSONObject().put("model", model)) }

    suspend fun context(backend: String, sid: String): ContextUse =
        JSONObject(call("/api/agents/$backend/sessions/$sid/context")).let { ContextUse(it.optLong("used"), if (it.isNull("max")) null else it.optLong("max").takeIf { m -> m > 0 }) }
    suspend fun options(backend: String, sid: String): AgentOptions = JSONObject(call("/api/agents/$backend/sessions/$sid/options")).let { o ->
        AgentOptions(
            o.optJSONArray("efforts")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(), o.str("effort"),
            o.optJSONArray("modes")?.objects()?.map { AgentMode(it.str("id"), it.str("name"), it.str("description")) } ?: emptyList(), o.str("mode"),
            o.str("lastModel"),
        )
    }
    suspend fun setOptions(backend: String, sid: String, effort: String? = null, mode: String? = null) {
        val b = JSONObject(); if (effort != null) b.put("effort", effort); if (mode != null) b.put("mode", mode)
        call("/api/agents/$backend/sessions/$sid/options", b)
    }
    suspend fun limits(backend: String): List<UsageLimit> = JSONArray(call("/api/agents/$backend/limits")).objects()
        .map { UsageLimit(it.str("name"), it.optInt("percent"), if (it.isNull("resetsAt")) null else it.optLong("resetsAt")) }
    suspend fun commands(backend: String, cwd: String): List<AgentCommand> =
        JSONArray(call("/api/agents/$backend/commands?cwd=" + java.net.URLEncoder.encode(cwd, "UTF-8"))).objects()
            .map { AgentCommand(it.str("name"), it.str("description"), it.str("kind"), it.str("insert")) }

    suspend fun models(backend: String): List<AgentModel> =
        JSONArray(call("/api/agents/$backend/models")).objects().map { AgentModel(it.str("id"), it.str("name"), it.optBoolean("common", true)) }

    suspend fun pending(backend: String, sid: String? = null): List<Pending> {
        val q = if (sid != null) "?session=$sid" else ""
        return JSONArray(call("/api/agents/$backend/pending$q")).objects().map { p ->
            Pending(
                id = p.str("id"), backend = p.str("backend"), sessionId = p.str("sessionId"), kind = p.str("kind"),
                title = p.str("title"), detail = p.str("detail"),
                options = p.optJSONArray("options")?.objects()?.map { Option(it.str("id"), it.str("label")) } ?: emptyList(),
                fields = p.optJSONArray("fields")?.objects()?.map { f ->
                    Field(
                        f.str("key"), f.str("title"), f.str("description"), f.str("type"),
                        f.optJSONArray("options")?.objects()?.map { Option(it.str("value"), it.str("label"), it.str("description")) } ?: emptyList(),
                        f.optBoolean("custom", true),
                    )
                } ?: emptyList(),
            )
        }
    }

    suspend fun answerPermission(backend: String, pid: String, optionId: String) {
        call("/api/agents/$backend/pending/$pid", JSONObject().put("optionId", optionId))
    }

    suspend fun answerForm(backend: String, pid: String, answers: Map<String, Any>) {
        val a = JSONObject()
        answers.forEach { (k, v) -> a.put(k, if (v is List<*>) JSONArray(v) else v) }
        call("/api/agents/$backend/pending/$pid", JSONObject().put("answers", a))
    }

    /** Server push: each event is a small JSON telling which backend/session changed. */
    fun events(onEvent: (JSONObject) -> Unit, onClosed: () -> Unit): EventSource =
        EventSources.createFactory(sseClient).newEventSource(req("/api/events").build(), object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                runCatching { onEvent(JSONObject(data)) }
            }
            override fun onClosed(eventSource: EventSource) = onClosed()
            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) = onClosed()
        })

    suspend fun ping(): Boolean = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url("$base/api/ping").build()).execute().use { it.isSuccessful }
    }
}

/** Wake-on-LAN magic packet: 6×0xFF then the MAC 16 times, sent as UDP to port 9 (and 7) on several addresses. */
suspend fun sendMagicPacket(wol: Wol) = withContext(Dispatchers.IO) {
    val mac = wol.mac.split(':', '-').map { it.toInt(16).toByte() }
    require(mac.size == 6) { tr("MAC 格式錯誤", "Invalid MAC address") }
    val packet = ByteArray(6) { 0xFF.toByte() } + List(16) { mac }.flatten()
    val targets = listOf("255.255.255.255", wol.broadcast, wol.lanIp).filter { it.isNotBlank() }.distinct()
    java.net.DatagramSocket().use { sock ->
        sock.broadcast = true
        repeat(3) {
            for (t in targets) for (port in listOf(9, 7)) {
                runCatching { sock.send(java.net.DatagramPacket(packet, packet.size, java.net.InetAddress.getByName(t), port)) }
            }
        }
    }
}

/** Asks the home relay phone to send the Wake-on-LAN packet. Same connection code as the PC. */
suspend fun relayWake(addr: String, token: String) = withContext(Dispatchers.IO) {
    val c = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    val r = Request.Builder().url("http://$addr/wake").header("Authorization", "Bearer $token").header("X-Lang", if (Lang.zh) "zh" else "en")
        .post(ByteArray(0).toRequestBody(null)).build()
    c.newCall(r).execute().use { if (!it.isSuccessful) throw ApiError(if (it.code == 401) tr("中繼手機的連線碼不同", "The relay phone uses a different code") else tr("中繼手機回應 HTTP ${it.code}", "Relay phone replied HTTP ${it.code}")) }
}

/**
 * Asks the home relay whether it is alive: true = ready to wake the PC, false = alive but has no WoL info yet.
 * Throws when it cannot be reached. A relay from before v0.8.1 has no /ping and answers 404: alive, so treat as ready.
 */
suspend fun relayPing(addr: String): Boolean = withContext(Dispatchers.IO) {
    val c = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).build()
    c.newCall(Request.Builder().url("http://$addr/ping").build()).execute().use { it.code != 409 }
}

/** This device's Tailscale address (100.64.0.0/10), or null when Tailscale is off. */
fun tailscaleIp(): String? = runCatching {
    java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
        .filterIsInstance<java.net.Inet4Address>().map { it.hostAddress }
        .firstOrNull { ip -> ip.startsWith("100.") && ip.split('.')[1].toInt() in 64..127 }
}.getOrNull()

/** "100.x.y.z" → "100.x.y.z:7420"; strips http://, spaces and a trailing slash. A missing port was a likely cause of failed first connections. */
fun normalizeHost(h: String): String {
    val x = h.trim().replace(" ", "").removePrefix("http://").removePrefix("https://").trimEnd('/')
    return if (x.isNotEmpty() && !x.substringAfterLast(']').contains(':')) "$x:7420" else x
}

/** Turns a connection failure into a hint about what to fix. */
fun explainConnectError(e: Throwable?): String {
    val m = e?.message.orEmpty()
    return when {
        m.contains(tr("連線碼", "Code")) || m.contains("401") -> tr("連線碼不對：打開電腦上的 RemoteDeck 視窗，重新掃描配對。", "Wrong code: open RemoteDeck on the PC and scan to pair again.")
        m.contains("403") -> tr("電腦拒絕這台裝置：手機要透過 Tailscale 連線（位址 100. 開頭）。", "The PC refused this device: connect through Tailscale (address starting with 100.).")
        e is java.net.SocketTimeoutException || m.contains("timeout", true) || m.contains("Failed to connect") ->
            tr("連不到電腦：確認手機的 Tailscale 已開啟（VPN 鑰匙圖示），電腦沒在睡眠，位址是 100.x.y.z。", "Can't reach the PC: check that Tailscale is on (VPN key icon), the PC isn't asleep, and the address is 100.x.y.z.")
        e is java.net.UnknownHostException -> tr("位址格式不對，應該像 100.x.y.z", "Address should look like 100.x.y.z")
        else -> tr("連不上：$m", "Can't connect: $m")
    }
}

/** Tokens the open chat uses now; max is null when the PC can't tell. */
data class ContextUse(val used: Long, val max: Long?)
data class AgentMode(val id: String, val name: String, val description: String)
data class AgentOptions(val efforts: List<String>, val effort: String, val modes: List<AgentMode>, val mode: String, val lastModel: String = "")
/** Plan quota: one window (5 hours, 7 days…), percent used and when it resets (epoch ms). */
data class UsageLimit(val name: String, val percent: Int, val resetsAt: Long?)
/** A slash command or skill; insert = what goes into the message box. */
data class AgentCommand(val name: String, val description: String, val kind: String, val insert: String)
