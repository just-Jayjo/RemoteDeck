package app.remotedeck

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.ServerSocket
import java.net.Socket

/**
 * Home wake relay. An old Android phone left at home on Wi-Fi (with Tailscale on) runs this.
 *
 * Why: a Wake-on-LAN packet only travels inside the home network, and once the PC sleeps nothing at home answers
 * over Tailscale. This phone stays awake at home, so the phone outside asks it (over Tailscale) to send the packet.
 *
 * - Listens on RELAY_PORT for `POST /wake` with `Authorization: Bearer <connection code>` (same code as the PC).
 * - Only accepts Tailscale (100.64.0.0/10) and loopback addresses, like the PC server.
 * - Every 10 minutes, while the PC is awake, tells the PC its address (POST /api/relay) and refreshes the
 *   saved WoL info, so the outside phone always learns where the relay is.
 */
class RelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: ServerSocket? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Lang.load(this)
        startForegroundNotice()
        if (server == null) {
            scope.launch { listen() }
            scope.launch { registerLoop() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { server?.close() }
        scope.cancel()
        super.onDestroy()
    }

    private fun prefs() = getSharedPreferences("remotedeck", Context.MODE_PRIVATE)

    private fun startForegroundNotice() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, tr("家中喚醒中繼", "Home wake relay"), NotificationManager.IMPORTANCE_MIN))
        val n: Notification = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this))
            .setSmallIcon(R.drawable.ic_notify).setColor(0xFF2CE5F5.toInt())
            .setContentTitle(tr("RemoteDeck 家中喚醒中繼", "RemoteDeck home wake relay"))
            .setContentText(tr("在家待命，外面的手機可以透過這台喚醒電腦", "Standing by at home so your phone can wake the PC from anywhere"))
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFY_ID, n)
    }

    private suspend fun listen() {
        while (scope.isActive) {
            runCatching {
                ServerSocket(RELAY_PORT).use { ss ->
                    server = ss
                    while (scope.isActive) {
                        val sock = ss.accept()
                        scope.launch { runCatching { handle(sock) }; runCatching { sock.close() } }
                    }
                }
            }
            delay(5000) // port busy or socket closed: try again
        }
    }

    private suspend fun handle(sock: Socket) {
        sock.soTimeout = 5000
        val ip = sock.inetAddress.hostAddress ?: ""
        val allowed = ip == "127.0.0.1" || ip.startsWith("100.") && ip.split('.').getOrNull(1)?.toIntOrNull() in 64..127
        val reader = sock.getInputStream().bufferedReader()
        val requestLine = reader.readLine() ?: return
        var auth = ""
        while (true) {
            val h = reader.readLine() ?: break
            if (h.isEmpty()) break
            if (h.startsWith("Authorization:", ignoreCase = true)) auth = h.substringAfter(':').trim()
        }
        val token = prefs().getString("token", "") ?: ""
        val (code, body) = when {
            !allowed -> 403 to "forbidden"
            // Health check for the 主選單 relay card: alive, and ready (has the PC's WoL info) or not. No code needed.
            requestLine.startsWith("GET /ping ") -> if (savedWol() == null) 409 to "no wol info" else 200 to "ok"
            !Regex("^POST /wake(\\?delay=\\d{1,3})? ").containsMatchIn(requestLine) -> 404 to "not found"
            token.isBlank() || auth != "Bearer $token" -> 401 to "bad code"
            else -> {
                val w = savedWol()
                // ?delay=N: send N seconds from now. Lets the PC schedule its own wake-up before it sleeps
                // (used to test waking from Modern Standby, when nothing on the PC can run).
                val delaySec = Regex("delay=(\\d+)").find(requestLine)?.groupValues?.get(1)?.toInt()?.coerceIn(0, 600) ?: 0
                when {
                    w == null -> 409 to "no wol info"
                    delaySec > 0 -> {
                        scope.launch { awake(delaySec * 1000L + 20_000) { delay(delaySec * 1000L); wakeNow(w, "delayed $delaySec s") } }
                        200 to "scheduled $delaySec"
                    }
                    else -> { scope.launch { awake(20_000) { wakeNow(w, "now") } }; 200 to "ok" }
                }
            }
        }
        val out = "HTTP/1.1 $code X\r\nContent-Type: text/plain\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
        sock.getOutputStream().apply { write(out.toByteArray()); flush() }
    }

    /**
     * Keeps the CPU running while [block] works. With the screen off the phone's CPU sleeps and coroutine delays
     * stop counting (a 150 s delayed wake only fired when the user lit the screen), so the resends and the
     * delayed wake hold a partial wake lock. Timeout is a safety net; it is released as soon as [block] ends.
     */
    private suspend fun awake(timeoutMs: Long, block: suspend () -> Unit) {
        val wl = (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "RemoteDeck:relayWake")
        wl.acquire(timeoutMs)
        try { block() } finally { if (wl.isHeld) wl.release() }
    }

    /** Sends the magic packet a few times over ~6 s (a NIC coming out of a low-power state can miss the first one). */
    private suspend fun wakeNow(w: Wol, why: String) {
        repeat(3) { i ->
            runCatching { sendMagicPacket(w) }.onFailure { android.util.Log.w("RemoteDeckRelay", "send failed: ${it.message}") }
            if (i < 2) delay(3000)
        }
        android.util.Log.i("RemoteDeckRelay", "magic packet sent ($why)")
        prefs().edit().putLong("lastWake", System.currentTimeMillis()).apply()
    }

    private fun savedWol(): Wol? {
        val p = prefs()
        val mac = p.getString("wolMac", null) ?: return null
        return Wol(mac, p.getString("wolBc", "") ?: "", p.getString("wolIp", "") ?: "")
    }

    /** While the PC is awake: report this relay's address and keep the WoL info fresh. */
    private suspend fun registerLoop() {
        while (scope.isActive) {
            val p = prefs()
            val host = p.getString("host", "") ?: ""
            val token = p.getString("token", "") ?: ""
            val ip = tailscaleIp()
            if (host.isNotBlank() && token.isNotBlank() && ip != null) runCatching {
                val api = Api(host, token)
                api.registerRelay("$ip:$RELAY_PORT", Build.MODEL ?: "")
                api.status().wol?.takeIf { it.mac.isNotBlank() }?.let { w ->
                    p.edit().putString("wolMac", w.mac).putString("wolBc", w.broadcast).putString("wolIp", w.lanIp).apply()
                }
            }
            delay(10 * 60_000L)
        }
    }

    companion object {
        const val RELAY_PORT = 7421
        private const val CHANNEL = "relay"
        private const val NOTIFY_ID = 7421
        fun start(ctx: Context) {
            val i = Intent(ctx, RelayService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, RelayService::class.java)) }
    }
}

/** Restarts the relay after the old phone reboots or the app is updated (only if relay mode is on). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (context.getSharedPreferences("remotedeck", Context.MODE_PRIVATE).getBoolean("relayMode", false)) RelayService.start(context)
    }
}
