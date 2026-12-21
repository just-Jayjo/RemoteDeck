package app.remotedeck

import app.remotedeck.ui.Attachment
import android.app.Application
import android.net.ConnectivityManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.sse.EventSource

/** Chat state for one backend ("opencode" or "claude"). */

class AgentState(val backend: String) {
    var sessions by mutableStateOf<List<Session>>(emptyList())
    var currentId by mutableStateOf<String?>(null)
    var messages by mutableStateOf<List<Message>>(emptyList())
    var pending by mutableStateOf<List<Pending>>(emptyList())
    var models by mutableStateOf<List<AgentModel>>(emptyList())
    var context by mutableStateOf<ContextUse?>(null)
    var options by mutableStateOf<AgentOptions?>(null)
    var commands by mutableStateOf<List<AgentCommand>?>(null)
    var limits by mutableStateOf<List<UsageLimit>?>(null)
    var loading by mutableStateOf(false)
    var sending by mutableStateOf(false)
    val current: Session? get() = sessions.firstOrNull { it.id == currentId }
}

class AppState(app: Application) : AndroidViewModel(app) {
    /** Previews of images just sent from this phone, shown until the server's copy arrives (key = Attachment.id). */
    val localImages = mutableMapOf<String, androidx.compose.ui.graphics.ImageBitmap>()
    private val prefs = app.getSharedPreferences("remotedeck", Context.MODE_PRIVATE)

    var host by mutableStateOf(prefs.getString("host", "") ?: "")
    var token by mutableStateOf(prefs.getString("token", "") ?: "")
    var api by mutableStateOf<Api?>(if (host.isNotBlank() && token.isNotBlank()) Api(host, token) else null)
        private set

    var status by mutableStateOf<Status?>(null)
    /** Last known WoL target, kept in prefs so the wake button works while the PC is asleep. */
    /** Home wake relay reported by the PC; kept so the wake button can use it while the PC sleeps. */
    var relay by mutableStateOf(prefs.getString("relayAddr", null)?.let { Relay(it, prefs.getString("relayName", "") ?: "", 0L) })
    /** Last direct check of the relay from this phone: null = not checked yet, true/false = answered or not. */
    var relayOnline by mutableStateOf<Boolean?>(null)
    var relayReady by mutableStateOf(true)
    var relayChecked by mutableStateOf(0L)
    private var relayChecking = false
    /** Checks the relay straight over Tailscale (works while the PC sleeps). At most once a minute unless forced. */
    fun checkRelay(force: Boolean = false) {
        val r = relay ?: return
        if (relayChecking || (!force && System.currentTimeMillis() - relayChecked < 60_000)) return
        relayChecking = true
        viewModelScope.launch {
            // One retry after 3 s: the relay may be restarting (app update) and a single miss is not "offline".
            var res = runCatching { relayPing(r.addr) }
            if (res.isFailure) { delay(3000); res = runCatching { relayPing(r.addr) } }
            relayOnline = res.isSuccess
            relayReady = res.getOrDefault(false)
            relayChecked = System.currentTimeMillis()
            relayChecking = false
        }
    }
    /** This device is the home relay (old phone left at home). Runs RelayService. */
    var relayMode by mutableStateOf(prefs.getBoolean("relayMode", false))
        private set
    // Opening the app also brings the relay back if something stopped it (update, force stop). Starting twice is harmless.
    init { if (relayMode) RelayService.start(getApplication<Application>()) }
    fun toggleRelayMode(on: Boolean) {
        relayMode = on
        prefs.edit().putBoolean("relayMode", on).apply()
        val ctx = getApplication<Application>()
        if (on) RelayService.start(ctx) else RelayService.stop(ctx)
        message = if (on) tr("這台已設為家中喚醒中繼，請留在家裡 Wi-Fi、開著 Tailscale", "This phone is now the home wake relay. Keep it on home Wi-Fi with Tailscale on.") else tr("已關閉家中喚醒中繼", "Home wake relay turned off")
    }
    var wol by mutableStateOf(prefs.getString("wolMac", null)?.let { Wol(it, prefs.getString("wolBc", "") ?: "", prefs.getString("wolIp", "") ?: "") })
    var online by mutableStateOf(false)
    var message by mutableStateOf<String?>(null) // one-shot toast-like notice
    val agents = mapOf("opencode" to AgentState("opencode"), "claude" to AgentState("claude"), "codex" to AgentState("codex"))
    /** Pending-question counts per backend, for the badge on the nav item. */
    val pendingCount = mutableStateMapOf("opencode" to 0, "claude" to 0, "codex" to 0)


