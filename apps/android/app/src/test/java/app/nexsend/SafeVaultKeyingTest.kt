package app.nexsend

import app.nexsend.bridge.SafeVaultKdfParams
import app.nexsend.bridge.SafeVaultKeyDeriver
import app.nexsend.bridge.SafeVaultKeying
import app.nexsend.bridge.SafeVaultStore
import app.nexsend.bridge.SafeVaultUnlockResult
import app.nexsend.bridge.SafeVaultUpgrade
import app.nexsend.bridge.StoredSafeVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The Safe Vault key is derived in the Rust core, which a JVM test cannot load. These tests use
 * the JVM's own PBKDF2-HMAC-SHA256 in its place. The `RUST_*` constants were printed by the Rust
 * function the app calls (`nexsend_core::vault::derive_vault_key_pbkdf2` and `compute_verifier`),
 * so they pin what the app produced before the work factor was raised, and show that the JVM
 * stand-in computes the same function.
 */
class SafeVaultKeyingTest {

    private class MapStore(initial: Map<String, Any> = emptyMap()) : SafeVaultStore {
        val values: MutableMap<String, Any> = initial.toMutableMap()
        var commits = 0

        /** Writes after this many fail without changing anything, as if the process had died. */
        var commitsBeforeFailure = Int.MAX_VALUE

        override fun getString(key: String): String? = values[key] as String?

        override fun getInt(key: String, default: Int): Int = values[key] as Int? ?: default

        override fun commit(
            strings: Map<String, String>,
            ints: Map<String, Int>,
            removals: Set<String>
        ): Boolean {
            if (commits >= commitsBeforeFailure) return false
            commits++
            removals.forEach { values.remove(it) }
            values.putAll(strings)
            values.putAll(ints)
            return true
        }
    }

    private val random = SecureRandom()
    private val iterationsUsed = mutableListOf<Int>()

    private val derive: SafeVaultKeyDeriver = { pin, saltHex, iterations ->
        iterationsUsed += iterations
        pbkdf2HmacSha256Hex(pin, saltHex, iterations)
    }

    // The legacy verifier is a BLAKE3 keyed hash computed in Rust. The stand-in returns the real
    // value for the one key it was recorded for, and an unrelated hash for every other key.
    private val computeVerifier: (String) -> String = { keyHex ->
        if (keyHex == RUST_KEY_100K) RUST_VERIFIER_100K else sha256Hex("not-the-vault-key:$keyHex")
    }

    private fun vaultFromOldApp(recordRounds: Boolean = true): MapStore {
        val values = mutableMapOf<String, Any>(
            "vault_salt_hex" to SALT_A,
            "vault_verifier" to RUST_VERIFIER_100K
        )
        if (recordRounds) values["vault_kdf_rounds"] = 100_000
        return MapStore(values)
    }

    private fun unlock(store: MapStore, pin: String): SafeVaultUnlockResult =
        SafeVaultKeying.unlock(store, pin, derive, computeVerifier, random)

    @Test
    fun legacyParametersStillGiveTheKeyTheOldAppDerived() {
        assertEquals(SafeVaultKdfParams("pbkdf2-hmac-sha256", 100_000), SafeVaultKeying.LEGACY_PARAMS)
        val legacyIterations = SafeVaultKeying.LEGACY_PARAMS.iterations
        assertEquals(RUST_KEY_100K, pbkdf2HmacSha256Hex(PIN, SALT_A, legacyIterations))
        assertEquals(RUST_KEY_100K_SHORT_PIN, pbkdf2HmacSha256Hex("4829", SALT_B, legacyIterations))
        // Digits typed on a Bengali keyboard: the PIN is hashed as UTF-8 on both sides.
        assertEquals(
            RUST_KEY_100K_BENGALI_DIGITS,
            pbkdf2HmacSha256Hex("\u09E7\u09E8\u09E9\u09EA\u09EB\u09EC", SALT_A, legacyIterations)
        )
    }

