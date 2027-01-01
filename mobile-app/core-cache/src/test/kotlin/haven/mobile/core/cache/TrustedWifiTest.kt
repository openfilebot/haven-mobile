package haven.mobile.core.cache

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TrustedWifiTest {
    private val wifi = WifiRoute(wifi = true, cellular = false, vpn = false, trusted = true, captive = false)
    private val ip = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 2)) as Inet4Address
    private val events = mutableListOf<String>()
    private val monitor = WifiBinding<String>({ events.add("revoke") }) { network, _ -> events.add(network) }

    @Test fun lostLinkDuringLibraryCheckDoesNotCrashOrRetainAuthorization() {
        var attempts = 0
        val probe = WifiBinding<String>({ events.add("revoke") }) { network, _ ->
            if (++attempts == 1) throw java.io.IOException("lost LAN")
            events.add(network)
        }
        probe.available("a")
        probe.capabilities("a", wifi)
        probe.address("a", ip)
        assertEquals(emptyList<String>(), events)
        probe.address("a", ip)
        probe.address("a", ip)
        assertEquals(listOf("a"), events)
    }

    @Test fun permissionGrantRetriesCurrentWifiOnceAndNeverRevivesLostNetwork() {
        var granted = false
        var pending = false
        val probe = WifiBinding<String>({}, { pending = it && !granted }) { network, _ ->
            if (!granted) throw SecurityException("permission required")
            events.add(network)
        }
        probe.available("wifi")
        probe.address("wifi", ip)
        probe.capabilities("wifi", wifi)
        assertEquals(true, pending)
        assertEquals(emptyList<String>(), events)
        granted = true
        probe.retry()
        probe.retry()
        assertEquals(false, pending)
        probe.lost("wifi")
        probe.retry()
        assertEquals(listOf("wifi"), events)
    }

    @Test fun requiresTrustedWifiAndPrivateAddressButNotInternet() {
        for (denied in listOf(wifi.copy(wifi = false), wifi.copy(cellular = true),
            wifi.copy(vpn = true), wifi.copy(trusted = false), wifi.copy(captive = true))) {
            var attempts = 0
            val check = WifiBinding<String>({}) { _, _ -> attempts++ }
            check.available("a")
            check.address("a", ip)
            check.capabilities("a", denied)
            assertEquals(0, attempts)
        }
        monitor.available("a")
        monitor.capabilities("a", wifi)
        monitor.address("a", InetAddress.getByAddress(byteArrayOf(1, 2, 3, 4)) as Inet4Address)
        assertEquals(emptyList<String>(), events)
        monitor.address("a", ip)
        monitor.capabilities("a", wifi)
        monitor.address("a", ip)
        assertEquals(listOf("a"), events)
    }

    @Test fun revokesOnTrustLossAndAddressReplacement() {
        monitor.available("a")
        monitor.address("a", ip)
        monitor.capabilities("a", wifi)
        monitor.capabilities("a", wifi.copy(trusted = false))
        monitor.capabilities("a", wifi)
        monitor.address("a", InetAddress.getByAddress(byteArrayOf(10, 0, 0, 3)) as Inet4Address)
        monitor.address("a", null)
        assertEquals(listOf("a", "revoke", "a", "revoke", "a", "revoke"), events)
    }

    @Test fun ignoresStaleEventsAndCannotRebindAfterClose() {
        monitor.available("a")
        monitor.address("a", ip)
        monitor.capabilities("a", wifi)
        monitor.available("b")
        monitor.lost("a")
        monitor.address("a", ip)
        monitor.capabilities("b", wifi)
        assertEquals(listOf("a", "revoke"), events)
        monitor.address("b", ip)
        monitor.lost("b")
        monitor.capabilities("b", wifi)
        monitor.close()
        monitor.available("c")
        monitor.capabilities("c", wifi)
        monitor.address("c", ip)
        assertEquals(listOf("a", "revoke", "b", "revoke"), events)
    }
}
