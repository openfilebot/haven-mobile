package haven.mobile.app

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.rememberNavController
import com.reown.appkit.client.AppKit
import dagger.hilt.android.AndroidEntryPoint
import haven.mobile.core.design.HavenTheme
import haven.mobile.core.domain.watchItemIdFromUrl
import haven.mobile.core.xmtp.ShoutboxProtocol
import haven.mobile.core.xmtp.ShoutboxRepository
import haven.mobile.feature.onboarding.friendlyConnectError
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var playbackCache: haven.mobile.core.cache.HavenCacheImpl

    private val localNetwork = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { playbackCache.refreshLanPermission() }

    private fun requestPlaybackLan() {
        if (!playbackCache.needsLanPermission.value || android.os.Build.VERSION.SDK_INT < 37) return
        val history = getSharedPreferences("playback-permissions", 0)
        if (history.getBoolean("lan-requested", false)) return
        history.edit().putBoolean("lan-requested", true).apply()
        localNetwork.launch(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    @Inject
    lateinit var shoutboxRepository: ShoutboxRepository

    /**
     * A watch link (`/watch?v=<entityKey>` share links and `haven://watch`) waiting
     * for the shell to route it. Staged here rather than navigating directly: at
     * intent time there may be no NavController yet (cold start), and routing must
     * wait until an identity is active anyway (see `HavenApp`). Consumed once.
     */
    private val pendingWatchItemId = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        try { StartupTracer.log(this, "MainActivity.onCreate start") } catch (_: Exception) {}
        // Draw behind the status and navigation bars; `Scaffold` in HavenScreen consumes the
        // insets, so content stays clear of them while the background runs edge to edge.
        try {
            // The app stays dark even when Android is in light mode.
            val darkSurface = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            enableEdgeToEdge(statusBarStyle = darkSurface, navigationBarStyle = darkSurface)
        } catch (e: Throwable) {
            try { StartupTracer.log(this, "enableEdgeToEdge failed", e.stackTraceToString().take(600)) } catch (_: Exception) {}
        }
        super.onCreate(savedInstanceState)
        try { StartupTracer.log(this, "MainActivity super.onCreate done") } catch (_: Exception) {}

        try { registerAppKit() } catch (e: Throwable) { try { StartupTracer.log(this, "registerAppKit Throwable", e.stackTraceToString().take(600)) } catch (_: Exception) {} }
        try { handleDeepLink(intent) } catch (e: Throwable) { try { StartupTracer.log(this, "handleDeepLink Throwable", e.stackTraceToString().take(600)) } catch (_: Exception) {} }
        try { maybeShowCrashDialog() } catch (e: Throwable) { try { StartupTracer.log(this, "maybeShowCrashDialog Throwable", e.stackTraceToString().take(600)) } catch (_: Exception) {} }

        try { StartupTracer.log(this, "MainActivity before setContent") } catch (_: Exception) {}
        // Pixel Tablet fix: rely on EarlyCrashHandler + LauncherActivity CrashActivity for
        // compose crashes (try/catch around @Composable calls is not supported by the compiler).
        // setContent outer catch shows a plain TextView if Compose itself fails to inflate.
        val startupFallback = try { StartupTracer.read(this)?.take(6000) } catch (_: Exception) { null }
        try {
            setContent {
                HavenTheme {
                    val navController = rememberNavController()
                    HavenApp(
                        needsLanPermission = playbackCache.needsLanPermission,
                        requestPlaybackLan = ::requestPlaybackLan,
                        navController = navController,
                        pendingWatchItemId = pendingWatchItemId,
                        onConsumeWatchLink = { pendingWatchItemId.value = null },
                    )
                }
            }
        } catch (e: Throwable) {
            try { StartupTracer.log(this, "setContent Throwable", e.stackTraceToString().take(800)) } catch (_: Exception) {}
            // Last resort: plain View so user can Share the log even if Compose is broken
            val crashText = "setContent failed:\n${e.stackTraceToString().take(8000)}\n\nStartup:\n${startupFallback ?: "no trace"}"
            try {
                val f = getExternalFilesDir(null)?.resolve("haven_crash.log") ?: filesDir.resolve("haven_crash.log")
                f.writeText(crashText)
            } catch (_: Exception) {}
            val tv = android.widget.TextView(this).apply {
                text = "OpenFileBot hit a problem starting its screens. Please restart the app — " +
                    "if it keeps happening, share this log with whoever maintains your build.\n\n$crashText"
                setTextIsSelectable(true); setPadding(32,32,32,32)
            }
            setContentView(tv)
        }
        try { StartupTracer.log(this, "MainActivity.onCreate end") } catch (_: Exception) {}
    }

    /**
     * AppKit needs the activity for Coinbase Wallet hand-off and deep-link return. It throws if
     * `AppKit.initialize` has not completed yet (blank `wallet.projectId`, or initialisation
     * still in flight), which is expected on a fresh install without configuration — onboarding
     * explains what to do, so this is logged rather than fatal.
     */
    private fun registerAppKit() {
        try {
            AppKit.register(this)
        } catch (e: Throwable) {
            try { StartupTracer.log(this, "AppKit.register Throwable", e.stackTraceToString().take(600)) } catch (_: Exception) {}
            Timber.w(e as? Exception ?: Exception(e.message, e), "AppKit.register skipped — wallet connect unavailable until configured")
        }
    }

    override fun onResume() {
        super.onResume()
        playbackCache.refreshLanPermission()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    /**
     * Incoming links, by kind:
     * - a watch link (dapp share link or `haven://watch`) stages its item id for
     *   `HavenApp` to route to the viewer once an identity is active;
     * - the WalletConnect return leg (`haven://connect?wc_ev=…`) goes to AppKit.
     */
    private fun handleDeepLink(intent: Intent?) {
        val dataString = intent?.dataString ?: return
        ShoutboxProtocol.parsePairingUri(dataString)?.let { pairing ->
            lifecycleScope.launch {
                shoutboxRepository.applyPairing(pairing)
                launch(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        "Paired with OpenFileBot room (${pairing.xmtpEnv})",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            return
        }
        watchItemIdFromUrl(dataString)?.let { id ->
            pendingWatchItemId.value = id
            return
        }
        if (!dataString.contains("wc_ev") && !dataString.contains("wc:")) return
        try {
            AppKit.handleDeepLink(dataString) { error ->
                lifecycleScope.launch(Dispatchers.Main) {
                    // Reader sees a sentence + next step (same mapper as onboarding);
                    // the raw cause goes to the log, never the toast.
                    try {
                        Timber.w(
                            error.throwable as? Exception
                                ?: Exception("wallet deep link failed", error.throwable),
                            "Wallet deep link failed",
                        )
                    } catch (_: Throwable) {
                    }
                    Toast.makeText(
                        this@MainActivity,
                        friendlyConnectError(error.throwable.message ?: ""),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        } catch (e: Throwable) {
            try { StartupTracer.log(this, "handleDeepLink Throwable", e.stackTraceToString().take(600)) } catch (_: Exception) {}
            Timber.w(e as? Exception ?: Exception(e.message, e), "Deep link ignored — AppKit not initialised")
        }
    }

    private fun maybeShowCrashDialog() {
        try {
            val crashLog = (getExternalFilesDir(null)?.resolve("haven_crash.log")
                ?: filesDir.resolve("haven_crash.log")).takeIf { it.exists() } ?: return
            val text = crashLog.readText().take(4000)
            crashLog.delete()
            android.app.AlertDialog.Builder(this)
                .setTitle("OpenFileBot recovered from a crash")
                // First thing back after a crash: reassurance, not a 4000-char trace.
                // The full log still rides along on Share for whoever debugs it.
                .setMessage(
                    "OpenFileBot closed unexpectedly last time. Your library and settings are " +
                        "stored on this device and are unaffected — tap Continue to carry on.",
                )
                // Continue is the primary action: carrying on is what a reader
                // who just crashed wants; sharing the log is the optional extra.
                .setPositiveButton("Continue", null)
                .setNeutralButton("Share log") { _, _ ->
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    startActivity(Intent.createChooser(intent, "Share crash log"))
                }
                .show()
        } catch (e: Throwable) {
            try { StartupTracer.log(this, "maybeShowCrashDialog Throwable", e.stackTraceToString().take(600)) } catch (_: Exception) {}
            Timber.w(e as? Exception ?: Exception(e.message, e), "Crash dialog skipped")
        }
    }

    override fun onDestroy() {
        try {
            AppKit.unregister()
        } catch (e: Throwable) {
            try { StartupTracer.log(this, "AppKit.unregister Throwable", e.stackTraceToString().take(600)) } catch (_: Exception) {}
            Timber.v(e as? Exception ?: Exception(e.message, e), "AppKit.unregister skipped")
        }
        super.onDestroy()
    }
}