    private var events: EventSource? = null
    private var statusJob: Job? = null

    // ---- Data saving (the phone is often on weak mobile data outside) ----
    // App in background: no polling and no event stream at all. Foreground but not on the PC tab: a tiny /api/ping
    // every 30 s instead of the full status every 5 s. The event stream itself only carries a 10-byte ping every 20 s.
    private var foreground = true
    private var statusVisible = true

    // ---- Typing into the PC (the 傳文字 panel) ----
    // Commands go through one channel and are sent in small batches.
    private val inputCh = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    init {
        viewModelScope.launch {
            while (true) {
                val batch = mutableListOf(inputCh.receive())
                while (true) {
                    val n = inputCh.tryReceive().getOrNull() ?: break
                    if (n.startsWith("move ") && batch.last().startsWith("move ")) batch[batch.lastIndex] = n else batch.add(n)
                }
                runCatching { api?.input(batch) }.onFailure { message = tr("操作沒送出：${it.message}", "Not sent: ${it.message}") }
                delay(30)
            }
        }
    }
    fun input(vararg cmds: String) { cmds.forEach { inputCh.trySend(it) } }
    fun typeText(t: String) {
        if (t.isNotEmpty()) input("text " + android.util.Base64.encodeToString(t.toByteArray(), android.util.Base64.NO_WRAP))
    }

    /**
     * Paused: no automatic traffic at all (no status polling, no event stream, no chat following),
     * but the PC address and code stay saved. Manual buttons still work. Kept across app restarts.
     */
    /** AI tools the user chose to hide (Settings), on top of the ones the PC does not have. */
    var hidden by mutableStateOf(prefs.getStringSet("hiddenTools", emptySet())!!.toSet())
        private set
    fun setShown(backend: String, show: Boolean) {
        hidden = if (show) hidden - backend else hidden + backend
        prefs.edit().putStringSet("hiddenTools", hidden).apply()
    }
    /** AI tools the PC offers. Remembered from the last status, so a phone that cannot reach the PC (Tailscale off)
     *  keeps showing the same tabs instead of every tool. Before the first status: OpenCode and Claude. */
    var backends by mutableStateOf(prefs.getString("backends", null)?.split(',')?.filter { it.isNotBlank() }?.toSet() ?: setOf("opencode", "claude"))
        private set
    fun toolShown(backend: String) = backend !in hidden && backend in backends

    var paused by mutableStateOf(prefs.getBoolean("paused", false))
        private set
    /**
     * Auto pause (v0.11.0, user asked): the app is open but nobody touched it for 10 minutes and no AI reply is
     * running -> stop all traffic like 暫停. Not saved; the next touch anywhere resumes at once.
     */
    var autoPaused by mutableStateOf(false)
        private set
    private var lastTouch = System.currentTimeMillis()
    /** When the open chat last changed. A chat the PC is running (not started from the phone) shows busy=false,
     *  so without this the 10-minute idle pause stopped updates while the user was just reading along. */
    private var lastChatChange = 0L
    fun touched() {
        lastTouch = System.currentTimeMillis()
        if (autoPaused) { autoPaused = false; paused = false; if (api != null && foreground) connect() }
    }
    init {
        viewModelScope.launch {
            while (true) {
                delay(30_000)
                val aiRunning = agents.values.any { ag -> ag.sending || ag.sessions.any { it.busy } } ||
                    System.currentTimeMillis() - lastChatChange < 3 * 60_000L
                if (foreground && !paused && api != null && !aiRunning && System.currentTimeMillis() - lastTouch > 10 * 60_000L) {
                    autoPaused = true; paused = true
                    statusJob?.cancel(); events?.cancel(); events = null
                }
            }
        }
    }
    fun pauseConnection(p: Boolean) {
        autoPaused = false
        paused = p
        prefs.edit().putBoolean("paused", p).apply()
        if (p) { statusJob?.cancel(); events?.cancel(); events = null }
        else if (api != null && foreground) connect()
    }

