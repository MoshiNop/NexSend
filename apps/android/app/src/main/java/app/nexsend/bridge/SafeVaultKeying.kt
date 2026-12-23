package app.nexsend.bridge

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** How a key is derived from the Safe Vault PIN. Stored with the vault so it can be raised later. */
data class SafeVaultKdfParams(val algorithm: String, val iterations: Int)

/** What the vault preferences hold. */
sealed class StoredSafeVault {
    object None : StoredSafeVault()

    /**
     * Vault written before the KDF parameters were versioned. The key derived from the PIN
     * encrypts the files directly, and [verifier] is a keyed hash of that key.
     */
    data class Legacy(
        val saltHex: String,
        val verifier: String,
        val params: SafeVaultKdfParams
    ) : StoredSafeVault()

    /**
     * The file key is stored sealed (AES-256-GCM) under a key derived from the PIN with [params].
     * Raising the parameters only re-seals the file key; the vault files are not touched.
     */
    data class Wrapped(
        val params: SafeVaultKdfParams,
        val saltHex: String,
        val wrappedKeyHex: String
    ) : StoredSafeVault()
}

enum class SafeVaultUpgrade {
    /** The vault already uses the current parameters. */
    NOT_NEEDED,

    /** The vault was moved to the current parameters during this unlock. */
    DONE,

    /** The vault still uses older parameters; the move is tried again on the next unlock. */
    PENDING
}

sealed class SafeVaultUnlockResult {
    data class Unlocked(
        val masterKeyHex: String,
        val upgrade: SafeVaultUpgrade = SafeVaultUpgrade.NOT_NEEDED
    ) : SafeVaultUnlockResult()

    object WrongPin : SafeVaultUnlockResult()

    /** The PIN could not be checked at all. This is not a wrong guess. */
    data class Unavailable(val reason: String) : SafeVaultUnlockResult()
}

/** The persisted vault settings, reduced to what the keying logic needs. */
interface SafeVaultStore {
    fun getString(key: String): String?

    fun getInt(key: String, default: Int): Int

    /**
     * Applies every change in one synchronous write that either lands completely or not at all.
     * Returns false if the write did not reach storage.
     */
    fun commit(
        strings: Map<String, String> = emptyMap(),
        ints: Map<String, Int> = emptyMap(),
        removals: Set<String> = emptySet()
    ): Boolean
}

/** Derives a 32-byte key (as 64 hex characters) from a PIN, or returns null if it cannot. */
typealias SafeVaultKeyDeriver = (pin: String, saltHex: String, iterations: Int) -> String?

/**
 * Safe Vault key handling that needs no Android classes: which parameters a stored vault uses,
 * checking a PIN against it, and moving an older vault to the current parameters.
 */
object SafeVaultKeying {
    const val KDF_PBKDF2_HMAC_SHA256 = "pbkdf2-hmac-sha256"

    /** The only work factor used before parameters were versioned. */
    const val LEGACY_ITERATIONS = 100_000

    /** OWASP's minimum for PBKDF2-HMAC-SHA256. */
    const val CURRENT_ITERATIONS = 600_000

    val LEGACY_PARAMS = SafeVaultKdfParams(KDF_PBKDF2_HMAC_SHA256, LEGACY_ITERATIONS)
    val CURRENT_PARAMS = SafeVaultKdfParams(KDF_PBKDF2_HMAC_SHA256, CURRENT_ITERATIONS)

    const val KEY_LEGACY_SALT = "vault_salt_hex"
    const val KEY_LEGACY_VERIFIER = "vault_verifier"
    const val KEY_LEGACY_ROUNDS = "vault_kdf_rounds"
    const val KEY_KDF_ALGORITHM = "vault_kdf_alg"
    const val KEY_KDF_ITERATIONS = "vault_kdf_iterations"
    const val KEY_KDF_SALT = "vault_kdf_salt_hex"
    const val KEY_WRAPPED_KEY = "vault_wrapped_key"

    private val LEGACY_KEYS = setOf(KEY_LEGACY_SALT, KEY_LEGACY_VERIFIER, KEY_LEGACY_ROUNDS)

    private const val KEY_BYTES = 32
    private const val SALT_BYTES = 16
    private const val GCM_NONCE_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private val WRAP_AAD = "nexsend-safe-vault-key-wrap-v1".toByteArray(Charsets.US_ASCII)
    private const val HEX_DIGITS = "0123456789abcdef"

    /**
     * A vault that still has its legacy salt and verifier is a legacy vault, even if a sealed key
     * is stored next to them: that is the state an interrupted upgrade leaves behind, and the
     * upgrade is simply run again.
     *
     * A sealed key that cannot be used (unknown algorithm, damaged value) is still reported as
     * a vault, never as [StoredSafeVault.None], so it can never be overwritten by a new setup.
     */
    fun readStored(store: SafeVaultStore): StoredSafeVault {
        val legacySalt = store.getString(KEY_LEGACY_SALT)
        val legacyVerifier = store.getString(KEY_LEGACY_VERIFIER)
        if (legacySalt != null && legacyVerifier != null) {
            return StoredSafeVault.Legacy(
                saltHex = legacySalt,
                verifier = legacyVerifier,
                params = SafeVaultKdfParams(
                    KDF_PBKDF2_HMAC_SHA256,
                    store.getInt(KEY_LEGACY_ROUNDS, LEGACY_ITERATIONS)
                )
            )
        }
        return readWrapped(store) ?: StoredSafeVault.None
    }