    @Test
    fun currentParametersAreSixHundredThousandRoundsOfTheSameFunction() {
        assertEquals(SafeVaultKdfParams("pbkdf2-hmac-sha256", 600_000), SafeVaultKeying.CURRENT_PARAMS)
        assertEquals(
            RUST_KEY_600K,
            pbkdf2HmacSha256Hex(PIN, SALT_B, SafeVaultKeying.CURRENT_PARAMS.iterations)
        )
    }

    @Test
    fun vaultWithoutRecordedParametersIsLegacyAndVerifiesWithLegacyParameters() {
        for (recordRounds in listOf(false, true)) {
            val store = vaultFromOldApp(recordRounds)
            assertEquals(
                StoredSafeVault.Legacy(SALT_A, RUST_VERIFIER_100K, SafeVaultKeying.LEGACY_PARAMS),
                SafeVaultKeying.readStored(store)
            )

            iterationsUsed.clear()
            val result = SafeVaultKeying.verifyPin(
                SafeVaultKeying.readStored(store), PIN, derive, computeVerifier
            )
            assertEquals(SafeVaultUnlockResult.Unlocked(RUST_KEY_100K, SafeVaultUpgrade.PENDING), result)
            assertEquals(listOf(100_000), iterationsUsed)
            assertEquals("Checking a PIN writes nothing", 0, store.commits)
        }
    }

    @Test
    fun correctPinUpgradesLegacyVaultAndKeepsTheFileKey() {
        val store = vaultFromOldApp()

        iterationsUsed.clear()
        assertEquals(
            SafeVaultUnlockResult.Unlocked(RUST_KEY_100K, SafeVaultUpgrade.DONE),
            unlock(store, PIN)
        )
        // Verified with the old parameters first, and only then sealed under the new ones.
        assertEquals(listOf(100_000, 600_000), iterationsUsed)

        assertEquals(
            setOf("vault_kdf_alg", "vault_kdf_iterations", "vault_kdf_salt_hex", "vault_wrapped_key"),
            store.values.keys
        )
        val upgraded = SafeVaultKeying.readStored(store) as StoredSafeVault.Wrapped
        assertEquals(SafeVaultKeying.CURRENT_PARAMS, upgraded.params)
        assertEquals(32, upgraded.saltHex.length)
        assertNotEquals(SALT_A, upgraded.saltHex)
        assertFalse(upgraded.wrappedKeyHex.contains(RUST_KEY_100K))

        // Later unlocks cost one derivation at the new work factor and return the same file key,
        // so files encrypted before the upgrade still decrypt.
        iterationsUsed.clear()
        val commitsAfterUpgrade = store.commits
        assertEquals(
            SafeVaultUnlockResult.Unlocked(RUST_KEY_100K, SafeVaultUpgrade.NOT_NEEDED),
            unlock(store, PIN)
        )
        assertEquals(listOf(600_000), iterationsUsed)
        assertEquals(commitsAfterUpgrade, store.commits)

        assertEquals(SafeVaultUnlockResult.WrongPin, unlock(store, "000000"))
    }

    @Test
    fun wrongPinNeverUpgradesOrWrites() {
        val store = vaultFromOldApp()
        val before = store.values.toMap()

        iterationsUsed.clear()
        for (wrongPin in listOf("000000", "482916", "48291", PIN + "0")) {
            assertEquals(SafeVaultUnlockResult.WrongPin, unlock(store, wrongPin))
        }
        assertEquals(0, store.commits)
        assertEquals(before, store.values)
        assertTrue("No derivation at the new parameters", iterationsUsed.all { it == 100_000 })
        assertTrue(SafeVaultKeying.readStored(store) is StoredSafeVault.Legacy)

        // The vault is untouched: the right PIN still opens it afterwards.
        assertEquals(
            SafeVaultUnlockResult.Unlocked(RUST_KEY_100K, SafeVaultUpgrade.DONE),
            unlock(store, PIN)
        )
    }

