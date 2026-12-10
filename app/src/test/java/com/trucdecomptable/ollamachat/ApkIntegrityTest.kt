package com.trucdecomptable.ollamachat

import com.trucdecomptable.ollamachat.update.ApkIntegrity
import com.trucdecomptable.ollamachat.update.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The update is installed with REQUEST_INSTALL_PACKAGES: the hash is the check. */
class ApkIntegrityTest {

    /** sha256("ollamachat"), computed outside this code. */
    private val known = "f62a4314e309a22aba6fe89f31883d88a014afdde9981b391bcf66cc654a28bb"

    @Test
    fun `sha256 hashes the file bytes`() {
        val file = File.createTempFile("apk", ".bin")
        try {
            file.writeBytes("ollamachat".toByteArray())
            assertEquals(known, ApkIntegrity.sha256(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a match needs the expected hash and the same digest`() {
        assertTrue(ApkIntegrity.matches(known, known))
        assertTrue(ApkIntegrity.matches("SHA256:$known", known))
        assertFalse(ApkIntegrity.matches("b".repeat(64), known))
        // No published hash means no verification, not "close enough".
        assertFalse(ApkIntegrity.matches(null, known))
        assertFalse(ApkIntegrity.matches("", known))
        assertFalse(ApkIntegrity.matches("pas-un-hash", known))
    }

    @Test
    fun `normalizeSha256 accepts the shapes a manifest may use`() {
        assertEquals(known, UpdateChecker.normalizeSha256(known))
        assertEquals(known, UpdateChecker.normalizeSha256("sha256:$known"))
        assertEquals(known, UpdateChecker.normalizeSha256("SHA256=$known"))
        assertEquals(known, UpdateChecker.normalizeSha256("  ${known.uppercase()}  "))
        assertNull(UpdateChecker.normalizeSha256(""))
        assertNull(UpdateChecker.normalizeSha256(known.dropLast(1)))
    }
}
