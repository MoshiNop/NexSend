package app.nexsend

import app.nexsend.bridge.NexSendAndroidBridge
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Share intents reach NexSend from any installed app. These tests pin the rules that keep such an
 * intent from making NexSend read its own private files or send without the user's confirmation.
 */
class ShareIntentSafetyTest {

    private val sharedRoot = "/storage/emulated/0"

    @Test
    fun contentUrisAreStageable() {
        assertTrue(NexSendAndroidBridge.isStageableUriTarget("content", null, sharedRoot))
        assertTrue(NexSendAndroidBridge.isStageableUriTarget("CONTENT", null, null))
    }

    @Test
    fun fileUrisAreStageableOnlyInsideSharedStorage() {
        assertTrue(
            NexSendAndroidBridge.isStageableUriTarget("file", "/storage/emulated/0/Download/a.pdf", sharedRoot)
        )
        assertTrue(
            NexSendAndroidBridge.isStageableUriTarget("file", "/storage/emulated/0/DCIM/x.jpg", "$sharedRoot/")
        )
    }

    @Test
    fun fileUrisIntoPrivateOrSystemPathsAreRejected() {
        val privatePaths = listOf(
            "/data/user/0/app.nexsend/files/nexsend-state.json",
            "/data/data/app.nexsend/shared_prefs/nexsend_vault_prefs.xml",
            "/proc/self/maps",
            // A sibling directory that merely shares the root's prefix is not inside it.
            "/storage/emulated/0evil/secret.txt",
            sharedRoot
        )
        for (path in privatePaths) {
            assertFalse(path, NexSendAndroidBridge.isStageableUriTarget("file", path, sharedRoot))
        }
        // An unresolvable path or an unknown shared root is refused rather than assumed safe.
        assertFalse(NexSendAndroidBridge.isStageableUriTarget("file", null, sharedRoot))
        assertFalse(NexSendAndroidBridge.isStageableUriTarget("file", "/storage/emulated/0/a", null))
        assertFalse(NexSendAndroidBridge.isStageableUriTarget("file", "/storage/emulated/0/a", ""))
    }

    @Test
    fun otherSchemesAreRejected() {
        for (scheme in listOf(null, "", "http", "android.resource", "data")) {
            assertFalse("$scheme", NexSendAndroidBridge.isStageableUriTarget(scheme, null, sharedRoot))
        }
    }

    @Test
    fun onlyTrustedOrFavoriteDevicesAreSentToWithoutConfirmation() {
        assertTrue(NexSendAndroidBridge.isPeerTrustedForAutoSend("Trusted", false))
        assertTrue(NexSendAndroidBridge.isPeerTrustedForAutoSend("MyDevice", false))
        assertTrue(NexSendAndroidBridge.isPeerTrustedForAutoSend("Unknown", true))
        assertFalse(NexSendAndroidBridge.isPeerTrustedForAutoSend("Unknown", false))
        assertFalse(NexSendAndroidBridge.isPeerTrustedForAutoSend("Blocked", false))
    }
}

class SafeVaultLockoutTest {

    @Test
    fun lockoutGrowsWithConsecutiveFailuresUpToAnHour() {
        assertTrue(NexSendAndroidBridge.vaultLockoutCooldownMs(1) == 0L)
        assertTrue(NexSendAndroidBridge.vaultLockoutCooldownMs(2) == 0L)
        var previous = 0L
        for (attempt in 3L..12L) {
            val wait = NexSendAndroidBridge.vaultLockoutCooldownMs(attempt)
            assertTrue("attempt $attempt", wait >= previous && wait > 0L)
            previous = wait
        }
        assertTrue(NexSendAndroidBridge.vaultLockoutCooldownMs(10) == 60 * 60_000L)
        assertTrue(NexSendAndroidBridge.vaultLockoutCooldownMs(500) == 60 * 60_000L)
    }

    @Test
    fun lockoutWaitIsShownInReadableUnits() {
        assertTrue(NexSendAndroidBridge.formatVaultLockoutWait(5) == "5s")
        assertTrue(NexSendAndroidBridge.formatVaultLockoutWait(300) == "5 min")
        assertTrue(NexSendAndroidBridge.formatVaultLockoutWait(3600) == "1 h")
    }
}
