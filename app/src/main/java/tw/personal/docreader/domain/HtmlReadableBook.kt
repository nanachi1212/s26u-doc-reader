package tw.personal.docreader.domain

import java.io.Closeable

/**
 * Unified contract implemented by HTML-rendered document engines (CHM, EPUB, TXT, Markdown).
 */
interface HtmlReadableBook : Closeable {
    val type: DocumentType
    val title: String
    val toc: List<TocNode>
    val pages: List<String>
    val defaultPage: String
    val supportsEncodingOverride: Boolean
    val currentEncodingOverride: ChmEncodingOverride

    fun rebuildWithEncoding(override: ChmEncodingOverride)
    fun renderPageHtml(pagePath: String, prefs: ReaderPreferences, highlightQuery: String?): String
    fun readResource(path: String): Pair<ByteArray, String>?
    fun resolveLink(href: String, currentPage: String): Pair<String?, String>
    fun search(
        query: String,
        maxResults: Int = 200,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): List<SearchHit>
}
