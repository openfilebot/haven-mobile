package haven.mobile.core.cache

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import cloud.filecoin.foc.cache.FocCache
import java.net.Inet4Address

internal data class WifiRoute(
    val wifi: Boolean,
    val cellular: Boolean,
    val vpn: Boolean,
    val trusted: Boolean,
    val captive: Boolean,
) {
    // Internet validation is deliberately irrelevant on an isolated home LAN.
    fun permitsDiscovery() = wifi && trusted && !cellular && !vpn && !captive
}

/** One binding per default network. Retire the previous generation before enabling another. */
internal class WifiBinding<N : Any>(
    private val revoke: () -> Unit,
    private val eligible: (Boolean) -> Unit = {},
    private val enable: (N, Inet4Address) -> Unit,
) {
    private var current: N? = null
    private var route: WifiRoute? = null
    private var source: Inet4Address? = null
    private var bound: Inet4Address? = null
    private var closed = false
    private var lost = false

    fun available(network: N) {
        if (closed || current == network) return
        if (current != null || lost) revoke()
        eligible(false)
        current = network
        lost = false
        route = null
        source = null
        bound = null
    }

    fun capabilities(network: N, next: WifiRoute) {
        if (closed || current != network) return
        val previous = route
        route = next
        val changed = previous != null && (previous.wifi != next.wifi ||
            previous.cellular != next.cellular || previous.vpn != next.vpn)
        reconcile(network, changed)
    }

    fun address(network: N, next: Inet4Address?) {
        if (closed || current != network) return
        source = next?.takeIf { it.isSiteLocalAddress }
        reconcile(network, false)
    }

    fun retry() {
        if (!closed) current?.let { reconcile(it, false) }
    }

    private fun reconcile(network: N, transportChanged: Boolean) {
        val target = source?.takeIf { route?.permitsDiscovery() == true }
        if (transportChanged || (bound != null && bound != target)) {
            bound = null
            revoke()
        }
        eligible(target != null)
        if (target == null || bound == target) return
        try {
            enable(network, target)
            bound = target
        } catch (_: java.io.IOException) {
            // foc-cache 0.16 checks the link again before binding. Loss is a local miss.
            bound = null
        } catch (_: RuntimeException) {
            // Android can withdraw a network or permission during the library's recheck.
            // Never retain a previous authorization or retry on a different transport.
            bound = null
        }
    }

    fun lost(network: N) {
        if (closed || current != network) return
        current = null
        bound = null
        eligible(false)
        lost = true
        revoke()
    }

    fun close() {
        closed = true
        eligible(false)
        current?.let { revoke() }
        current = null
    }
}

/** Only installs the library resolver. LocalFirst/LocalOnly decide when a miss needs it. */
internal class TrustedWifi private constructor(
    private val manager: ConnectivityManager,
    private val cache: FocCache,
    private val context: Context,
    private val pending: (Boolean) -> Unit,
) : ConnectivityManager.NetworkCallback(), AutoCloseable {
    private val binding = WifiBinding<Network>(cache::onNetworkChanged, { eligible ->
        pending(eligible && cache.needsLanPermission(context))
    }) { network, source ->
        cache.enableLanDiscovery(manager, network, source, 500, 3000L)
    }

    @Synchronized fun refreshPermission() = binding.retry()

    @Synchronized override fun onAvailable(network: Network) = binding.available(network)
    @Synchronized override fun onLost(network: Network) = binding.lost(network)

    @Synchronized override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
        binding.capabilities(network, WifiRoute(
            wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
            trusted = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED),
            captive = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
        ))
    }

    @Synchronized override fun onLinkPropertiesChanged(network: Network, links: LinkProperties) {
        binding.address(network, links.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress })
    }

    @Synchronized private fun start() {
        manager.registerDefaultNetworkCallback(this)
        // Seed before returning the cache for its first read. Subsequent events use callback data.
        val network = manager.activeNetwork ?: return
        val caps = manager.getNetworkCapabilities(network) ?: return
        val links = manager.getLinkProperties(network) ?: return
        if (manager.activeNetwork != network) return
        onAvailable(network)
        onCapabilitiesChanged(network, caps)
        onLinkPropertiesChanged(network, links)
    }

    override fun close() {
        synchronized(this) { binding.close() }
        try {
            manager.unregisterNetworkCallback(this)
        } catch (_: RuntimeException) {
            // Registration may have failed; late callbacks are ignored by the closed binding.
        }
    }

    companion object {
        fun attach(context: Context, cache: FocCache, pending: (Boolean) -> Unit): TrustedWifi? {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
            val monitor = TrustedWifi(manager, cache, context, pending)
            return try {
                monitor.start()
                monitor
            } catch (_: RuntimeException) {
                monitor.close()
                null
            }
        }
    }
}
