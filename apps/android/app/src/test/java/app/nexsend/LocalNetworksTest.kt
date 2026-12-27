package app.nexsend

import app.nexsend.bridge.AndroidUiState
import app.nexsend.service.LocalNetworks
import app.nexsend.service.NetworkChangeTracker
import app.nexsend.ui.screens.relayStatusNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworksTest {

    @Test
    fun mobileDataIsRecognisedByItsPrefixOnly() {
        for (name in listOf("rmnet_data0", "ccmni0", "CCMNI1", "pdp_ip0", "wwan0", "v4-rmnet_data1")) {
            assertTrue(name, LocalNetworks.isMobileData(name))
        }
        for (name in listOf("wlan0", "eth0", "ap0", "swlan0", "p2p-wlan0-0", "my-ccmni-lab")) {
            assertFalse(name, LocalNetworks.isMobileData(name))
            assertFalse(name, LocalNetworks.isVpnOrVirtual(name))
        }
        assertTrue(LocalNetworks.isVpnOrVirtual("tun0"))
    }

    @Test
    fun nothingIsScannedWithoutALocalNetwork() {
        assertEquals("192.168.7", LocalNetworks.subnetPrefixToScan(listOf("192.168.7.20", "10.0.0.2")))
        assertEquals("", LocalNetworks.subnetPrefixToScan(listOf("127.0.0.1")))
        assertEquals("", LocalNetworks.subnetPrefixToScan(emptyList()))
    }

    @Test
    fun onlyRealNetworkChangesAreReported() {
        val tracker = NetworkChangeTracker()
        val home = setOf("192.168.1.20")
        // The kind and the addresses of a new network arrive one after the other: one change.
        assertFalse(tracker.transportSeen(1, "Wi-Fi"))
        assertTrue(tracker.addressesSeen(1, home))
        // Signal strength and speed updates, and the second callback repeating the same network.
        repeat(50) {
            assertFalse(tracker.transportSeen(1, "Wi-Fi"))
            assertFalse(tracker.addressesSeen(1, home))
        }
        assertTrue("a new address", tracker.addressesSeen(1, setOf("192.168.1.99")))
        // A second network next to the first one, such as a Wi-Fi without internet.
        assertFalse(tracker.transportSeen(2, "Wi-Fi"))
        assertTrue(tracker.addressesSeen(2, home))

        assertTrue(tracker.lost(1))
        assertFalse("both callbacks report the loss", tracker.lost(1))
        assertFalse(tracker.transportSeen(1, "Wi-Fi"))
        assertTrue("the same network came back", tracker.addressesSeen(1, home))
    }

    @Test
    fun relayNoteSaysHowFarTheConnectionGot() {
        val on = AndroidUiState(enableInternetRelayOptIn = true)
        assertNull(relayStatusNote(AndroidUiState()))
        assertEquals("Connected to the relay", relayStatusNote(on.copy(relayPhase = "connected")))
        val failed = on.copy(relayPhase = "failed", relayFailureReason = "No relay server is running at x:1.")
        assertEquals("No relay server is running at x:1.", relayStatusNote(failed))
        assertEquals("Bad address", relayStatusNote(failed.copy(relaySaveError = "Bad address")))
    }
}