    private var lastAiActivity = 0L
    fun setForeground(on: Boolean) {
        if (on == foreground) return
        foreground = on
        if (api == null) return
        val ctx = getApplication<Application>()
        if (on) {
            WatchService.stop(ctx) // the app shows everything itself now
            if (!paused) { connect(); refreshAllSessionsQuiet() }
        } else {
            // Background: no network at all (user: "don't use the network when I'm not using it"). The one exception:
            // an AI reply is still running, so a short-lived watcher waits for it and notifies, then stops.
            statusJob?.cancel(); events?.cancel(); events = null
            // Also counts AI activity seen in the last 2 minutes (the session list refreshes a few seconds late);
            // the watcher asks the PC once and stops right away if nothing is running.
            val aiRunning = agents.values.any { ag -> ag.sending || ag.sessions.any { it.busy } } ||
                System.currentTimeMillis() - lastAiActivity < 120_000
            if (aiRunning && online && !paused) WatchService.start(ctx, "ai")
        }
    }

    /**
     * Idle refresh interval while the app is open: 10 s on Wi-Fi / unmetered, 30 s on mobile data.
     * In the background nothing refreshes at all; opening the app refreshes once right away.
     */
    private fun onWifi(): Boolean {
        val cm = getApplication<Application>().getSystemService(ConnectivityManager::class.java)
        return !runCatching { cm.isActiveNetworkMetered }.getOrDefault(true)
    }
    private fun idleMs(): Long {
        return if (!onWifi()) 30_000L else 3_000L // v0.11.0: Wi-Fi 10 s -> 3 s (user wanted faster updates on Wi-Fi)
    }

    private fun refreshAllSessionsQuiet() {
        val a = api ?: return
        for (ag in agents.values) if (ag.sessions.isNotEmpty() || ag.currentId != null) viewModelScope.launch {
            runCatching { setSessions(ag, a.sessions(ag.backend)) }
            if (ag.currentId != null) loadMessages(ag, quiet = true)
        }
    }

    fun setStatusVisible(on: Boolean) {
        if (on == statusVisible) return
        statusVisible = on
        if (on && api != null && foreground) viewModelScope.launch { refreshStatus() }
    }

    /**
     * Pinned session ids per backend. v0.10.1: the PC keeps the one list (server/pins.json) so phone and tablet match;
     * the copy in prefs is only a cache for showing pins before the PC answers. The first device to connect seeds
     * the PC's list with its old local pins; after that the PC's list always wins (user's choice).
     */
    val pins = mutableStateMapOf<String, Set<String>>().apply {
        listOf("opencode", "claude").forEach { put(it, prefs.getStringSet("pins_$it", emptySet())!!.toSet()) }
    }
    private fun applyPins(t: Triple<List<String>, List<String>, Boolean>) {
        pins["opencode"] = t.first.toSet(); pins["claude"] = t.second.toSet()
        prefs.edit().putStringSet("pins_opencode", t.first.toSet()).putStringSet("pins_claude", t.second.toSet()).apply()
    }
    fun syncPins() {
        val a = api ?: return
        viewModelScope.launch {
            runCatching {
                var t = a.pins()
                if (!t.third) t = a.seedPins(pins["opencode"].orEmpty(), pins["claude"].orEmpty())
                applyPins(t)
            }
        }
    }
    fun togglePin(agent: AgentState, id: String) {
        val cur = pins[agent.backend].orEmpty()
        val on = id !in cur
        pins[agent.backend] = if (on) cur + id else cur - id // show at once; the PC's answer replaces it
        guard { a -> applyPins(a.setPin(agent.backend, id, on)) }
    }


    init { if (api != null && !paused) connect() }

