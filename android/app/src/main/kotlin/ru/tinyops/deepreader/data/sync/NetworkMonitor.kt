package ru.tinyops.deepreader.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The reachability and cost of the device's active network. */
interface NetworkMonitor {
    /** True while a usable network is active; the gate for sync and online-only actions. */
    val isOnline: StateFlow<Boolean>

    /** The reachability signal behind [isOnline]. */
    val hasNetwork: StateFlow<Boolean>

    /** True while the active network may charge for traffic, such as cellular. */
    val isMetered: StateFlow<Boolean>
}

/**
 * Tracks the default network through [ConnectivityManager].
 *
 * A network counts as reachable when it is not a captive portal and either
 * reports INTERNET or uses a Wi-Fi, Ethernet, VPN, or cellular transport, so a
 * self-hosted server on a LAN, a Tailscale peer, or a local model endpoint stays
 * usable without public internet validation. Actual request failures still map
 * to `ApiError.OfflineError`. The callback lives as long as the singleton, which
 * is the whole process lifetime.
 */
@Singleton
class ConnectivityNetworkMonitor @Inject constructor(
    @ApplicationContext context: Context
) : NetworkMonitor {
    private val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
    private val initial = connectivityManager.activeNetworkCapabilities()
    private val reachable = MutableStateFlow(initial.hasReachableNetwork())
    private val metered = MutableStateFlow(initial.isMeteredNetwork())

    @Volatile
    private var currentNetwork: Network? = connectivityManager?.activeNetwork

    override val hasNetwork: StateFlow<Boolean> = reachable.asStateFlow()
    override val isOnline: StateFlow<Boolean> = hasNetwork
    override val isMetered: StateFlow<Boolean> = metered.asStateFlow()

    init {
        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                        currentNetwork = network
                        reachable.value = capabilities.hasReachableNetwork()
                        metered.value = capabilities.isMeteredNetwork()
                    }

                    override fun onLost(network: Network) {
                        if (network == currentNetwork) {
                            currentNetwork = null
                            reachable.value = false
                            metered.value = false
                        }
                    }
                }
            )
        }
    }
}

private fun ConnectivityManager?.activeNetworkCapabilities(): NetworkCapabilities? =
    this?.getNetworkCapabilities(activeNetwork)

/**
 * True when the network can reach a server. A captive portal is offline, an
 * INTERNET capability is enough, and the transport fallback covers LANs, VPN
 * tunnels, and other networks Android reports without validated internet.
 */
internal fun NetworkCapabilities?.hasReachableNetwork(): Boolean {
    val capabilities = this ?: return false
    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) return false
    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return true
    return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
}

/**
 * True when the network may charge for traffic. A missing network counts as
 * unmetered, so a Wi-Fi-only preference does not stay blocked after the device
 * leaves a metered connection.
 */
internal fun NetworkCapabilities?.isMeteredNetwork(): Boolean =
    this?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
