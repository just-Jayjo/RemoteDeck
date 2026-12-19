package app.remotedeck

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.sse.EventSource

/**
 * Short-lived background watcher. The user asked for no network use while the app is not being used, so nothing
 * polls in the background; this service runs only while there is something to wait for, then stops itself:
 *  - "ai":   the app went to the background while an AI reply was running. Listens to the PC's event stream and
 *            notifies when a reply is done or the AI asks a question. Stops when nothing is running (max 3 h).
 *  - "wake": the wake button was pressed. Pings the PC every 10 s and notifies when it is up (max 3 min).
 * Both stop at once when the app comes back to the foreground (the app shows everything itself then).
 */
class WatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var aiJob: Job? = null
    @Volatile private var wakeJob: Job? = null
    private var events: EventSource? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Lang.load(this)
        startForegroundNotice()
        val p = getSharedPreferences("remotedeck", Context.MODE_PRIVATE)
        val host = p.getString("host", "") ?: ""
        val token = p.getString("token", "") ?: ""
        if (host.isBlank() || token.isBlank()) { stopSelf(); return START_NOT_STICKY }
        val api = Api(host, token)
        when (intent?.getStringExtra("mode")) {
            "ai" -> if (aiJob == null) { aiStopped = false; aiJob = scope.launch { watchAi(api); aiJob = null; done() } }
            "wake" -> { wakeJob?.cancel(); wakeJob = scope.launch { watchWake(api); wakeJob = null; done() } }
            else -> done()
        }
        return START_NOT_STICKY
    }

    private suspend fun watchAi(api: Api) {
        withTimeoutOrNull(3 * 3600_000L) {
            var misses = 0
            while (isActive) {
                val r = runCatching { api.busy() }
                if (r.isFailure) { misses++; if (misses > 3) return@withTimeoutOrNull; delay(20_000); continue }
                misses = 0
                if (r.getOrThrow().first == 0) return@withTimeoutOrNull
                // Wait on the event stream until it closes (PC asleep / network change), then check again.
                val closed = kotlinx.coroutines.CompletableDeferred<Unit>()
                events = api.events(onEvent = { ev ->
                    when (ev.optString("type")) {
                        "done" -> {
                            val who = if (ev.optString("backend") == "claude") "Claude" else "OpenCode"
                            val err = ev.optString("error")
                            notifyUser(ev.optString("sessionId").hashCode(), if (err.isNotBlank()) tr("$who 出錯了", "$who hit an error") else tr("$who 回覆好了", "$who has replied"),
                                ev.optString("title").ifBlank { if (err.isNotBlank()) err else tr("點這裡看回覆", "Tap to see the reply") }, ev.optString("backend"), ev.optString("sessionId"))
                            scope.launch { delay(2000); if (runCatching { api.busy().first }.getOrDefault(1) == 0) closed.complete(Unit).also { stopAi() } }
                        }
                        "pending" -> if (ev.optBoolean("added")) {
                            val who = if (ev.optString("backend") == "claude") "Claude" else "OpenCode"
                            notifyUser(ev.optString("sessionId").hashCode() + 1, tr("$who 在等你回答", "$who is waiting for your answer"), tr("點這裡回覆", "Tap to answer"), ev.optString("backend"), ev.optString("sessionId"))
                        }
                    }
                }, onClosed = { closed.complete(Unit) })
                closed.await()
                events?.cancel(); events = null
                if (aiStopped) return@withTimeoutOrNull
                delay(5000)
            }
        }
    }
    @Volatile private var aiStopped = false
    private fun stopAi() { aiStopped = true; events?.cancel() }

    private suspend fun watchWake(api: Api) {
        val start = System.currentTimeMillis()
        delay(15_000) // the PC needs at least this long to come back from hibernate
        while (System.currentTimeMillis() - start < 3 * 60_000L) {
            if (runCatching { api.ping() }.getOrDefault(false)) {
                notifyUser(7500, tr("電腦醒了", "The PC is awake"), tr("可以連線了", "Ready to connect"), null, null)
                return
            }
            delay(10_000)
        }
        notifyUser(7500, tr("電腦 3 分鐘內沒有醒來", "The PC didn't wake within 3 minutes"), tr("可能中繼手機沒送到，或電腦已關機", "The relay may not have reached it, or the PC is shut down"), null, null)
    }

    // Each job clears its own field before calling this, so only the other job can keep the service alive.
    @Synchronized private fun done() {
        if (aiJob != null || wakeJob != null) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        events?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun channels(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT < 26) return
        nm.createNotificationChannel(NotificationChannel(CH_WATCH, tr("背景等待中", "Waiting in background"), NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, tr("完成通知", "Done notifications"), NotificationManager.IMPORTANCE_HIGH))
    }

    private fun builder(ch: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, ch) else @Suppress("DEPRECATION") Notification.Builder(this)

    private fun openApp(req: Int, backend: String?, sid: String?): PendingIntent {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (backend != null) i.putExtra("backend", backend).putExtra("sessionId", sid)
        return PendingIntent.getActivity(this, req, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun startForegroundNotice() {
        val nm = getSystemService(NotificationManager::class.java)
        channels(nm)
        val n = builder(CH_WATCH).setSmallIcon(R.drawable.ic_notify).setColor(0xFF2CE5F5.toInt()).setContentTitle(tr("RemoteDeck 等待中", "RemoteDeck is waiting"))
            .setContentText(tr("完成後會通知你，之後自動停止", "You'll be notified when it's done; this stops by itself")).setOngoing(true).setContentIntent(openApp(0, null, null)).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFY_ID, n)
    }

    private fun notifyUser(id: Int, title: String, text: String, backend: String?, sid: String?) {
        val nm = getSystemService(NotificationManager::class.java)
        channels(nm)
        nm.notify(id, builder(CH_ALERT).setSmallIcon(R.drawable.ic_notify).setColor(0xFF2CE5F5.toInt()).setContentTitle(title).setContentText(text)
            .setAutoCancel(true).setContentIntent(openApp(id, backend, sid)).build())
    }

    companion object {
        private const val CH_WATCH = "watch"
        private const val CH_ALERT = "alert"
        private const val NOTIFY_ID = 7499
        fun start(ctx: Context, mode: String) {
            val i = Intent(ctx, WatchService::class.java).putExtra("mode", mode)
            runCatching { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) }
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, WatchService::class.java)) }
    }
}
