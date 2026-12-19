package com.bacabuku.tts.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.Charset

/**
 * Unified document loader:
 * - TXT / plain text
 * - PDF with text layer (PdfBox)
 * - Scanned PDF → render page with PdfRenderer + ML Kit OCR
 */
object DocumentLoader {

    data class PageText(
        val pageIndex: Int,
        val bodyText: String
    )

    data class Result(
        val pages: List<PageText>,
        val totalPages: Int,
        val usedOcr: Boolean,
        val sourceType: String          // "txt" | "pdf-text" | "pdf-ocr"
    )

    private const val TAG = "DocumentLoader"
    private const val MIN_TEXT_CHARS_PER_PAGE = 30   // below this → treat as scanned

    suspend fun load(
        context: Context,
        uri: Uri,
        mimeType: String?,
        displayName: String?,
        skipHeadersFooters: Boolean = true,
        onProgress: ((Int, Int) -> Unit)? = null     // current, total for OCR progress
    ): Result = withContext(Dispatchers.IO) {

        val name = (displayName ?: "").lowercase()
        val isTxt = mimeType?.startsWith("text/") == true ||
                name.endsWith(".txt") || name.endsWith(".md") ||
                name.endsWith(".text")

        if (isTxt) {
            return@withContext loadTxt(context, uri)
        }

        // PDF path
        PDFBoxResourceLoader.init(context)

        // 1) Try text-layer extraction first (fast)
        val textResult = tryExtractTextPdf(context, uri, skipHeadersFooters)
        val hasEnoughText = textResult.pages.any { it.bodyText.length >= MIN_TEXT_CHARS_PER_PAGE }

        if (hasEnoughText) {
            return@withContext textResult.copy(usedOcr = false, sourceType = "pdf-text")
        }

        // 2) Fallback to OCR (scanned PDF)
        Log.i(TAG, "Text layer empty/insufficient → switching to OCR")
        return@withContext ocrPdf(context, uri, onProgress)
    }

    // ───────────────────────── TXT ─────────────────────────

    private fun loadTxt(context: Context, uri: Uri): Result {
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            // Try UTF-8 first, then Windows-1252 / ISO as fallback
            val bytes = input.readBytes()
            try {
                String(bytes, Charsets.UTF_8)
            } catch (_: Exception) {
                try {
                    String(bytes, Charset.forName("windows-1252"))
                } catch (_: Exception) {
                    String(bytes, Charsets.ISO_8859_1)
                }
            }
        } ?: ""

        val cleaned = text
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .trim()

        if (cleaned.isBlank()) {
            return Result(emptyList(), 0, false, "txt")
        }