    @Test
    fun upgradeThatCannotWriteLeavesTheLegacyVaultAsItWas() {
        val store = vaultFromOldApp()
        val before = store.values.toMap()
        store.commitsBeforeFailure = 0

        assertEquals(
            SafeVaultUnlockResult.Unlocked(RUST_KEY_100K, SafeVaultUpgrade.PENDING),
            unlock(store, PIN)
        )
        assertEquals(before, store.values)
    }

    @Test
    fun upgradeInterruptedBetweenItsTwoWritesStillUnlocksAndFinishesNextTime() {
        val store = vaultFromOldApp()
        store.commitsBeforeFailure = 1

        assertEquals(
            SafeVaultUnlockResult.Unlocked(RUST_KEY_100K, SafeVaultUpgrade.PENDING),
            unlock(store, PIN)
        )
        // New record written, old values not yet removed: both are on disk.
        assertTrue(store.values.keys.containsAll(listOf("vault_salt_hex", "vault_verifier", "vault_wrapped_key")))

        // A fresh process reads that state as a legacy vault, rejects a wrong PIN, and completes
        // the upgrade with the right one.
        val afterRestart = MapStore(store.values)
        assertTrue(SafeVaultKeying.readStored(afterRestart) is StoredSafeVault.Legacy)
        assertEquals(SafeVaultUnlockResult.WrongPin, unlock(afterRestart, "000000"))
        assertEquals(
            SafeVaultUnlockResult.Unlocked(RUST_KEY_100K, SafeVaultUpgrade.DONE),
            unlock(afterRestart, PIN)
        )
        assertFalse(afterRestart.values.containsKey("vault_salt_hex"))
        assertFalse(afterRestart.values.containsKey("vault_verifier"))
        assertFalse(afterRestart.values.containsKey("vault_kdf_rounds"))
        assertEquals(
            SafeVaultUnlockResult.Unlocked(RUST_KEY_100K, SafeVaultUpgrade.NOT_NEEDED),
            unlock(afterRestart, PIN)
        )
    }

    @Test
    fun newVaultRecordsTheCurrentParameters() {
        val store = MapStore()
        assertEquals(StoredSafeVault.None, SafeVaultKeying.readStored(store))

        iterationsUsed.clear()
        val fileKey = SafeVaultKeying.createVault(store, PIN, derive, random)!!
        assertEquals(64, fileKey.length)
        assertEquals(listOf(600_000), iterationsUsed)

        assertEquals("pbkdf2-hmac-sha256", store.values["vault_kdf_alg"])
        assertEquals(600_000, store.values["vault_kdf_iterations"])
        assertEquals(
            setOf("vault_kdf_alg", "vault_kdf_iterations", "vault_kdf_salt_hex", "vault_wrapped_key"),
            store.values.keys
        )
        val stored = SafeVaultKeying.readStored(store) as StoredSafeVault.Wrapped
        assertEquals(SafeVaultKeying.CURRENT_PARAMS, stored.params)

        assertEquals(
            SafeVaultUnlockResult.Unlocked(fileKey, SafeVaultUpgrade.NOT_NEEDED),
            unlock(store, PIN)
        )
        assertEquals(SafeVaultUnlockResult.WrongPin, unlock(store, "000000"))

        // The file key is random, not a function of the PIN.
        val other = MapStore()
        assertNotEquals(fileKey, SafeVaultKeying.createVault(other, PIN, derive, random))
    }

    @Test
    fun newVaultIsNotReportedWhenItCouldNotBeStored() {
        val store = MapStore()
        store.commitsBeforeFailure = 0
        assertNull(SafeVaultKeying.createVault(store, PIN, derive, random))
        assertEquals(StoredSafeVault.None, SafeVaultKeying.readStored(store))
    }

    @Test
    fun setupNeverReplacesAnExistingVault() {
        val legacy = vaultFromOldApp()
        assertNull(SafeVaultKeying.createVault(legacy, "999999", derive, random))
        assertEquals(0, legacy.commits)

        // A sealed key this version cannot use is still a vault: it is neither opened nor replaced.
        val fromNewerApp = MapStore(
            mapOf(
                "vault_kdf_alg" to "argon2id",
                "vault_kdf_iterations" to 3,
                "vault_kdf_salt_hex" to SALT_B,
                "vault_wrapped_key" to "00".repeat(60)
            )
        )
        assertTrue(SafeVaultKeying.readStored(fromNewerApp) is StoredSafeVault.Wrapped)
        assertTrue(unlock(fromNewerApp, PIN) is SafeVaultUnlockResult.Unavailable)
        assertNull(SafeVaultKeying.createVault(fromNewerApp, PIN, derive, random))
        assertEquals(0, fromNewerApp.commits)
    }

