package com.bacabuku.tts.pdf

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream

/**
 * Lightweight PDF text extractor that tries to skip repeated headers & footers.
 *
 * Strategy:
 * 1. Extract text + approximate vertical positions per page.
 * 2. Detect lines that appear near the top/bottom on many pages (same text).
 * 3. Remove those repeated lines from the final content.
 */
object PdfTextExtractor {

    data class PageText(
        val pageIndex: Int,          // 0-based
        val bodyText: String,
        val rawText: String
    )

    data class ExtractionResult(
        val pages: List<PageText>,
        val fullBodyText: String,
        val totalPages: Int
    )

    fun init(context: Context) {
        PDFBoxResourceLoader.init(context)
    }

    suspend fun extract(
        context: Context,
        uri: Uri,
        skipHeadersFooters: Boolean = true
    ): ExtractionResult = withContext(Dispatchers.IO) {
        init(context)
        context.contentResolver.openInputStream(uri)?.use { input ->
            extractFromStream(input, skipHeadersFooters)
        } ?: ExtractionResult(emptyList(), "", 0)
    }

    private fun extractFromStream(
        input: InputStream,
        skipHeadersFooters: Boolean
    ): ExtractionResult {
        PDDocument.load(input).use { document ->
            val totalPages = document.numberOfPages
            if (totalPages == 0) {
                return ExtractionResult(emptyList(), "", 0)
            }

            // First pass: collect candidate header/footer lines
            val headerCandidates = mutableMapOf<String, Int>()
            val footerCandidates = mutableMapOf<String, Int>()
            val pageRawTexts = mutableListOf<String>()
            val pageLineLists = mutableListOf<List<LineInfo>>()

            val stripper = object : PDFTextStripper() {
                private val lines = mutableListOf<LineInfo>()
                private var currentY = -1f
                private val currentLine = StringBuilder()

                override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
                    if (textPositions.isEmpty()) return
                    val y = textPositions[0].y
                    // Group by approximate Y (line)
                    if (currentY < 0 || kotlin.math.abs(y - currentY) > 4f) {
                        if (currentLine.isNotEmpty()) {
                            lines.add(LineInfo(currentLine.toString().trim(), currentY))
                            currentLine.clear()
                        }
                        currentY = y
                    }
                    currentLine.append(text)
                }

                fun finishPage(): List<LineInfo> {
                    if (currentLine.isNotEmpty()) {
                        lines.add(LineInfo(currentLine.toString().trim(), currentY))
                        currentLine.clear()
                    }
                    val result = lines.toList()
                    lines.clear()
                    currentY = -1f
                    return result
                }
            }

            stripper.sortByPosition = true

            for (page in 1..totalPages) {
                stripper.startPage = page
                stripper.endPage = page
                val raw = stripper.getText(document).trim()
                pageRawTexts.add(raw)

                // Re-run with position tracking is heavy; for simplicity we use a second lightweight pass
                // using the basic stripper for positions is complex, so we use heuristic on lines.
            }

            // Simpler robust approach for lightweight app:
            // Split each page into lines, take first 2 and last 2 lines as potential header/footer.
            // Count frequency across pages. If a line appears on >= 40% of pages → treat as header/footer.
            val allFirstLines = mutableListOf<String>()
            val allLastLines = mutableListOf<String>()

            val pagesLines = pageRawTexts.map { text ->
                text.lines().map { it.trim() }.filter { it.isNotBlank() }
            }

            pagesLines.forEach { lines ->
                if (lines.isNotEmpty()) {
                    allFirstLines.add(lines.first())
                    if (lines.size > 1) allFirstLines.add(lines[1])
                }
                if (lines.isNotEmpty()) {
                    allLastLines.add(lines.last())
                    if (lines.size > 1) allLastLines.add(lines[lines.size - 2])
                }
            }

            fun frequentLines(candidates: List<String>, threshold: Float = 0.35f): Set<String> {
                if (totalPages < 3) return emptySet()
                val counts = candidates.groupingBy { normalize(it) }.eachCount()
                val minCount = (totalPages * threshold).toInt().coerceAtLeast(2)
                return counts.filter { it.value >= minCount }.keys
            }

            val headerSet = if (skipHeadersFooters) frequentLines(allFirstLines) else emptySet()
            val footerSet = if (skipHeadersFooters) frequentLines(allLastLines) else emptySet()

            val pageResults = mutableListOf<PageText>()
            val bodyBuilder = StringBuilder()

            pagesLines.forEachIndexed { index, lines ->
                val cleaned = lines.filter { line ->
                    val n = normalize(line)
                    n !in headerSet && n !in footerSet && !isPageNumber(line)
                }
                val body = cleaned.joinToString("\n").trim()
                pageResults.add(PageText(index, body, pageRawTexts[index]))
                if (body.isNotBlank()) {
                    if (bodyBuilder.isNotEmpty()) bodyBuilder.append("\n\n")
                    bodyBuilder.append(body)
                }
            }

            return ExtractionResult(
                pages = pageResults,
                fullBodyText = bodyBuilder.toString().trim(),
                totalPages = totalPages
            )
        }
    }

    private data class LineInfo(val text: String, val y: Float)

    private fun normalize(s: String): String {
        return s.lowercase()
            .replace(Regex("\\d+"), "#")          // page numbers → #
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun isPageNumber(line: String): Boolean {
        val t = line.trim()
        // pure number or "Page 12" / "12 / 345" style
        return t.matches(Regex("^\\d+$")) ||
                t.matches(Regex("(?i)^(page|halaman|hlm)\\.?\\s*\\d+.*")) ||
                t.matches(Regex("^\\d+\\s*/\\s*\\d+$")) ||
                t.matches(Regex("^\\d+\\s+of\\s+\\d+$", RegexOption.IGNORE_CASE))
    }
}
