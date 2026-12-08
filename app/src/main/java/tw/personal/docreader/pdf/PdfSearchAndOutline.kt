package tw.personal.docreader.pdf

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.personal.docreader.domain.ChineseNormalizer
import tw.personal.docreader.domain.SearchHit
import tw.personal.docreader.domain.TocNode
import java.io.File

data class PdfPageText(
    val plainText: String,
    val normalizedText: String,
)

/**
 * Extracts PDF bookmark outlines and per-page text via PDFBox-Android with disk-backed temp memory.
 */
object PdfSearchAndOutline {

    suspend fun extractOutline(file: File): List<TocNode> = withContext(Dispatchers.IO) {
        try {
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val outline = doc.documentCatalog.documentOutline ?: return@withContext emptyList()
                val result = mutableListOf<TocNode>()
                fun walk(first: PDOutlineItem?, depth: Int) {
                    var current = first
                    while (current != null) {
                        val title = current.title?.trim().orEmpty()
                        val pageIdx = try {
                            val destPage = current.findDestinationPage(doc)
                            if (destPage != null) doc.pages.indexOf(destPage) else -1
                        } catch (_: Throwable) {
                            -1
                        }
                        if (title.isNotEmpty() && pageIdx >= 0) {
                            result.add(
                                TocNode(
                                    title = title,
                                    pageIndex = pageIdx,
                                    depth = depth,
                                ),
                            )
                        }
                        walk(current.firstChild, depth + 1)
                        current = current.nextSibling
                    }
                }
                walk(outline.firstChild, 0)
                result
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    suspend fun extractAllPageTexts(
        file: File,
        isCancelled: () -> Boolean,
        onProgress: (Int, Int) -> Unit,
    ): List<PdfPageText> = withContext(Dispatchers.IO) {
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val total = doc.numberOfPages
            val stripper = PDFTextStripper()
            val pages = ArrayList<PdfPageText>(total)
            for (pageNum in 1..total) {
                if (isCancelled()) break
                if (pageNum == 1 || pageNum % 5 == 0 || pageNum == total) {
                    onProgress(pageNum, total)
                }
                stripper.startPage = pageNum
                stripper.endPage = pageNum
                val text = try {
                    stripper.getText(doc)
                } catch (_: Throwable) {
                    ""
                }
                pages.add(
                    PdfPageText(
                        plainText = text,
                        normalizedText = ChineseNormalizer.normalize(text),
                    ),
                )
            }
            pages
        }
    }

    fun searchCachedPages(
        pages: List<PdfPageText>,
        query: String,
        maxResults: Int = 250,
    ): List<SearchHit> {
        val needle = ChineseNormalizer.normalize(query.trim())
        if (needle.isEmpty()) return emptyList()

        val hits = mutableListOf<SearchHit>()
        for ((index, page) in pages.withIndex()) {
            if (hits.size >= maxResults) break
            val firstIdx = page.normalizedText.indexOf(needle)
            if (firstIdx >= 0) {
                var count = 0
                var pos = firstIdx
                while (pos >= 0) {
                    count++
                    pos = page.normalizedText.indexOf(needle, pos + needle.length)
                }
                val snippet = ChineseNormalizer.extractSnippet(
                    originalText = page.plainText,
                    matchStart = firstIdx,
                    matchLength = needle.length,
                )
                hits.add(
                    SearchHit(
                        title = "第 ${index + 1} 頁",
                        pageIndex = index,
                        matchCount = count,
                        snippet = snippet,
                        query = query.trim(),
                    ),
                )
            }
        }
        return hits
    }
}