    private fun readWrapped(store: SafeVaultStore): StoredSafeVault.Wrapped? {
        val wrappedKeyHex = store.getString(KEY_WRAPPED_KEY) ?: return null
        return StoredSafeVault.Wrapped(
            params = SafeVaultKdfParams(
                store.getString(KEY_KDF_ALGORITHM).orEmpty(),
                store.getInt(KEY_KDF_ITERATIONS, 0)
            ),
            saltHex = store.getString(KEY_KDF_SALT).orEmpty(),
            wrappedKeyHex = wrappedKeyHex
        )
    }

    /** Checks [pin] against [stored] without changing anything. */
    fun verifyPin(
        stored: StoredSafeVault,
        pin: String,
        deriveKeyHex: SafeVaultKeyDeriver,
        computeVerifier: (keyHex: String) -> String
    ): SafeVaultUnlockResult = when (stored) {
        is StoredSafeVault.None -> SafeVaultUnlockResult.Unavailable("Safe Vault is not set up")
        is StoredSafeVault.Legacy -> verifyLegacy(stored, pin, deriveKeyHex, computeVerifier)
        is StoredSafeVault.Wrapped -> verifyWrapped(stored, pin, deriveKeyHex)
    }

    private fun verifyLegacy(
        stored: StoredSafeVault.Legacy,
        pin: String,
        deriveKeyHex: SafeVaultKeyDeriver,
        computeVerifier: (keyHex: String) -> String
    ): SafeVaultUnlockResult {
        val keyHex = deriveKeyHex(pin, stored.saltHex, stored.params.iterations)
            ?: return SafeVaultUnlockResult.Unavailable("Failed to derive Safe Vault key")
        val candidate = computeVerifier(keyHex)
        val matched = candidate.isNotBlank() && MessageDigest.isEqual(
            stored.verifier.toByteArray(Charsets.UTF_8),
            candidate.toByteArray(Charsets.UTF_8)
        )
        return if (matched) {
            SafeVaultUnlockResult.Unlocked(keyHex, SafeVaultUpgrade.PENDING)
        } else {
            SafeVaultUnlockResult.WrongPin
        }
    }

    private fun verifyWrapped(
        stored: StoredSafeVault.Wrapped,
        pin: String,
        deriveKeyHex: SafeVaultKeyDeriver
    ): SafeVaultUnlockResult {
        if (stored.params.algorithm != KDF_PBKDF2_HMAC_SHA256 || stored.params.iterations <= 0) {
            return SafeVaultUnlockResult.Unavailable("This Safe Vault needs a newer version of NexSend")
        }
        val sealed = hexToBytes(stored.wrappedKeyHex)
            ?.takeIf { it.size == GCM_NONCE_BYTES + KEY_BYTES + GCM_TAG_BITS / 8 }
            ?: return SafeVaultUnlockResult.Unavailable("Safe Vault key record is damaged")
        val wrappingKey = deriveKeyHex(pin, stored.saltHex, stored.params.iterations)
            ?.let(::hexToBytes)
            ?.takeIf { it.size == KEY_BYTES }
            ?: return SafeVaultUnlockResult.Unavailable("Failed to derive Safe Vault key")
        val masterKey = try {
            openSealedKey(wrappingKey, sealed)
        } finally {
            wrappingKey.fill(0)
        }
        if (masterKey == null) return SafeVaultUnlockResult.WrongPin
        val masterKeyHex = bytesToHex(masterKey)
        masterKey.fill(0)
        val upgrade = if (stored.params.iterations < CURRENT_ITERATIONS) {
            SafeVaultUpgrade.PENDING
        } else {
            SafeVaultUpgrade.NOT_NEEDED
        }
        return SafeVaultUnlockResult.Unlocked(masterKeyHex, upgrade)
    }

    /**
     * Checks [pin] against the stored vault and, only when it is correct, moves a vault with
     * older parameters to [CURRENT_PARAMS]. A wrong PIN never writes anything.
     */
    fun unlock(
        store: SafeVaultStore,
        pin: String,
        deriveKeyHex: SafeVaultKeyDeriver,
        computeVerifier: (keyHex: String) -> String,
        random: SecureRandom
    ): SafeVaultUnlockResult {
        val verified = verifyPin(readStored(store), pin, deriveKeyHex, computeVerifier)
        if (verified !is SafeVaultUnlockResult.Unlocked || verified.upgrade == SafeVaultUpgrade.NOT_NEEDED) {
            return verified
        }
        // The PIN is already known to be right, so a failed upgrade must not fail the unlock.
        val upgraded = try {
            upgradeToCurrent(store, pin, verified.masterKeyHex, deriveKeyHex, random)
        } catch (_: Exception) {
            false
        }
        return verified.copy(upgrade = if (upgraded) SafeVaultUpgrade.DONE else SafeVaultUpgrade.PENDING)
    }

