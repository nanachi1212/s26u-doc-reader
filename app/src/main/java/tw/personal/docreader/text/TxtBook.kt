package tw.personal.docreader.text

import tw.personal.docreader.chm.ChmEncoding
import tw.personal.docreader.domain.ChineseNormalizer
import tw.personal.docreader.domain.ChmEncodingOverride
import tw.personal.docreader.domain.DocumentType
import tw.personal.docreader.domain.HtmlReadableBook
import tw.personal.docreader.domain.HtmlRenderTemplate
import tw.personal.docreader.domain.ReaderPreferences
import tw.personal.docreader.domain.SearchHit
import tw.personal.docreader.domain.TocNode
import java.io.File

private data class TxtChapter(
    val path: String,
    val title: String,
    val plainText: String,
    val normalizedText: String,
)

/**
 * Plain-text (.txt) book engine with automatic Chinese charset detection (UTF-8 / GB18030 / Big5),
 * chapter splitting, and Traditional/Simplified full-text search.
 */
class TxtBook(
    private val file: File,
    encodingOverride: ChmEncodingOverride = ChmEncodingOverride.AUTO,
) : HtmlReadableBook {

    private val rawBytes: ByteArray = file.readBytes()

    override val type: DocumentType = DocumentType.TXT
    override val title: String = file.nameWithoutExtension
    override val supportsEncodingOverride: Boolean = true

    private var override: ChmEncodingOverride = encodingOverride
    override val currentEncodingOverride: ChmEncodingOverride
        get() = override

    private var chapters: List<TxtChapter> = emptyList()
    private var chapterMap: Map<String, TxtChapter> = emptyMap()

    override var toc: List<TocNode> = emptyList()
        private set
    override var pages: List<String> = emptyList()
        private set
    override var defaultPage: String = "/chapter/0"
        private set

    init {
        rebuildWithEncoding(encodingOverride)
    }

    @Synchronized
    override fun rebuildWithEncoding(override: ChmEncodingOverride) {
        this.override = override
        val decoded = ChmEncoding.decodeText(
            data = rawBytes,
            hint = null,
            override = override,
            isDocument = true,
        ).text.replace("\r\n", "\n").replace('\r', '\n')

        val parsedChapters = splitChapters(decoded)
        chapters = parsedChapters
        chapterMap = parsedChapters.associateBy { it.path }
        pages = parsedChapters.map { it.path }
        toc = parsedChapters.map { TocNode(title = it.title, targetPath = it.path, depth = 0) }
        defaultPage = pages.firstOrNull() ?: "/chapter/0"
    }

    override fun renderPageHtml(
        pagePath: String,
        prefs: ReaderPreferences,
        highlightQuery: String?,
    ): String {
        val chapter = chapterMap[pagePath] ?: chapters.first()
        val bodyHtml = buildString {
            append("<h2>").append(HtmlRenderTemplate.escapeHtml(chapter.title)).append("</h2>\n")
            val lines = chapter.plainText.split('\n')
            for (line in lines) {
                val trimmed = line.trimEnd()
                if (trimmed.isEmpty()) {
                    append("<div style=\"height: 0.6em;\"></div>\n")
                } else {
                    append("<p style=\"margin: 0.35em 0;\">")
                        .append(HtmlRenderTemplate.escapeHtml(trimmed))
                        .append("</p>\n")
                }
            }
        }
        return HtmlRenderTemplate.wrapHtml(
            rawBodyOrFullHtml = bodyHtml,
            prefs = prefs,
            highlightQuery = highlightQuery,
        )
    }

    override fun readResource(path: String): Pair<ByteArray, String>? = null

    override fun resolveLink(href: String, currentPage: String): Pair<String?, String> {
        val clean = href.substringBefore('#')
        return if (chapterMap.containsKey(clean)) clean to "" else null to ""
    }

    override fun search(
        query: String,
        maxResults: Int,
        isCancelled: () -> Boolean,
        onProgress: (Int, Int) -> Unit,
    ): List<SearchHit> {
        val needle = ChineseNormalizer.normalize(query.trim())
        if (needle.isEmpty()) return emptyList()

        val hits = mutableListOf<SearchHit>()
        val total = chapters.size
        for ((idx, ch) in chapters.withIndex()) {
            if (isCancelled() || hits.size >= maxResults) break
            onProgress(idx, total)
            val firstIdx = ch.normalizedText.indexOf(needle)
            if (firstIdx >= 0) {
                var count = 0
                var pos = firstIdx
                while (pos >= 0) {
                    count++
                    pos = ch.normalizedText.indexOf(needle, pos + needle.length)
                }
                val snippet = ChineseNormalizer.extractSnippet(
                    originalText = ch.plainText,
                    matchStart = firstIdx,
                    matchLength = needle.length,
                )
                hits.add(
                    SearchHit(
                        title = ch.title,
                        targetPath = ch.path,
                        pageIndex = idx,
                        matchCount = count,
                        snippet = snippet,
                        query = query.trim(),
                    ),
                )
            }
        }
        onProgress(total, total)
        return hits
    }

    override fun close() {
        // Nothing external to release.
    }

    private fun splitChapters(text: String): List<TxtChapter> {
        if (text.isBlank()) {
            return listOf(TxtChapter("/chapter/0", title, "", ""))
        }

        val lines = text.split('\n')
        val headingIndices = mutableListOf<Int>()
        for ((idx, rawLine) in lines.withIndex()) {
            val line = rawLine.trim()
            if (line.length in 2..60 && CHAPTER_REGEX.matches(line)) {
                headingIndices.add(idx)
            }
        }

        val chunks = mutableListOf<Pair<String, String>>()
        if (headingIndices.size >= 2) {
            if (headingIndices.first() > 0) {
                val preface = lines.subList(0, headingIndices.first()).joinToString("\n").trim()
                if (preface.isNotEmpty()) {
                    chunks.add("序／前言" to preface)
                }
            }
            for (i in headingIndices.indices) {
                val start = headingIndices[i]
                val end = if (i + 1 < headingIndices.size) headingIndices[i + 1] else lines.size
                val heading = lines[start].trim()
                val body = lines.subList(start + 1, end).joinToString("\n").trim()
                chunks.add(heading to body)
            }
        } else {
            val targetChars = 12_000
            var currentTitleIdx = 1
            val sb = StringBuilder()
            for (line in lines) {
                sb.append(line).append('\n')
                if (sb.length >= targetChars) {
                    chunks.add("第 $currentTitleIdx 節" to sb.toString().trimEnd())
                    sb.clear()
                    currentTitleIdx++
                }
            }
            if (sb.isNotEmpty() || chunks.isEmpty()) {
                val label = if (chunks.isEmpty()) title else "第 $currentTitleIdx 節"
                chunks.add(label to sb.toString().trimEnd())
            }
        }

        return chunks.mapIndexed { index, (chTitle, body) ->
            TxtChapter(
                path = "/chapter/$index",
                title = chTitle,
                plainText = body,
                normalizedText = ChineseNormalizer.normalize(body),
            )
        }
    }

    companion object {
        private val CHAPTER_REGEX = Regex(
            "^(第[零一二三四五六七八九十百千萬兩〇0-9]{1,8}[章回節卷部篇集].*|序章.*|楔子.*|尾聲.*|番外.*|後記.*|Chapter\\s+\\d+.*|CHAPTER\\s+\\d+.*)$",
            RegexOption.IGNORE_CASE,
        )
    }
}
