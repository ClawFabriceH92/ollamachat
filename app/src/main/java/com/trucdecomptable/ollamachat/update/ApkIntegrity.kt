package com.trucdecomptable.ollamachat.update

import java.io.File
import java.security.MessageDigest

/**
 * Integrity of a downloaded APK.
 *
 * The app has `REQUEST_INSTALL_PACKAGES`, and the only check between a
 * download and the system installer used to be the PackageManager's signature
 * comparison — which rejects another key, but accepts a corrupted file or a
 * downgrade signed with the same key. The manifest publishes a SHA-256; this
 * is where it is actually compared.
 */
object ApkIntegrity {

    /** Streaming hash: the APK never has to fit in memory. */
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /**
     * Compares without early exit on the first differing character, and
     * without throwing on a missing expected hash: an update that cannot be
     * verified is refused, not accepted.
     */
    fun matches(expected: String?, actual: String): Boolean {
        val want = UpdateChecker.normalizeSha256(expected.orEmpty()) ?: return false
        if (want.length != actual.length) return false
        var diff = 0
        for (i in want.indices) diff = diff or (want[i].code xor actual[i].code)
        return diff == 0
    }
}