        // Split into "pages" of ~1500 chars so TTS doesn't choke on huge chunks
        val chunks = chunkText(cleaned, 1500)
        val pages = chunks.mapIndexed { i, t -> PageText(i, t) }
        return Result(pages, pages.size, false, "txt")
    }

    private fun chunkText(text: String, maxLen: Int): List<String> {
        if (text.length <= maxLen) return listOf(text)
        val result = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = (start + maxLen).coerceAtMost(text.length)
            if (end < text.length) {
                // break at nearest paragraph or sentence
                val slice = text.substring(start, end)
                val breakAt = listOf("\n\n", ".\n", ". ", "\n")
                    .map { slice.lastIndexOf(it) }
                    .filter { it > maxLen / 3 }
                    .maxOrNull()
                if (breakAt != null) end = start + breakAt + 1
            }
            result.add(text.substring(start, end).trim())
            start = end
        }
        return result.filter { it.isNotBlank() }
    }

    // ───────────────────────── PDF text layer ─────────────────────────

    private fun tryExtractTextPdf(
        context: Context,
        uri: Uri,
        skipHeadersFooters: Boolean
    ): Result {
        context.contentResolver.openInputStream(uri)?.use { input ->
            PDDocument.load(input).use { document ->
                val total = document.numberOfPages
                if (total == 0) return Result(emptyList(), 0, false, "pdf-text")

                val stripper = PDFTextStripper().apply { sortByPosition = true }
                val rawPages = mutableListOf<String>()

                for (p in 1..total) {
                    stripper.startPage = p
                    stripper.endPage = p
                    rawPages.add(stripper.getText(document).trim())
                }

                val pagesLines = rawPages.map { it.lines().map { l -> l.trim() }.filter { it.isNotBlank() } }

                val headerSet: Set<String>
                val footerSet: Set<String>
                if (skipHeadersFooters && total >= 3) {
                    val firsts = pagesLines.flatMap { it.take(2) }
                    val lasts = pagesLines.flatMap { it.takeLast(2) }
                    headerSet = frequent(firsts, total)
                    footerSet = frequent(lasts, total)
                } else {
                    headerSet = emptySet()
                    footerSet = emptySet()
                }

                val bodyPages = pagesLines.mapIndexed { idx, lines ->
                    val cleaned = lines.filter { line ->
                        val n = normalize(line)
                        n !in headerSet && n !in footerSet && !isPageNumber(line)
                    }.joinToString("\n").trim()
                    PageText(idx, cleaned)
                }

                return Result(bodyPages, total, false, "pdf-text")
            }
        }
        return Result(emptyList(), 0, false, "pdf-text")
    }

    private fun frequent(candidates: List<String>, totalPages: Int): Set<String> {
        val minCount = (totalPages * 0.35f).toInt().coerceAtLeast(2)
        return candidates
            .map { normalize(it) }
            .groupingBy { it }
            .eachCount()
            .filter { it.value >= minCount }
            .keys
    }

    private fun normalize(s: String) = s.lowercase()
        .replace(Regex("\\d+"), "#")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun isPageNumber(line: String): Boolean {
        val t = line.trim()
        return t.matches(Regex("^\\d+$")) ||
                t.matches(Regex("(?i)^(page|halaman|hlm)\\.?\\s*\\d+.*")) ||
                t.matches(Regex("^\\d+\\s*/\\s*\\d+$")) ||
                t.matches(Regex("^\\d+\\s+of\\s+\\d+$", RegexOption.IGNORE_CASE))
    }

    // ───────────────────────── OCR (scanned PDF) ─────────────────────────

    private suspend fun ocrPdf(
        context: Context,
        uri: Uri,
        onProgress: ((Int, Int) -> Unit)?
    ): Result {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: return Result(emptyList(), 0, true, "pdf-ocr")

        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val pages = mutableListOf<PageText>()

        try {
            PdfRenderer(pfd).use { renderer ->
                val total = renderer.pageCount
                // Limit resolution to keep memory reasonable (~150 DPI-ish)
                val maxDim = 1600

                for (i in 0 until total) {
                    onProgress?.invoke(i + 1, total)
                    renderer.openPage(i).use { page ->
                        val scale = minOf(
                            maxDim.toFloat() / page.width,
                            maxDim.toFloat() / page.height,
                            2.0f          // don't upscale too much
                        ).coerceAtLeast(1.0f)

                        val w = (page.width * scale).toInt().coerceAtLeast(1)
                        val h = (page.height * scale).toInt().coerceAtLeast(1)

                        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                        val text = try {
                            val image = InputImage.fromBitmap(bitmap, 0)
                            val result = recognizer.process(image).await()
                            result.text.trim()
                        } catch (e: Exception) {
                            Log.e(TAG, "OCR failed page $i", e)
                            ""
                        } finally {
                            bitmap.recycle()
                        }

                        if (text.isNotBlank()) {
                            pages.add(PageText(i, text))
                        }
                    }
                }
            }
        } finally {
            try { pfd.close() } catch (_: Exception) {}
            recognizer.close()
        }

        return Result(pages, pages.size, true, "pdf-ocr")
    }
}
