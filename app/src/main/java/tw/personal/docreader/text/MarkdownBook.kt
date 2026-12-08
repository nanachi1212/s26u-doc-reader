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

private data class MdSection(
    val title: String,
    val fragment: String,
    val plainText: String,
    val normalizedText: String,
)

/**
 * Pure-Kotlin Markdown (.md / .markdown) reader with ATX heading TOC extraction,
 * tables/code/blockquote/list rendering, and Traditional/Simplified full-text search.
 */
class MarkdownBook(
    private val file: File,
    encodingOverride: ChmEncodingOverride = ChmEncodingOverride.AUTO,
) : HtmlReadableBook {

    private val rawBytes: ByteArray = file.readBytes()

    override val type: DocumentType = DocumentType.MARKDOWN
    override val title: String = file.nameWithoutExtension
    override val supportsEncodingOverride: Boolean = true

    private var override: ChmEncodingOverride = encodingOverride
    override val currentEncodingOverride: ChmEncodingOverride
        get() = override

    private var bodyHtml: String = ""
    private var sections: List<MdSection> = emptyList()

    override var toc: List<TocNode> = emptyList()
        private set
    override val pages: List<String> = listOf(DOC_PATH)
    override val defaultPage: String = DOC_PATH

    init {
        rebuildWithEncoding(encodingOverride)
    }

    @Synchronized
    override fun rebuildWithEncoding(override: ChmEncodingOverride) {
        this.override = override
        val markdown = ChmEncoding.decodeText(
            data = rawBytes,
            hint = null,
            override = override,
            isDocument = true,
        ).text.replace("\r\n", "\n").replace('\r', '\n')

        val parsed = convertMarkdownToHtmlAndToc(markdown)
        bodyHtml = parsed.html
        toc = parsed.toc
        sections = parsed.sections
    }

    override fun renderPageHtml(
        pagePath: String,
        prefs: ReaderPreferences,
        highlightQuery: String?,
    ): String {
        return HtmlRenderTemplate.wrapHtml(
            rawBodyOrFullHtml = bodyHtml,
            prefs = prefs,
            highlightQuery = highlightQuery,
        )
    }

    override fun readResource(path: String): Pair<ByteArray, String>? = null

    override fun resolveLink(href: String, currentPage: String): Pair<String?, String> {
        val cleaned = href.trim()
        if (cleaned.startsWith('#')) {
            return DOC_PATH to cleaned.removePrefix("#")
        }
        return null to ""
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
        val total = sections.size
        for ((idx, sec) in sections.withIndex()) {
            if (isCancelled() || hits.size >= maxResults) break
            onProgress(idx, total)

            val firstIdx = sec.normalizedText.indexOf(needle)
            if (firstIdx >= 0) {
                var count = 0
                var pos = firstIdx
                while (pos >= 0) {
                    count++
                    pos = sec.normalizedText.indexOf(needle, pos + needle.length)
                }
                val snippet = ChineseNormalizer.extractSnippet(
                    originalText = sec.plainText,
                    matchStart = firstIdx,
                    matchLength = needle.length,
                )
                val target = if (sec.fragment.isNotEmpty()) "$DOC_PATH#${sec.fragment}" else DOC_PATH
                hits.add(
                    SearchHit(
                        title = sec.title,
                        targetPath = target,
                        pageIndex = 0,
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

    private data class ParsedMarkdown(
        val html: String,
        val toc: List<TocNode>,
        val sections: List<MdSection>,
    )

    private fun convertMarkdownToHtmlAndToc(markdown: String): ParsedMarkdown {
        val lines = markdown.split('\n')
        val out = StringBuilder()
        val tocNodes = mutableListOf<TocNode>()
        val sectionBuilders = mutableListOf<Triple<String, String, StringBuilder>>()
        sectionBuilders.add(Triple(title, "", StringBuilder()))

        var headingCounter = 0
        var i = 0
        var inCodeBlock = false
        var codeFenceMarker = ""
        val codeBuffer = StringBuilder()

        fun appendPlainToSection(text: String) {
            sectionBuilders.last().third.append(text).append('\n')
        }

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            if (inCodeBlock) {
                if (trimmed.startsWith(codeFenceMarker)) {
                    out.append("<pre><code>")
                        .append(HtmlRenderTemplate.escapeHtml(codeBuffer.toString()))
                        .append("</code></pre>\n")
                    appendPlainToSection(codeBuffer.toString())
                    codeBuffer.clear()
                    inCodeBlock = false
                } else {
                    codeBuffer.append(line).append('\n')
                }
                i++
                continue
            }

            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                inCodeBlock = true
                codeFenceMarker = trimmed.take(3)
                codeBuffer.clear()
                i++
                continue
            }

            // ATX Headings
            val headingMatch = HEADING_REGEX.matchEntire(trimmed)
            if (headingMatch != null) {
                val level = headingMatch.groupValues[1].length.coerceIn(1, 6)
                val headingText = headingMatch.groupValues[2].trimEnd('#', ' ')
                val anchorId = "h-${headingCounter++}"
                tocNodes.add(
                    TocNode(
                        title = headingText,
                        targetPath = DOC_PATH,
                        fragment = anchorId,
                        depth = level - 1,
                    ),
                )
                sectionBuilders.add(Triple(headingText, anchorId, StringBuilder(headingText).append('\n')))
                out.append("<h$level id=\"$anchorId\">")
                    .append(renderInline(headingText))
                    .append("</h$level>\n")
                i++
                continue
            }

            // Horizontal rules
            if (HR_REGEX.matches(trimmed)) {
                out.append("<hr />\n")
                i++
                continue
            }

            // Blockquote
            if (trimmed.startsWith('>')) {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith('>')) {
                    quoteLines.add(lines[i].trim().removePrefix(">").trimStart())
                    i++
                }
                val joined = quoteLines.joinToString("\n")
                appendPlainToSection(joined)
                out.append("<blockquote>").append(renderInline(joined).replace("\n", "<br />")).append("</blockquote>\n")
                continue
            }

            // GFM Table
            if (trimmed.contains('|') && i + 1 < lines.size && TABLE_SEP_REGEX.matches(lines[i + 1].trim())) {
                val headers = splitTableRow(trimmed)
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].trim().contains('|') && lines[i].trim().isNotEmpty()) {
                    rows.add(splitTableRow(lines[i].trim()))
                    i++
                }
                out.append("<table><thead><tr>")
                for (h in headers) {
                    out.append("<th>").append(renderInline(h)).append("</th>")
                }
                out.append("</tr></thead><tbody>\n")
                appendPlainToSection(headers.joinToString(" "))
                for (row in rows) {
                    out.append("<tr>")
                    for (cell in row) {
                        out.append("<td>").append(renderInline(cell)).append("</td>")
                    }
                    out.append("</tr>\n")
                    appendPlainToSection(row.joinToString(" "))
                }
                out.append("</tbody></table>\n")
                continue
            }

            // Unordered / Ordered Lists
            if (UL_REGEX.matches(line) || OL_REGEX.matches(line)) {
                val ordered = OL_REGEX.matches(line)
                val tag = if (ordered) "ol" else "ul"
                out.append("<$tag>\n")
                while (i < lines.size) {
                    val cur = lines[i]
                    val match = if (ordered) OL_REGEX.matchEntire(cur) else UL_REGEX.matchEntire(cur)
                    if (match == null) break
                    val itemText = match.groupValues[1]
                    appendPlainToSection(itemText)
                    val renderedItem = when {
                        itemText.startsWith("[ ] ") -> "&#9744; " + renderInline(itemText.removePrefix("[ ] "))
                        itemText.startsWith("[x] ", ignoreCase = true) -> "&#9745; " + renderInline(itemText.drop(4))
                        else -> renderInline(itemText)
                    }
                    out.append("<li>").append(renderedItem).append("</li>\n")
                    i++
                }
                out.append("</$tag>\n")
                continue
            }

            // Blank line
            if (trimmed.isEmpty()) {
                i++
                continue
            }

            // Paragraph
            val paraLines = mutableListOf<String>()
            while (i < lines.size) {
                val cur = lines[i]
                val curTrim = cur.trim()
                if (curTrim.isEmpty() ||
                    curTrim.startsWith("```") ||
                    curTrim.startsWith("~~~") ||
                    HEADING_REGEX.matches(curTrim) ||
                    HR_REGEX.matches(curTrim) ||
                    curTrim.startsWith('>') ||
                    UL_REGEX.matches(cur) ||
                    OL_REGEX.matches(cur)
                ) {
                    break
                }
                paraLines.add(curTrim)
                i++
            }
            val joined = paraLines.joinToString(" ")
            appendPlainToSection(joined)
            out.append("<p>").append(renderInline(joined)).append("</p>\n")
        }

        if (inCodeBlock && codeBuffer.isNotEmpty()) {
            out.append("<pre><code>").append(HtmlRenderTemplate.escapeHtml(codeBuffer.toString())).append("</code></pre>\n")
            appendPlainToSection(codeBuffer.toString())
        }

        val builtSections = sectionBuilders
            .filter { it.third.isNotBlank() }
            .map { (secTitle, frag, sb) ->
                val plain = sb.toString()
                MdSection(
                    title = secTitle,
                    fragment = frag,
                    plainText = plain,
                    normalizedText = ChineseNormalizer.normalize(plain),
                )
            }

        return ParsedMarkdown(
            html = out.toString(),
            toc = tocNodes.ifEmpty { listOf(TocNode(title = title, targetPath = DOC_PATH, depth = 0)) },
            sections = builtSections,
        )
    }

    private fun renderInline(raw: String): String {
        var escaped = HtmlRenderTemplate.escapeHtml(raw)
        // Inline code
        escaped = INLINE_CODE_REGEX.replace(escaped) { m ->
            "<code>${m.groupValues[1]}</code>"
        }
        // Images
        escaped = IMAGE_REGEX.replace(escaped) { m ->
            val alt = m.groupValues[1]
            val src = m.groupValues[2]
            "<img alt=\"$alt\" src=\"$src\" />"
        }
        // Links
        escaped = LINK_REGEX.replace(escaped) { m ->
            val label = m.groupValues[1]
            val url = m.groupValues[2]
            if (url.startsWith("#")) {
                "<a href=\"$url\">$label</a>"
            } else {
                "$label ($url)"
            }
        }
        // Bold, italic, strikethrough
        escaped = BOLD_REGEX.replace(escaped) { m -> "<strong>${m.groupValues[2]}</strong>" }
        escaped = STRIKE_REGEX.replace(escaped) { m -> "<del>${m.groupValues[1]}</del>" }
        escaped = ITALIC_STAR_REGEX.replace(escaped) { m -> "<em>${m.groupValues[1]}</em>" }
        return escaped
    }

    private fun splitTableRow(row: String): List<String> {
        return row.trim().trim('|').split('|').map { it.trim() }
    }

    companion object {
        const val DOC_PATH = "/doc"
        private val HEADING_REGEX = Regex("^(#{1,6})\\s+(.+)$")
        private val HR_REGEX = Regex("^([-*_])(?:\\s*\\1){2,}$")
        private val TABLE_SEP_REGEX = Regex("^\\|?(?:\\s*:?-{3,}:?\\s*\\|)+\\s*:?-{3,}:?\\s*\\|?$")
        private val UL_REGEX = Regex("^\\s*[-*+]\\s+(.+)$")
        private val OL_REGEX = Regex("^\\s*\\d+\\.\\s+(.+)$")
        private val INLINE_CODE_REGEX = Regex("`([^`]+)`")
        private val IMAGE_REGEX = Regex("!\\[([^\\]]*)]\\(([^)]+)\\)")
        private val LINK_REGEX = Regex("\\[([^\\]]+)]\\(([^)]+)\\)")
        private val BOLD_REGEX = Regex("(\\*\\*|__)(.+?)\\1")
        private val STRIKE_REGEX = Regex("~~(.+?)~~")
        private val ITALIC_STAR_REGEX = Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)")
    }
}