    fun saveConnection(h0: String, t0: String, onDone: (Boolean) -> Unit) {
        val h = normalizeHost(h0); val t = t0.trim()
        val candidate = Api(h, t)
        viewModelScope.launch {
            val ok = runCatching { candidate.status() }
            if (ok.isSuccess) {
                host = h; token = t
                prefs.edit().putString("host", h).putString("token", t).apply()
                api = candidate
                connect()
                onDone(true)
            } else {
                message = explainConnectError(ok.exceptionOrNull())
                onDone(false)
            }
        }
    }

    /** Pairing link from the PC's QR code: remotedeck://pair?host=100.x.y.z:7420&token=... */
    fun pairFromLink(link: String, onDone: (Boolean) -> Unit = {}) {
        val u = runCatching { android.net.Uri.parse(link.trim()) }.getOrNull()
        val h = u?.takeIf { it.scheme == "remotedeck" && it.host == "pair" }?.getQueryParameter("host")
        val t = u?.getQueryParameter("token")
        if (h.isNullOrBlank() || t.isNullOrBlank()) { message = tr("這不是 RemoteDeck 的配對 QR code", "This is not a RemoteDeck pairing QR code"); onDone(false); return }
        saveConnection(h, t, onDone)
    }

    fun forget() {
        events?.cancel(); statusJob?.cancel()
        prefs.edit().clear().apply()
        api = null; status = null; online = false
    }

    private fun connect() {
        statusJob?.cancel()
        statusJob = viewModelScope.launch {
            while (true) {
                val a = api ?: break
                if (statusVisible || !online) refreshStatus()
                else if (!runCatching { a.ping() }.getOrDefault(false)) online = false
                delay(idleMs())
            }
        }
        openEvents()
        syncPins()
    }

    private fun openEvents() {
        if (!foreground) return
        val a = api ?: return
        events?.cancel()
        events = a.events(
            onEvent = { ev ->
                if (ev.optString("type") == "pins") { syncPins(); return@events }
                val backend = ev.optString("backend")
                val sid = ev.optString("sessionId")
                val agent = agents[backend] ?: return@events
                viewModelScope.launch {
                    when (ev.optString("type")) {
                        "changed" -> {
                            lastAiActivity = System.currentTimeMillis()
                            if (sid == agent.currentId) loadMessages(agent, quiet = true)
                            ev.optString("error").takeIf { it.isNotBlank() && it != "null" }?.let { message = it }
                            refreshSessionsDebounced(agent)
                        }
                        "pending" -> refreshPending(agent)
                    }
                }
            },
            onClosed = {
                viewModelScope.launch { delay(3000); if (api === a && foreground && !paused) openEvents() }
            },
        )
    }

    suspend fun refreshStatus() {
        val a = api ?: return
        val r = runCatching { a.status() }
        checkRelay()
        val cameBack = r.isSuccess && !online
        online = r.isSuccess
        // PC just came back (reboot, wake, network change): reopen the event stream and reload what's on screen.
        if (cameBack) {
            openEvents()
            agents.values.forEach { ag ->
                if (ag.sessions.isNotEmpty() || ag.currentId != null) refreshSessions(ag)
                if (ag.currentId != null) viewModelScope.launch { loadMessages(ag, quiet = true) }
            }
        }
        r.getOrNull()?.let { st ->
            status = st
            val on = st.backends.filterValues { it }.keys
            if (on != backends) { backends = on; prefs.edit().putString("backends", on.joinToString(",")).apply() }
            st.relay?.takeIf { it.addr.isNotBlank() && it.addr != relay?.addr }?.let { r ->
                relay = r
                prefs.edit().putString("relayAddr", r.addr).putString("relayName", r.name).apply()
                relayChecked = 0L
            }
            st.wol?.takeIf { it.mac.isNotBlank() && it != wol }?.let { w ->
                wol = w
                prefs.edit().putString("wolMac", w.mac).putString("wolBc", w.broadcast).putString("wolIp", w.lanIp).apply()
            }
        }
    }

    private fun guard(block: suspend (Api) -> Unit) {
        val a = api ?: return
        viewModelScope.launch {
            runCatching { block(a) }.onFailure { message = it.message ?: tr("發生錯誤", "Something went wrong") }
        }
    }

