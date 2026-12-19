package app.remotedeck

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.viewmodel.compose.viewModel
import app.remotedeck.ui.*

class MainActivity : ComponentActivity() {
    /**
     * Phone: user asked to drop the white gesture-bar strip, so the navigation bar is hidden (swipe up to use it).
     * Tablet (smallest width >= 600 dp): do NOT hide it. On some tablets the system's own "hide indicator" setting
     * already removes the line in every other app, but an app that hides the bar gets it forced back as a white line
     * whenever the user swipes up (user: "other apps don't have it"). Leaving it alone lets the system setting apply.
     */
    private fun hideNavBar() {
        val c = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false // no grey scrim behind the bar
        if (resources.configuration.smallestScreenWidthDp >= 600) {
            c.show(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
            return
        }
        c.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.hide(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
    }
    // Android shows the bars again after the app comes back from the background; hide them again.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideNavBar()
    }

    /** Chat to open after the user taps an AI notification (backend, sessionId). */
    private val notified = mutableStateOf<Pair<String, String>?>(null)
    private fun readNotification(i: android.content.Intent?) {
        // Opened from the PC's pairing QR code (phone camera) -> connect with it.
        i?.data?.takeIf { it.scheme == "remotedeck" }?.let { vm.pairFromLink(it.toString()); return }
        val b = i?.getStringExtra("backend") ?: return
        notified.value = b to (i.getStringExtra("sessionId") ?: "")
    }
    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); readNotification(intent) }
    // Any touch or key press counts as "in use" (resets the 10-minute auto pause, and resumes it).
    private val vm by lazy { androidx.lifecycle.ViewModelProvider(this)[AppState::class.java] }
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean { if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) vm.touched(); return super.dispatchTouchEvent(ev) }
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean { vm.touched(); return super.dispatchKeyEvent(event) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        enableEdgeToEdge()
        hideNavBar()
        readNotification(intent)
        // Android 13+: notifications (AI reply done, PC awake) need the user's OK once.
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent {
            DeckTheme {
                val state: AppState = viewModel()
                LaunchedEffect(notified.value) { notified.value?.let { state.openRequest = it; notified.value = null } }
                // Stop all network traffic while the app is in the background.
                LifecycleStartEffect(state) { state.setForeground(true); onStopOrDispose { state.setForeground(false) } }
                Surface(Modifier.fillMaxSize(), color = Ink) {
                    if (state.api == null) SetupScreen(state) else MainScaffold(state)
                }
            }
        }
    }
}

/** Color of the bar's left-to-right sweep (blue → purple → orange) at position 0..1. Lit parts use the same sweep. */

private enum class Tab(val label: String, val icon: Int, val color: Color, val en: String? = null) {
    // Three tabs since v0.7.0: blue → purple → orange, left to right, so the bar reads as one smooth sweep (user's pick).
    // 傳輸 (clipboard + files) is last since v0.10.2 (user: indigo was too close to its neighbours); amber continues
    // the sweep: blue → purple → orange → amber.
    HOME("主選單", R.drawable.ic_nav_home, Blue, "Home"),
    OPENCODE("OpenCode", R.drawable.ic_nav_opencode, Violet), CLAUDE("Claude", R.drawable.ic_nav_claude, Coral),
    TRANSFER("傳輸", R.drawable.ic_nav_transfer, Amber, "Transfer")
}

