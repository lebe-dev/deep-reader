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

/** Whether the device can currently reach the internet. */
interface NetworkMonitor {
    val isOnline: StateFlow<Boolean>
}

/**
 * Tracks the default network through [ConnectivityManager].
 *
 * A network counts as online only when it reports both INTERNET and VALIDATED,
 * so a captive portal does not look like connectivity. The callback lives as
 * long as the singleton, which is the whole process lifetime.
 */
@Singleton
class ConnectivityNetworkMonitor @Inject constructor(
    @ApplicationContext context: Context
) : NetworkMonitor {
    private val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
    private val online = MutableStateFlow(connectivityManager.hasValidatedInternet())

    @Volatile
    private var currentNetwork: Network? = connectivityManager?.activeNetwork

    override val isOnline: StateFlow<Boolean> = online.asStateFlow()

    init {
        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                        currentNetwork = network
                        online.value = capabilities.hasValidatedInternet()
                    }

                    override fun onLost(network: Network) {
                        if (network == currentNetwork) {
                            currentNetwork = null
                            online.value = false
                        }
                    }
                }
            )
        }
    }
}

private fun ConnectivityManager?.hasValidatedInternet(): Boolean {
    val capabilities = this?.getNetworkCapabilities(activeNetwork) ?: return false
    return capabilities.hasValidatedInternet()
}

private fun NetworkCapabilities.hasValidatedInternet(): Boolean =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
