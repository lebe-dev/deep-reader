package ru.tinyops.deepreader.data.sync

import android.net.NetworkCapabilities
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NetworkMonitorTest {
    @Test
    fun aLanWifiWithoutInternetOrValidationIsReachable() {
        val capabilities = network(NetworkCapabilities.TRANSPORT_WIFI)

        assertTrue(capabilities.hasReachableNetwork())
    }

    @Test
    fun anInternetCapabilityIsEnoughWithoutValidation() {
        val capabilities = network(
            NetworkCapabilities.TRANSPORT_CELLULAR,
            NetworkCapabilities.NET_CAPABILITY_INTERNET
        )

        assertTrue(capabilities.hasReachableNetwork())
    }

    @Test
    fun anEthernetNetworkIsReachable() {
        assertTrue(network(NetworkCapabilities.TRANSPORT_ETHERNET).hasReachableNetwork())
    }

    @Test
    fun aVpnTunnelIsReachable() {
        assertTrue(network(NetworkCapabilities.TRANSPORT_VPN).hasReachableNetwork())
    }

    @Test
    fun aCaptivePortalIsOffline() {
        val capabilities = network(
            NetworkCapabilities.TRANSPORT_WIFI,
            NetworkCapabilities.NET_CAPABILITY_INTERNET,
            NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL
        )

        assertFalse(capabilities.hasReachableNetwork())
    }

    @Test
    fun aCellularNetworkIsMetered() {
        val capabilities = network(
            NetworkCapabilities.TRANSPORT_CELLULAR,
            NetworkCapabilities.NET_CAPABILITY_INTERNET
        )

        assertTrue(capabilities.isMeteredNetwork())
    }

    @Test
    fun aNotMeteredNetworkIsUnmetered() {
        val capabilities = network(
            NetworkCapabilities.TRANSPORT_WIFI,
            NetworkCapabilities.NET_CAPABILITY_INTERNET,
            NetworkCapabilities.NET_CAPABILITY_NOT_METERED
        )

        assertFalse(capabilities.isMeteredNetwork())
    }

    @Test
    fun aMissingNetworkIsOfflineAndUnmetered() {
        val capabilities: NetworkCapabilities? = null

        assertFalse(capabilities.hasReachableNetwork())
        assertFalse(capabilities.isMeteredNetwork())
    }

    @Test
    fun aNetworkWithoutInternetOrAKnownTransportIsOffline() {
        assertFalse(ShadowNetworkCapabilities.newInstance().hasReachableNetwork())
    }

    private fun network(transport: Int, vararg capabilities: Int): NetworkCapabilities {
        val network = ShadowNetworkCapabilities.newInstance()
        val shadow = shadowOf(network)
        shadow.addTransportType(transport)
        capabilities.forEach { shadow.addCapability(it) }
        return network
    }
}
