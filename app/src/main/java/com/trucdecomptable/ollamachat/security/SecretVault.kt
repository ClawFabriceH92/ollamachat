package com.trucdecomptable.ollamachat.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.trucdecomptable.ollamachat.util.DiagnosticLog
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts small secrets (API keys, PIN hash, database passphrase) with an AES
 * key held in the Android Keystore, so they are never written to disk in clear
 * — DataStore files are readable on a rooted device and by anything that can
 * reach app storage.
 *
 * Stored form: `v1:<base64 iv>:<base64 ciphertext>`. Values that do not carry
 * that prefix are returned as-is by [decrypt], so keys saved by an older
 * version keep working until the user next edits them.
 *
 * Both directions return a [Result]: an unavailable Keystore used to make
 * [encrypt] return the plaintext (the exact failure that writes the secret in
 * clear) and [decrypt] return an empty string (the key vanished without a
 * word). Callers now have to decide, and a failed write must write nothing.
 */
object SecretVault {

    private const val ALIAS = "ollamachat_secrets"
    private const val PREFIX = "v1"
    private const val SEP = ":"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128

    /** The Keystore refused, or the ciphertext is unreadable. */
    class VaultException(message: String, cause: Throwable? = null) :
        IllegalStateException(message, cause)

    /** Empty input stays empty: there is no secret to protect. */
    fun encrypt(plain: String): Result<String> {
        if (plain.isEmpty()) return Result.success("")
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
            val bytes = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            Result.success(listOf(PREFIX, cipher.iv.b64(), bytes.b64()).joinToString(SEP))
        } catch (e: Exception) {
            // Never fall back to plaintext: the caller reports the failure
            // instead of silently downgrading the promise on the settings screen.
            DiagnosticLog.record("vault/encrypt", e)
            Result.failure(VaultException("Keystore indisponible : ${e.message}", e))
        }
    }

    /**
     * Returns a failure only for a value this vault wrote. A legacy value
     * without the `v1:` prefix is plaintext by construction and is returned
     * as-is so an upgrade does not lose it.
     */
    fun decrypt(stored: String): Result<String> {
        if (stored.isEmpty()) return Result.success("")
        val parts = stored.split(SEP)
        if (parts.size != 3 || parts[0] != PREFIX) return Result.success(stored)
        return try {
            val iv = parts[1].unb64()
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
            }
            Result.success(String(cipher.doFinal(parts[2].unb64()), Charsets.UTF_8))
        } catch (e: Exception) {
            DiagnosticLog.record("vault/decrypt", e)
            Result.failure(VaultException("secret illisible : ${e.message}", e))
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    private fun ByteArray.b64(): String = Base64.encodeToString(this, Base64.NO_WRAP)

    private fun String.unb64(): ByteArray = Base64.decode(this, Base64.NO_WRAP)
}
