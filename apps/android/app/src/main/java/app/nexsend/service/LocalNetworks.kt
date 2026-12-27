package app.nexsend.service

import java.util.Locale

/** Which network interfaces and addresses count as "nearby". */
object LocalNetworks {
    /** Names the modem drivers give mobile data interfaces, as prefixes. Same list as the engine. */
    private val MOBILE_DATA_PREFIXES = listOf(
        "rmnet", "r_rmnet", "rev_rmnet", "ccmni", "pdp", "wwan", "wwp"
    )

    private val VPN_OR_VIRTUAL_PREFIXES = listOf(
        "tun", "tap", "wg", "utun", "tailscale", "zerotier", "ppp", "dummy", "veth", "docker", "br-"
    )

    fun isMobileData(interfaceName: String): Boolean {
        // Android adds a "v4-" interface on top of an IPv6-only mobile network.
        val name = interfaceName.lowercase(Locale.US).removePrefix("v4-")
        return MOBILE_DATA_PREFIXES.any { name.startsWith(it) }
    }

    fun isVpnOrVirtual(interfaceName: String): Boolean {
        val name = interfaceName.lowercase(Locale.US)
        return VPN_OR_VIRTUAL_PREFIXES.any { name.startsWith(it) }
    }

    /** `192.168.1` for `192.168.1.20`, or an empty string when there is no local network to scan. */
    fun subnetPrefixToScan(localIps: List<String>): String {
        val ip = localIps.firstOrNull()?.takeIf { it.count { c -> c == '.' } == 3 } ?: return ""
        return if (ip.startsWith("127.")) "" else ip.substringBeforeLast('.')
    }
}

/**
 * Tells real network changes from the many updates Android sends about an unchanged network, such
 * as a new signal strength. Only a change that can move devices in or out of reach is worth a scan.
 */
class NetworkChangeTracker {
    private data class Known(val transport: String? = null, val addresses: Set<String>? = null)

    private val networks = HashMap<Long, Known>()

    /** Returns true when the network is new or changed its kind, once its addresses are known. */
    @Synchronized
    fun transportSeen(network: Long, transport: String): Boolean =
        update(network) { it.copy(transport = transport) }

    /** Returns true when the network is new or got other addresses, once its kind is known. */
    @Synchronized
    fun addressesSeen(network: Long, addresses: Set<String>): Boolean =
        update(network) { it.copy(addresses = addresses) }

    /** Returns true the first time a known network is reported as gone. */
    @Synchronized
    fun lost(network: Long): Boolean = networks.remove(network) != null

    @Synchronized
    fun clear() = networks.clear()

    private fun update(network: Long, change: (Known) -> Known): Boolean {
        val before = networks[network] ?: Known()
        val after = change(before)
        networks[network] = after
        return after != before && after.transport != null && after.addresses != null
    }
}