@Composable
private fun MainScaffold(state: AppState) {
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(tab) { state.setStatusVisible(tab == Tab.HOME) }
    // Hide the tab of an AI tool the PC does not have (other people's PCs may have only one, or none).
    val tabs = Tab.entries.filter { t -> when (t) { Tab.OPENCODE -> state.toolShown("opencode"); Tab.CLAUDE -> state.toolShown("claude"); else -> true } }
    LaunchedEffect(tabs) { if (tab !in tabs) tab = Tab.HOME }
    LaunchedEffect(state.openRequest) {
        val (b, sid) = state.openRequest ?: return@LaunchedEffect
        state.openRequest = null
        tab = if (b == "claude") Tab.CLAUDE else Tab.OPENCODE
        state.agents[b]?.let { if (sid.isNotBlank()) state.openSession(it, sid) }
    }
    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); state.message = null }
    }
    // Back from a chat returns to the session list before leaving the app.
    val agentForTab = when (tab) { Tab.OPENCODE -> state.agents["opencode"]; Tab.CLAUDE -> state.agents["claude"]; else -> null }
    BackHandler(enabled = agentForTab?.currentId != null) { agentForTab?.let { state.openSession(it, null) } }

    BoxWithConstraints(Modifier.fillMaxSize().deckBackdrop(top = tab.color)) {
        // The screen tab was removed in v0.7.0: the user watches the PC with Moonlight (button on the main menu).
        val wide = maxWidth >= 720.dp // tablet / landscape: rail on the side, list + chat side by side
        val content: @Composable (Modifier) -> Unit = { m ->
            Column(m) {
            Box(Modifier.weight(1f)) {
                when (tab) {
                    Tab.HOME -> HomeScreen(state, onAgent = { b -> tab = if (b == "claude") Tab.CLAUDE else Tab.OPENCODE })
                    Tab.TRANSFER -> TransferScreen(state, wide)
                    Tab.OPENCODE -> AgentScreen(state, state.agents.getValue("opencode"), "OpenCode", wide)
                    Tab.CLAUDE -> AgentScreen(state, state.agents.getValue("claude"), "Claude", wide)
                }
            }
        }
            }
        val badge: (Tab) -> Int = { t ->
            when (t) { Tab.OPENCODE -> state.pendingCount["opencode"] ?: 0; Tab.CLAUDE -> state.pendingCount["claude"] ?: 0; else -> 0 }
        }
        val snack: @Composable () -> Unit = {
            SnackbarHost(snackbar) { d -> Snackbar(d, shape = ChamferM, containerColor = PanelHi, contentColor = Text1, actionColor = Accent) }
        }
        // Same bottom bar on phone and tablet (user preferred it over a side rail). `wide` only changes the chat layout.
        run {
            Scaffold(
                modifier = Modifier.fillMaxSize(), containerColor = Color.Transparent,
                snackbarHost = snack,
                bottomBar = {
                    Column(Modifier.background(Brush.verticalGradient(listOf(Panel, Ink)))) {
                        // Neon tube across the top of the bar: dim in all four colors; the current tab's segment is lit.
                        // One smooth left-to-right gradient through the four tab colors (each color centred on its tab).
                        val n = tabs.size
                        // Stops at the bar's ends and centre (not tab centres) so neighbouring colors blend over a longer stretch.
                        val stops = tabs.mapIndexed { i, t -> (if (n > 1) i / (n - 1f) else 0f) to t.color.copy(alpha = 0.9f) }.toTypedArray()
                        val tube = Brush.horizontalGradient(*stops)
                        Box(Modifier.fillMaxWidth().height(3.dp).background(tube)) {
                            Row(Modifier.fillMaxSize()) {
                                tabs.forEach { t ->
                                    val o = tabs.indexOf(t)
                                    // Lit segment fades out at both edges into the tube instead of a hard block.
                                    Box(Modifier.weight(1f).fillMaxHeight().then(if (t == tab) Modifier.background(Brush.horizontalGradient(0f to t.color.copy(alpha = 0f), 0.2f to t.color, 0.8f to t.color, 1f to t.color.copy(alpha = 0f))) else Modifier))
                                }
                            }
                        }
                        // Slim: 40 dp (was 64), icon and label side by side.
                        Row(Modifier.fillMaxWidth().navigationBarsPadding().height(40.dp)) {
                            tabs.forEach { t -> NavItem(tr(t.label, t.en ?: t.label), t.icon, t.color, tab == t, badge(t), vertical = false, Modifier.weight(1f).fillMaxHeight(), compactLabels = !wide, litFrom = t.color, litTo = t.color) { tab = t } }
                        }
                    }
                },
            ) { p -> content(Modifier.padding(p).consumeWindowInsets(p).imePadding().fillMaxSize()) }
        }
    }
}

/**
 * Nav item. Every icon keeps its own neon hue (dim when idle). The current tab lights up as a whole cell:
 * a glow pouring down from the lit tube segment above it, a larger icon and a glowing label.
 */
@Composable
private fun NavItem(label: String, icon: Int, color: Color, selected: Boolean, badge: Int, vertical: Boolean, modifier: Modifier, compactLabels: Boolean = false, litFrom: Color = color, litTo: Color = color, onClick: () -> Unit) {
    val c = if (selected) color else color.copy(alpha = 0.6f)
    val lit = if (!selected) Modifier
        else if (vertical) Modifier.background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.28f), Color.Transparent)))
        // Lit cell: the slice of the bar's blue → purple → orange sweep under this tab, brightened, fading downward.
        else Modifier
            .background(Brush.horizontalGradient(listOf(litFrom.copy(alpha = 0.42f), color.copy(alpha = 0.5f), litTo.copy(alpha = 0.42f))))
            .background(Brush.verticalGradient(listOf(Color.Transparent, Ink.copy(alpha = 0.55f))))
    Box(modifier.then(lit).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        if (selected && vertical) Box(Modifier.matchParentSize()) {
            Box(Modifier.align(Alignment.CenterStart).width(3.dp).fillMaxHeight().neonGlow(color, androidx.compose.ui.graphics.RectangleShape, radius = 10.dp, alpha = 1f).background(color))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            BadgedBox(badge = { if (badge > 0) Badge(containerColor = Signal, contentColor = Ink) { Text("$badge") } }) {
                Icon(painterResource(icon), contentDescription = label, tint = c, modifier = Modifier.size(if (selected) 20.dp else 17.dp))
            }
            // Label only on the current tab on narrow phones, so four tabs fit on one 48 dp line.
            if (selected || !compactLabels) {
                Spacer(Modifier.width(6.dp))
                Text(label, color = c, maxLines = 1,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Bold else null,
                        shadow = if (selected) neonShadow(color, 16f) else null))
            }
        }
    }
}