    @Test
    fun sealedVaultBelowTheCurrentWorkFactorIsResealedOnlyAfterTheCorrectPin() {
        val fileKey = "5a".repeat(32)
        val weaker = SafeVaultKdfParams(SafeVaultKeying.KDF_PBKDF2_HMAC_SHA256, 200_000)
        val record = SafeVaultKeying.sealMasterKey(PIN, fileKey, weaker, derive, random)!!
        val store = MapStore(
            mapOf(
                "vault_kdf_alg" to record.params.algorithm,
                "vault_kdf_iterations" to record.params.iterations,
                "vault_kdf_salt_hex" to record.saltHex,
                "vault_wrapped_key" to record.wrappedKeyHex
            )
        )
        val before = store.values.toMap()

        assertEquals(SafeVaultUnlockResult.WrongPin, unlock(store, "000000"))
        assertEquals(before, store.values)

        assertEquals(SafeVaultUnlockResult.Unlocked(fileKey, SafeVaultUpgrade.DONE), unlock(store, PIN))
        assertEquals(600_000, store.values["vault_kdf_iterations"])
        assertEquals(SafeVaultUnlockResult.Unlocked(fileKey, SafeVaultUpgrade.NOT_NEEDED), unlock(store, PIN))
    }

    @Test
    fun alteredSealedKeyDoesNotOpen() {
        val store = MapStore()
        SafeVaultKeying.createVault(store, PIN, derive, random)!!
        val sealed = store.values["vault_wrapped_key"] as String

        val lastDigit = if (sealed.last() == '0') '1' else '0'
        store.values["vault_wrapped_key"] = sealed.dropLast(1) + lastDigit
        assertEquals(SafeVaultUnlockResult.WrongPin, unlock(store, PIN))

        store.values["vault_wrapped_key"] = sealed.dropLast(2)
        assertTrue(unlock(store, PIN) is SafeVaultUnlockResult.Unavailable)

        store.values["vault_wrapped_key"] = sealed
        assertTrue(unlock(store, PIN) is SafeVaultUnlockResult.Unlocked)
    }

    private companion object {
        const val PIN = "482915"
        const val SALT_A = "000102030405060708090a0b0c0d0e0f"
        const val SALT_B = "a1b2c3d4e5f60718293a4b5c6d7e8f90"

        // PIN, SALT_A, 100,000 rounds.
        const val RUST_KEY_100K = "425e3f1ae4338cad106b7b593120db89007e43e5a0e3dd8843e56b4cf4f6b1ae"
        const val RUST_VERIFIER_100K = "0f04953bcbeff300429259446cd2e25720fdf48c51bd3a3057e8bea670786ea6"

        // "4829", SALT_B, 100,000 rounds.
        const val RUST_KEY_100K_SHORT_PIN = "4e57f93e7cf5b41d15d255fd82b7c237b68403ac526e92a266bfbde58038ab5b"

        // Bengali digits one to six, SALT_A, 100,000 rounds.
        const val RUST_KEY_100K_BENGALI_DIGITS =
            "c79c92922acc020f2302a7c9d7f934cb7519696a37f4520272acffcceb80ca47"

        // PIN, SALT_B, 600,000 rounds.
        const val RUST_KEY_600K = "19faad5ba76adedbf20fe2c162d2e4165fe6d3a0f7d6c091d49fc2c9c05cd89a"

        fun pbkdf2HmacSha256Hex(pin: String, saltHex: String, iterations: Int): String {
            val salt = saltHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, 256)
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
                .toHex()
        }

        fun sha256Hex(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).toHex()

        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }
}