    fun lock() = guard { it.lock(); message = tr("電腦已鎖定", "PC locked") }
    // The PC goes into Modern Standby ~2 s after replying, so show it offline right away: 喚醒電腦 lights up at once.
    fun sleep() = guard { it.sleep(); message = tr("電腦即將休眠，約半分鐘後完全關機", "The PC will hibernate in about 30 seconds"); online = false }
    /**
     * Wake the sleeping PC. Sends the WoL packet from this phone (works on home Wi-Fi) and, if a home relay is
     * known, also asks the relay to send it from inside the home network (works from anywhere over Tailscale).
     */
    fun wakeOnLan() {
        val w = wol
        val r = relay
        if (w == null && r == null) { message = tr("還沒有喚醒資訊：電腦醒著時先連線一次", "No wake info yet: connect once while the PC is awake"); return }
        if (online) { message = tr("電腦現在是醒著的，不用喚醒。要讓它睡，按「休眠」", "The PC is already awake. Press Hibernate to put it to sleep."); return }
        viewModelScope.launch {
            if (w != null) runCatching { sendMagicPacket(w) }
            val viaRelay = r?.let { runCatching { relayWake(it.addr, token) } }
            message = when {
                viaRelay?.isSuccess == true -> tr("已請家裡的中繼手機喚醒電腦，醒了會通知你（約 30 秒～1 分鐘）", "Asked the home relay phone to wake the PC. You'll be notified when it's up (30 s to 1 min).")
                viaRelay != null -> tr("中繼手機沒回應（${viaRelay.exceptionOrNull()?.message}）；在家裡 Wi-Fi 的話仍已直接送出喚醒", "Relay phone did not answer (${viaRelay.exceptionOrNull()?.message}); a wake packet was still sent directly in case you are on home Wi-Fi")
                else -> tr("已送出喚醒封包，醒了會通知你（沒有中繼手機時，手機要在家裡 Wi-Fi）", "Wake packet sent. You'll be notified when the PC is up (without a relay phone you must be on home Wi-Fi).")
            }
            if (w != null || viaRelay?.isSuccess == true) WatchService.start(getApplication(), "wake")
        }
    }
    /** Types text into whatever box is focused on the PC (Chinese works: sent as Unicode, not key presses). */
    fun sendText(t: String, enter: Boolean) {
        if (t.isEmpty() && !enter) return
        typeText(t)
        if (enter) input("tap 13") // Enter (virtual-key 13)
        message = tr("已傳到電腦", "Sent to the PC")
    }    fun startModel(id: String) = guard { it.modelStart(id); message = tr("模型啟動中，約需 30 秒", "Starting the model, about 30 seconds"); delay(4000); refreshStatus() }
    fun stopModel(id: String) = guard { it.modelStop(id); delay(1000); refreshStatus() }

