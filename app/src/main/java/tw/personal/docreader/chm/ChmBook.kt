package tw.personal.docreader.chm

import tw.personal.docreader.domain.ChineseNormalizer
import tw.personal.docreader.domain.ChmEncodingOverride
import tw.personal.docreader.domain.DocumentType
import tw.personal.docreader.domain.HtmlReadableBook
import tw.personal.docreader.domain.HtmlRenderTemplate
import tw.personal.docreader.domain.ReaderPreferences
import tw.personal.docreader.domain.SearchHit
import tw.personal.docreader.domain.TocNode
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.Locale

data class ChmPageText(
    val title: String,
    val plainText: String,
    val normalizedText: String,
)

/**
 * High-level CHM book controller implementing [HtmlReadableBook]:
 * entry resolution, .hhc TOC parsing, Traditional/Simplified search, and mobile HTML rendering.
 */
class ChmBook(
    private val file: File,
    encodingOverride: ChmEncodingOverride = ChmEncodingOverride.AUTO,
) : HtmlReadableBook {
    private val archive = ChmArchive(file)

    override val type: DocumentType = DocumentType.CHM
    override val supportsEncodingOverride: Boolean = true

    var override: ChmEncodingOverride = encodingOverride
        private set

    override val currentEncodingOverride: ChmEncodingOverride
        get() = override

    private var entriesByDecodedName: LinkedHashMap<String, ChmEntry> = LinkedHashMap()
    private var lookup: HashMap<String, String> = HashMap()
    private var htmlPageNames: List<String> = emptyList()
    private val pageCache = HashMap<String, ChmPageText>()

    var bookTitle: String = file.nameWithoutExtension
        private set
    var tocNodes: List<TocNode> = emptyList()
        private set
    var homePage: String = ""
        private set

    override val title: String get() = bookTitle
    override val toc: List<TocNode> get() = tocNodes
    override val pages: List<String> get() = htmlPageNames
    override val defaultPage: String get() = homePage

    init {
        rebuildIndex(encodingOverride)
    }

    override fun rebuildWithEncoding(override: ChmEncodingOverride) {
        rebuildIndex(override)
    }

    @Synchronized
    fun rebuildIndex(newOverride: ChmEncodingOverride) {
        override = newOverride
        pageCache.clear()
        entriesByDecodedName = archive.listDecodedNames(newOverride)
        lookup = HashMap(entriesByDecodedName.size * 2)

        for ((decodedName, entry) in entriesByDecodedName) {
            lookup[canonicalKey(decodedName)] = decodedName
            ChmEncoding.decodeStrictOrNull(entry.rawName, "UTF-8")?.let { utf8 ->
                lookup.putIfAbsent(canonicalKey(utf8), decodedName)
            }
            if (newOverride != ChmEncodingOverride.AUTO) {
                val legacyName = ChmEncoding.decodeEntryName(entry.rawName, archive.hintEncoding, newOverride).text
                lookup.putIfAbsent(canonicalKey(legacyName), decodedName)
            }
        }

        htmlPageNames = entriesByDecodedName.keys.filter { name ->
            val lower = name.lowercase(Locale.ROOT)
            lower.endsWith(".htm") || lower.endsWith(".html") || lower.endsWith(".xhtml")
        }

        val titleBytes = archive.systemRecords[3]?.let { ChmEncoding.trimTrailingNulls(it) }
        bookTitle = if (titleBytes != null && titleBytes.isNotEmpty()) {
            ChmEncoding.decodeText(titleBytes, archive.hintEncoding, newOverride).text.ifBlank { file.nameWithoutExtension }
        } else {
            file.nameWithoutExtension
        }

        tocNodes = parseToc()
        // 上一章／下一章與「第 N 節」要照 .hhc 目錄順序走，而不是封存檔裡的檔名排序
        // （檔名排序會讓「飛行人」的下一章變成同字首的「飛行掃帚」）。
        htmlPageNames = readingOrder(tocNodes, htmlPageNames)

        val homeBytes = archive.systemRecords[2]?.let { ChmEncoding.trimTrailingNulls(it) }
        val homeRaw = if (homeBytes != null && homeBytes.isNotEmpty()) {
            ChmEncoding.decodeText(homeBytes, archive.hintEncoding, newOverride).text
        } else {
            ""
        }
        val resolvedHome = if (homeRaw.isNotBlank()) resolveLink(homeRaw, "/").first else null
        homePage = resolvedHome?.takeIf { it in htmlPageNames }
            ?: tocNodes.firstOrNull { it.targetPath in htmlPageNames }?.targetPath
            ?: htmlPageNames.firstOrNull()
            ?: throw IllegalStateException("此 CHM 沒有可閱讀的 HTML 頁面。")
    }

    fun getAllHtmlPages(): List<String> = htmlPageNames

    override fun resolveLink(href: String, currentPage: String): Pair<String?, String> {
        var cleaned = href.trim().replace('\\', '/')
        if (cleaned.contains("::")) {
            cleaned = cleaned.substringAfter("::")
        }
        val hashIdx = cleaned.indexOf('#')
        val pathPartRaw = if (hashIdx >= 0) cleaned.substring(0, hashIdx) else cleaned
        val fragmentRaw = if (hashIdx >= 0) cleaned.substring(hashIdx + 1) else ""

        val colonIdx = pathPartRaw.indexOf(':')
        if (colonIdx > 0 && !pathPartRaw.startsWith('/')) {
            val scheme = pathPartRaw.substring(0, colonIdx).lowercase(Locale.ROOT)
            if (scheme in setOf("http", "https", "mailto", "javascript", "data", "tel")) {
                return null to decodeComponent(fragmentRaw)
            }
        }

        val decodedPath = decodeComponent(pathPartRaw)
        val decodedFragment = decodeComponent(fragmentRaw)

        val candidateBases = mutableListOf(currentPage)
        if (override != ChmEncodingOverride.AUTO) {
            entriesByDecodedName[currentPage]?.let { entry ->
                val legacyBase = ChmEncoding.decodeEntryName(entry.rawName, archive.hintEncoding, override).text
                if (legacyBase != currentPage) candidateBases.add(legacyBase)
            }
        }

        for (base in candidateBases) {
            val combined = when {
                decodedPath.isEmpty() -> base
                decodedPath.startsWith('/') -> decodedPath
                else -> {
                    val baseDir = base.substringBeforeLast('/', "")
                    if (baseDir.isEmpty()) "/$decodedPath" else "$baseDir/$decodedPath"
                }
            }
            val hit = lookup[canonicalKey(combined)]
            if (hit != null) {
                return hit to decodedFragment
            }
        }
        return null to decodedFragment
    }

    fun readAssetBytes(path: String): ByteArray? {
        val resolved = lookup[canonicalKey(path)] ?: return null
        val entry = entriesByDecodedName[resolved] ?: return null
        return archive.readRaw(entry)
    }

    override fun readResource(path: String): Pair<ByteArray, String>? {
        val bytes = readAssetBytes(path) ?: return null
        return bytes to HtmlRenderTemplate.guessMimeType(path)
    }

    fun readDecodedHtml(pageName: String): DecodedText {
        val entry = entriesByDecodedName[pageName]
            ?: throw IllegalArgumentException("找不到頁面：$pageName")
        val raw = archive.readRaw(entry)
        return ChmEncoding.decodeText(raw, archive.hintEncoding, override, isDocument = true)
    }

    fun getOrParsePageText(pageName: String): ChmPageText {
        pageCache[pageName]?.let { return it }
        val decoded = readDecodedHtml(pageName)
        val (pageTitle, plain, norm) = HtmlRenderTemplate.extractTitleAndText(
            html = decoded.text,
            fallbackTitle = pageName.substringAfterLast('/'),
        )
        val parsed = ChmPageText(pageTitle, plain, norm)
        pageCache[pageName] = parsed
        return parsed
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
        val total = htmlPageNames.size
        for ((index, pageName) in htmlPageNames.withIndex()) {
            if (isCancelled() || hits.size >= maxResults) break
            if (index % 20 == 0) onProgress(index, total)

            val page = getOrParsePageText(pageName)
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
                        title = page.title,
                        targetPath = pageName,
                        pageIndex = index,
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

    override fun renderPageHtml(
        pagePath: String,
        prefs: ReaderPreferences,
        highlightQuery: String?,
    ): String {
        val decoded = readDecodedHtml(pagePath)
        return HtmlRenderTemplate.wrapHtml(
            rawBodyOrFullHtml = decoded.text,
            prefs = prefs,
            highlightQuery = highlightQuery,
        )
    }

    private fun parseToc(): List<TocNode> {
        val rec0Bytes = archive.systemRecords[0]?.let { ChmEncoding.trimTrailingNulls(it) }
        val hhcCandidate = if (rec0Bytes != null && rec0Bytes.isNotEmpty()) {
            val rawName = ChmEncoding.decodeText(rec0Bytes, archive.hintEncoding, override).text
            resolveLink(rawName, "/").first
        } else {
            null
        }
        val hhcName = hhcCandidate ?: entriesByDecodedName.keys.firstOrNull {
            it.lowercase(Locale.ROOT).endsWith(".hhc")
        }

        if (hhcName != null) {
            val html = readDecodedHtml(hhcName).text
            val parsed = parseHhcNodes(html, hhcName)
            if (parsed.isNotEmpty()) return parsed
        }

        return htmlPageNames.map { name ->
            TocNode(
                title = getOrParsePageText(name).title,
                targetPath = name,
                depth = 0,
            )
        }
    }

    private fun parseHhcNodes(html: String, hhcName: String): List<TocNode> {
        val result = mutableListOf<TocNode>()
        var depth = -1
        var currentParams: MutableMap<String, String>? = null
        val tagRegex = Regex("<(/?)(ul|object|param)\\b([^>]*)>", RegexOption.IGNORE_CASE)

        for (match in tagRegex.findAll(html)) {
            val isClosing = match.groupValues[1] == "/"
            val tagName = match.groupValues[2].lowercase(Locale.ROOT)
            val attrsRaw = match.groupValues[3]

            when (tagName) {
                "ul" -> {
                    depth = if (isClosing) (depth - 1).coerceAtLeast(-1) else depth + 1
                }
                "object" -> {
                    if (!isClosing) {
                        val attrs = parseTagAttrs(attrsRaw)
                        if (attrs["type"]?.equals("text/sitemap", ignoreCase = true) == true) {
                            currentParams = HashMap()
                        }
                    } else if (currentParams != null) {
                        val title = currentParams["name"].orEmpty().trim()
                        if (title.isNotEmpty()) {
                            val local = currentParams["local"].orEmpty()
                            val (resolvedPath, fragment) = if (local.isNotBlank()) {
                                resolveLink(local, hhcName)
                            } else {
                                null to ""
                            }
                            result.add(
                                TocNode(
                                    title = HtmlRenderTemplate.decodeHtmlEntities(title),
                                    targetPath = resolvedPath.orEmpty(),
                                    fragment = fragment,
                                    depth = depth.coerceAtLeast(0),
                                ),
                            )
                        }
                        currentParams = null
                    }
                }
                "param" -> {
                    if (!isClosing && currentParams != null) {
                        val attrs = parseTagAttrs(attrsRaw)
                        val name = attrs["name"]?.lowercase(Locale.ROOT)
                        val value = attrs["value"]
                        if (name != null && value != null) {
                            currentParams[name] = value
                        }
                    }
                }
            }
        }
        return result
    }

    private fun parseTagAttrs(raw: String): Map<String, String> {
        val attrs = HashMap<String, String>()
        val attrRegex = Regex("([a-zA-Z0-9_:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")
        for (m in attrRegex.findAll(raw)) {
            val key = m.groupValues[1].lowercase(Locale.ROOT)
            val value = m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }
            attrs[key] = value
        }
        return attrs
    }

    private fun decodeComponent(value: String): String {
        if (!value.contains('%')) return value
        val baos = ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 2 < value.length) {
                val hex = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    baos.write(hex)
                    i += 3
                    continue
                }
            }
            baos.write(ch.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        val bytes = baos.toByteArray()
        val hint = if (override == ChmEncodingOverride.AUTO) archive.hintEncoding else override.charsetName
        return ChmEncoding.decodeEntryName(bytes, hint, ChmEncodingOverride.AUTO).text
    }

    private fun canonicalKey(name: String): String {
        val replaced = "/" + name.replace('\\', '/').trimStart('/')
        return try {
            URI(null, null, replaced, null).normalize().path.lowercase(Locale.ROOT)
        } catch (_: Throwable) {
            replaced.lowercase(Locale.ROOT)
        }
    }

    override fun close() {
        archive.close()
    }

    companion object {
        /**
         * 閱讀順序：先依目錄出現順序排出目錄指到的頁面（同一頁只取第一次），
         * 再把目錄沒列到的頁面依原本封存檔順序接在後面，確保每一頁都還在清單裡。
         */
        internal fun readingOrder(toc: List<TocNode>, archivePages: List<String>): List<String> {
            if (toc.isEmpty()) return archivePages
            val available = archivePages.toHashSet()
            val ordered = LinkedHashSet<String>(archivePages.size * 2)
            for (node in toc) {
                val path = node.targetPath
                if (path.isNotEmpty() && path in available) ordered.add(path)
            }
            for (page in archivePages) ordered.add(page)
            return ordered.toList()
        }
    }
}
