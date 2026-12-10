package com.trucdecomptable.ollamachat.ui.documents

import android.content.Context
import android.net.Uri
import com.trucdecomptable.ollamachat.data.db.ImageStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * Extracts readable text from user-picked documents.
 *
 *  - fichier texte   -> raw text (UTF-8)
 *  - application/pdf -> PDFBox text layer
 *  - docx            -> word/document.xml paragraphs
 *  - images          -> downscaled JPEG bytes (sent to vision models)
 */
object DocumentExtractor {

    /** Guard against a multi-hundred-MB pick eating the heap. */
    private const val MAX_INPUT_BYTES = 32 * 1024 * 1024

    /** Expanded-size ceiling for a ZIP entry (decompression bomb). */
    private const val MAX_DECOMPRESSED_BYTES = 64 * 1024 * 1024

    /** Extracted text is capped so one document cannot swallow the whole context. */
    private const val MAX_TEXT_CHARS = 60_000

    data class Extracted(
        val text: String? = null,
        val imageBytes: ByteArray? = null,
        val label: String,
        /**
         * Set when nothing usable was extracted. The reason used to be
         * returned as the "text", so a protected PDF was imported as a
         * document whose content was the error message.
         */
        val error: String? = null,
    ) {
        // ByteArray in a data class: identity equality is the sane behaviour here.
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = System.identityHashCode(this)
    }

    suspend fun extract(context: Context, uri: Uri, mime: String): Extracted =
        withContext(Dispatchers.IO) {
            val name = queryName(context, uri) ?: "document"
            when {
                mime.startsWith("image/") -> {
                    val bytes = ImageStore.downscale(readBytes(context, uri))
                    if (bytes == null) {
                        Extracted(label = name, error = "image illisible ou vide")
                    } else {
                        Extracted(label = name, imageBytes = bytes)
                    }
                }
                mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true) ->
                    extractPdf(context, uri).fold(
                        onSuccess = { Extracted(text = truncate(it), label = name) },
                        onFailure = { Extracted(label = name, error = it.message) },
                    )
                mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ||
                    name.endsWith(".docx", ignoreCase = true) ->
                    extractDocx(context, uri).fold(
                        onSuccess = { Extracted(text = truncate(it), label = name) },
                        onFailure = { Extracted(label = name, error = it.message) },
                    )
                else -> runCatching { readText(context, uri) }.fold(
                    onSuccess = { Extracted(text = truncate(it), label = name) },
                    onFailure = { Extracted(label = name, error = it.message) },
                )
            }
        }

    private fun truncate(text: String): String =
        if (text.length <= MAX_TEXT_CHARS) text
        else text.take(MAX_TEXT_CHARS) + "\n\n[… document tronqué, trop long pour le contexte]"

    private fun extractPdf(context: Context, uri: Uri): Result<String> {
        return try {
            com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context)
            val bytes = readBytes(context, uri)
            com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes).use { doc ->
                Result.success(
                    com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc)
                        .ifBlank { "PDF sans texte extractible (document scanné ?)" }
                )
            }
        } catch (e: OutOfMemoryError) {
            Result.failure(IllegalStateException("PDF trop volumineux pour être lu sur cet appareil.", e))
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Impossible d'extraire le texte du PDF : ${e.message}", e))
        }
    }

    private fun extractDocx(context: Context, uri: Uri): Result<String> {
        return try {
            val bytes = readBytes(context, uri)
            val sb = StringBuilder()
            ZipInputStream(bytes.inputStream()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (entry.name == "word/document.xml") {
                        // Bounded read: a .docx is a ZIP, and its compressed
                        // size says nothing about the expanded XML — a crafted
                        // file used to be able to exhaust the heap here.
                        val xml = zip.readCapped(MAX_DECOMPRESSED_BYTES).toString(Charsets.UTF_8)
                        // Paragraphs -> newlines, then strip all tags.
                        sb.append(
                            xml.replace("</w:p>", "\n")
                                .replace(Regex("<[^>]+>"), "")
                                .trim()
                        )
                        break
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            Result.success(sb.toString().ifBlank { "Aucun texte trouvé dans le document." })
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Impossible de lire le DOCX : ${e.message}", e))
        }
    }

    private fun ZipInputStream.readCapped(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val n = read(buf)
            if (n == -1) break
            total += n
            if (total > limit) error("entrée décompressée de plus de ${limit / (1024 * 1024)} Mo")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun readText(context: Context, uri: Uri): String {
        return readBytes(context, uri).toString(Charsets.UTF_8)
    }

    private fun readBytes(context: Context, uri: Uri): ByteArray {
        val bos = ByteArrayOutputStream()
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(64 * 1024)
            var total = 0
            var n = input.read(buf)
            while (n != -1) {
                total += n
                if (total > MAX_INPUT_BYTES) break
                bos.write(buf, 0, n)
                n = input.read(buf)
            }
        }
        return bos.toByteArray()
    }

    private fun queryName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) {
            null
        }
    }
}