    // ---------- clipboard & files (network only when a button is pressed) ----------
    fun clipToPc(text: String) {
        if (text.isEmpty()) { message = tr("手機剪貼簿是空的", "The phone clipboard is empty"); return }
        guard { it.setClipboard(text); message = tr("已放到電腦的剪貼簿（${text.length} 字），在電腦按 Ctrl+V 貼上", "Copied to the PC clipboard (${text.length} chars). Press Ctrl+V on the PC.") }
    }
    fun clipFromPc(onText: (String) -> Unit) = guard { a ->
        val t = a.clipboard()
        if (t.isEmpty()) message = tr("電腦剪貼簿沒有文字", "The PC clipboard has no text") else { onText(t); message = tr("已複製電腦剪貼簿（${t.length} 字）", "Copied the PC clipboard (${t.length} chars)") }
    }
    var pcFiles by mutableStateOf<List<PcFile>?>(null)
    var pcDir by mutableStateOf("")
    var transfer by mutableStateOf<String?>(null) // what is being sent/received right now, for the progress line
    fun loadFiles() = guard { a -> val (d, f) = a.files(); pcDir = d; pcFiles = f }
    fun uploadFiles(uris: List<android.net.Uri>) {
        val a = api ?: return
        if (uris.isEmpty()) return
        val cr = getApplication<Application>().contentResolver
        viewModelScope.launch {
            var ok = 0
            for ((i, u) in uris.withIndex()) {
                val name = fileName(u)
                transfer = tr("傳送中 ${i + 1}/${uris.size}：$name", "Sending ${i + 1}/${uris.size}: $name")
                val size = runCatching { cr.openAssetFileDescriptor(u, "r")?.use { it.length } }.getOrNull() ?: -1L
                val body = object : okhttp3.RequestBody() {
                    override fun contentType() = null
                    override fun contentLength() = size
                    override fun writeTo(sink: okio.BufferedSink) { cr.openInputStream(u)!!.use { inp -> sink.outputStream().let { inp.copyTo(it) } } }
                }
                runCatching { a.upload(name, body) }.onSuccess { ok++ }.onFailure { message = tr("「$name」傳送失敗：${it.message}", "\"$name\" failed: ${it.message}") }
            }
            transfer = null
            if (ok > 0) message = tr("已傳 $ok 個檔案到電腦的下載\\RemoteDeck 資料夾", "Sent $ok file(s) to Downloads\\RemoteDeck on the PC")
            if (pcFiles != null) runCatching { val (d, f) = a.files(); pcDir = d; pcFiles = f }
        }
    }
    private fun fileName(u: android.net.Uri): String {
        val cr = getApplication<Application>().contentResolver
        return runCatching {
            cr.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: u.lastPathSegment?.substringAfterLast('/') ?: "file"
    }
    /** Saves into the phone's Download folder (shows up in the Files app). */
    fun downloadFile(f: PcFile) {
        val a = api ?: return
        val app = getApplication<Application>()
        viewModelScope.launch {
            transfer = tr("下載中：${f.name}", "Downloading: ${f.name}")
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    val v = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Downloads.DISPLAY_NAME, f.name)
                        put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = app.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error(tr("無法建立檔案", "Could not create the file"))
                    try {
                        app.contentResolver.openOutputStream(uri)!!.use { a.download(f.name, it) }
                        app.contentResolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                    } catch (e: Exception) { app.contentResolver.delete(uri, null, null); throw e }
                    tr("手機的「下載」資料夾", "the Downloads folder")
                } else {
                    val dir = app.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)!!
                    java.io.File(dir, f.name).outputStream().use { a.download(f.name, it) }
                    dir.absolutePath
                }
            }.onSuccess { message = tr("已存到$it：${f.name}", "Saved to $it: ${f.name}") }.onFailure { message = tr("下載失敗：${it.message}", "Download failed: ${it.message}") }
            transfer = null
        }
    }

    /** Set when the user taps an AI notification; the main screen switches to that chat. */
    var openRequest by mutableStateOf<Pair<String, String>?>(null)

    // ---------- agents ----------
    fun refreshSessions(agent: AgentState) = guard { a ->
        agent.loading = true
        try { setSessions(agent, a.sessions(agent.backend)) } finally { agent.loading = false }
        // The refresh button also reloads the open conversation (it may be running on the PC, e.g. in the desktop app).
        if (agent.currentId != null) loadMessages(agent, quiet = true)
        refreshPending(agent)
    }

    private val sessionsJobs = mutableMapOf<String, Job>()
    private fun refreshSessionsDebounced(agent: AgentState) {
        sessionsJobs[agent.backend]?.cancel()
        sessionsJobs[agent.backend] = viewModelScope.launch {
            delay(1500)
            val a = api ?: return@launch
            runCatching { setSessions(agent, a.sessions(agent.backend)) }
        }
    }

    /** Only replace the list when it really changed, so polling does not redraw the whole list every 2 s. */
    private fun setSessions(agent: AgentState, list: List<Session>) { if (list != agent.sessions) agent.sessions = list }

    /** Deletes a conversation on the PC (cannot be undone). The list updates at once; the pin is dropped too. */
    fun deleteSession(agent: AgentState, id: String) = guard { a ->
        a.deleteSession(agent.backend, id)
        agent.sessions = agent.sessions.filterNot { it.id == id }
        if (agent.currentId == id) openSession(agent, null)
        if (id in pins[agent.backend].orEmpty()) togglePin(agent, id)
        message = tr("已刪除對話", "Chat deleted")
    }

    fun openSession(agent: AgentState, id: String?) {
        agent.currentId = id
        agent.messages = emptyList()
        if (id != null) viewModelScope.launch { loadMessages(agent, quiet = false); refreshPending(agent) }
    }

    /**
     * While a conversation is open: every 2 s on Wi-Fi / 5 s on mobile data, fetch the (small) session list and reload the messages only if this
     * session's "updated" time moved. Catches replies to conversations driven from the PC (Claude desktop app,
     * OpenCode desktop), which send no events to RemoteDeck. Stops when the chat closes or the app goes to background.
     */
    suspend fun followChat(agent: AgentState) {
        val id = agent.currentId ?: return
        var last = agent.current?.updated ?: 0L
        while (agent.currentId == id) {
            // v0.11.1: 1 s on Wi-Fi, 5 s on mobile data. One poll = the session list (~4-13 KB), server answers in <0.1 s.
            // (v0.11.0 compared idleMs() with 10 s, which broke when Wi-Fi went to 3 s and made it 5 s everywhere.)
            delay(if (onWifi()) 1000 else 5000)
            if (!foreground || paused || agent.currentId != id) continue
            val a = api ?: continue
            val list = runCatching { a.sessions(agent.backend) }.getOrNull() ?: continue
            setSessions(agent, list)
            val now = list.firstOrNull { it.id == id }?.updated ?: continue
            if (now != last) { last = now; lastChatChange = System.currentTimeMillis(); loadMessages(agent, quiet = true) }
        }
    }

    private suspend fun loadMessages(agent: AgentState, quiet: Boolean) {
        val a = api ?: return
        val id = agent.currentId ?: return
        if (!quiet) agent.loading = true
        runCatching { a.messages(agent.backend, id) }
            .onSuccess { if (agent.currentId == id && it != agent.messages) agent.messages = it }
            .onFailure { if (!quiet) message = it.message }
        agent.loading = false
    }

    private suspend fun refreshPending(agent: AgentState) {
        val a = api ?: return
        runCatching { a.pending(agent.backend) }.onSuccess { all ->
            pendingCount[agent.backend] = all.size
            agent.pending = all.filter { it.sessionId == agent.currentId }
        }
    }

    /**
     * [onFail] gets the text and images back when the message did not reach the PC (connection dropped), so the
     * chat screen can put them back in the input box and the user just presses 送出 again.
     */
    fun send(agent: AgentState, text: String, images: List<Attachment> = emptyList(), onFail: (String, List<Attachment>) -> Unit = { _, _ -> }) {
        val id = agent.currentId ?: return
        if (text.isBlank() && images.isEmpty()) return
        val a = api ?: return
        agent.sending = true
        // Show the message right away; the server event will replace it with the real list.
        val files = images.filter { it.preview == null }.joinToString("\n") { "📎 " + it.name }
        val shown = listOfNotNull(listOf(text, files).filter { it.isNotBlank() }.joinToString("\n").takeIf { it.isNotBlank() }?.let { Part("text", it) }) +
            images.filter { it.preview != null }.map { Part("image", src = "local:" + it.id) }
        images.forEach { im -> im.preview?.let { localImages[im.id] = it } }
        val localId = "local-${System.nanoTime()}"
        agent.messages = agent.messages + Message(localId, "user", shown)
        viewModelScope.launch {
            runCatching { a.prompt(agent.backend, id, text, images) }
                .onSuccess { agent.sessions = agent.sessions.map { if (it.id == id) it.copy(busy = true) else it } }
                .onFailure {
                    agent.messages = agent.messages.filterNot { m -> m.id == localId }
                    onFail(text, images)
                    message = tr("沒送出去（${it.message ?: "連線中斷"}），訊息已放回輸入框，再按一次送出", "Not sent (${it.message ?: "connection lost"}). Your message is back in the box: press Send again.")
                }
            agent.sending = false
        }
    }
    fun rename(agent: AgentState, id: String, title: String) {
        val t = title.trim()
        if (t.isEmpty()) return
        agent.sessions = agent.sessions.map { if (it.id == id) it.copy(title = t) else it } // show at once
        guard { a -> a.rename(agent.backend, id, t); message = tr("已改名為「$t」", "Renamed to \"$t\"") }
    }

    fun newSession(agent: AgentState, cwd: String, text: String, model: String?) = guard { a ->
        agent.sending = true
        try {
            val id = a.createSession(agent.backend, cwd, text, model)
            agent.sessions = a.sessions(agent.backend)
            openSession(agent, id)
        } finally { agent.sending = false }
    }

    fun interrupt(agent: AgentState) = guard { a -> agent.currentId?.let { a.interrupt(agent.backend, it) }; message = tr("已要求停止", "Stop requested") }

    /** How full the open chat's context is. Quiet on failure: it is only a hint. */
    fun loadContext(agent: AgentState) {
        val a = api ?: return; val id = agent.currentId ?: return
        viewModelScope.launch { runCatching { a.context(agent.backend, id) }.onSuccess { if (agent.currentId == id) agent.context = it } }
    }
    /** Plan quota for this AI tool (the PC keeps it 2 minutes, so asking often is cheap). */
    fun loadLimits(agent: AgentState) {
        val a = api ?: return
        viewModelScope.launch { runCatching { a.limits(agent.backend) }.onSuccess { agent.limits = it } }
    }
    fun loadOptions(agent: AgentState) {
        val a = api ?: return; val id = agent.currentId ?: return
        viewModelScope.launch { runCatching { a.options(agent.backend, id) }.onSuccess { if (agent.currentId == id) agent.options = it } }
    }
    fun setEffort(agent: AgentState, effort: String) = guard { a ->
        val id = agent.currentId ?: return@guard
        a.setOptions(agent.backend, id, effort = effort)
        agent.options = agent.options?.copy(effort = effort)
        message = tr("思考強度：${effortLabel(effort)}", "Thinking: ${effortLabel(effort)}")
    }
    fun setMode(agent: AgentState, mode: AgentMode) = guard { a ->
        val id = agent.currentId ?: return@guard
        a.setOptions(agent.backend, id, mode = mode.id)
        agent.options = agent.options?.copy(mode = mode.id)
        message = tr("模式：${mode.name}", "Mode: ${mode.name}")
    }
    fun loadCommands(agent: AgentState) = guard { a -> if (agent.commands == null) agent.commands = a.commands(agent.backend, agent.current?.cwd ?: "") }

    fun loadModels(agent: AgentState) = guard { a -> if (agent.models.isEmpty()) agent.models = a.models(agent.backend) }

    fun setModel(agent: AgentState, model: String) = guard { a ->
        val id = agent.currentId ?: return@guard
        a.setModel(agent.backend, id, model)
        agent.sessions = agent.sessions.map { if (it.id == id) it.copy(model = model) else it }
        message = tr("已切換模型", "Model changed")
    }

    fun answerPermission(p: Pending, optionId: String) = guard { a ->
        a.answerPermission(p.backend, p.id, optionId)
        agents[p.backend]?.let { refreshPending(it) }
    }

    fun answerForm(p: Pending, answers: Map<String, Any>) = guard { a ->
        a.answerForm(p.backend, p.id, answers)
        agents[p.backend]?.let { refreshPending(it) }
    }

    override fun onCleared() { events?.cancel(); statusJob?.cancel(); inputCh.close() }
}

/** Short label for a thinking-effort value ("" = the model's default). */
fun effortLabel(e: String) = when (e) {
    "" -> tr("預設", "Default"); "minimal" -> tr("最少", "Minimal"); "low" -> tr("低", "Low"); "medium" -> tr("中", "Medium")
    "high" -> tr("高", "High"); "xhigh" -> tr("很高", "Extra high"); "max" -> tr("最高", "Max"); else -> e
}

/** "1.0.10" > "1.0.9": compares number by number. */
fun newerVersion(a: String, b: String): Boolean {
    val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
    return false
}