    /**
     * Creates a vault with a random file key sealed under [CURRENT_PARAMS].
     * Returns the file key, or null if nothing was created. Refuses to replace an existing vault.
     */
    fun createVault(
        store: SafeVaultStore,
        pin: String,
        deriveKeyHex: SafeVaultKeyDeriver,
        random: SecureRandom
    ): String? {
        if (readStored(store) != StoredSafeVault.None) return null
        val masterKey = ByteArray(KEY_BYTES).also(random::nextBytes)
        val masterKeyHex = bytesToHex(masterKey)
        masterKey.fill(0)
        val record = sealMasterKey(pin, masterKeyHex, CURRENT_PARAMS, deriveKeyHex, random) ?: return null
        val written = store.commit(
            strings = wrappedStrings(record),
            ints = wrappedInts(record),
            removals = LEGACY_KEYS
        )
        return if (written) masterKeyHex else null
    }

    /**
     * Re-seals the file key under [CURRENT_PARAMS] in two writes, so the vault can be opened at
     * every point in between:
     * 1. Store the newly sealed key. The old values are still there, and still win on the next
     *    read, if the app dies here.
     * 2. Only after that write is confirmed and reads back unchanged, remove the old values.
     *
     * The file key itself does not change, so the encrypted files stay valid throughout.
     */
    private fun upgradeToCurrent(
        store: SafeVaultStore,
        pin: String,
        masterKeyHex: String,
        deriveKeyHex: SafeVaultKeyDeriver,
        random: SecureRandom
    ): Boolean {
        val record = sealMasterKey(pin, masterKeyHex, CURRENT_PARAMS, deriveKeyHex, random) ?: return false
        if (!store.commit(strings = wrappedStrings(record), ints = wrappedInts(record))) return false
        if (readWrapped(store) != record) return false
        val hasLegacyValues =
            store.getString(KEY_LEGACY_SALT) != null || store.getString(KEY_LEGACY_VERIFIER) != null
        return !hasLegacyValues || store.commit(removals = LEGACY_KEYS)
    }

    /**
     * Seals [masterKeyHex] under a key derived from [pin] with a fresh salt, and confirms the
     * result opens to the same key before returning it.
     */
    internal fun sealMasterKey(
        pin: String,
        masterKeyHex: String,
        params: SafeVaultKdfParams,
        deriveKeyHex: SafeVaultKeyDeriver,
        random: SecureRandom
    ): StoredSafeVault.Wrapped? {
        val masterKey = hexToBytes(masterKeyHex)?.takeIf { it.size == KEY_BYTES } ?: return null
        val saltHex = bytesToHex(ByteArray(SALT_BYTES).also(random::nextBytes))
        val wrappingKey = deriveKeyHex(pin, saltHex, params.iterations)
            ?.let(::hexToBytes)
            ?.takeIf { it.size == KEY_BYTES }
        if (wrappingKey == null) {
            masterKey.fill(0)
            return null
        }
        try {
            val nonce = ByteArray(GCM_NONCE_BYTES).also(random::nextBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(wrappingKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, nonce)
            )
            cipher.updateAAD(WRAP_AAD)
            val sealed = nonce + cipher.doFinal(masterKey)
            val reopened = openSealedKey(wrappingKey, sealed)
            val intact = reopened != null && MessageDigest.isEqual(reopened, masterKey)
            reopened?.fill(0)
            return if (intact) StoredSafeVault.Wrapped(params, saltHex, bytesToHex(sealed)) else null
        } finally {
            wrappingKey.fill(0)
            masterKey.fill(0)
        }
    }

    /** Returns the file key, or null when the wrapping key (and so the PIN) is wrong. */
    private fun openSealedKey(wrappingKey: ByteArray, sealed: ByteArray): ByteArray? {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(wrappingKey, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, sealed, 0, GCM_NONCE_BYTES)
        )
        cipher.updateAAD(WRAP_AAD)
        return try {
            cipher.doFinal(sealed, GCM_NONCE_BYTES, sealed.size - GCM_NONCE_BYTES)
        } catch (_: BadPaddingException) {
            // Authentication failed (AEADBadTagException is a BadPaddingException).
            null
        }
    }

    private fun wrappedStrings(record: StoredSafeVault.Wrapped): Map<String, String> = mapOf(
        KEY_KDF_ALGORITHM to record.params.algorithm,
        KEY_KDF_SALT to record.saltHex,
        KEY_WRAPPED_KEY to record.wrappedKeyHex
    )

    private fun wrappedInts(record: StoredSafeVault.Wrapped): Map<String, Int> =
        mapOf(KEY_KDF_ITERATIONS to record.params.iterations)

    private fun bytesToHex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(HEX_DIGITS[v ushr 4]).append(HEX_DIGITS[v and 0x0F])
        }
        return out.toString()
    }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val high = Character.digit(hex[2 * i], 16)
            val low = Character.digit(hex[2 * i + 1], 16)
            if (high < 0 || low < 0) return null
            out[i] = ((high shl 4) or low).toByte()
        }
        return out
    }
}
