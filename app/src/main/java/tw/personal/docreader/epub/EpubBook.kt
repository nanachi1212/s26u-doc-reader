package tw.personal.docreader.epub

import org.w3c.dom.Element
import org.w3c.dom.Node
import tw.personal.docreader.domain.ChineseNormalizer
import tw.personal.docreader.domain.ChmEncodingOverride
import tw.personal.docreader.domain.DocumentType
import tw.personal.docreader.domain.HtmlReadableBook
import tw.personal.docreader.domain.HtmlRenderTemplate
import tw.personal.docreader.domain.ReaderPreferences
import tw.personal.docreader.domain.SearchHit
import tw.personal.docreader.domain.TocNode
import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

private data class ManifestItem(
    val id: String,
    val fullPath: String,
    val mediaType: String,
    val properties: String,
)

private data class EpubPageText(
    val title: String,
    val plainText: String,
    val normalizedText: String,
)

/**
 * Pure-Kotlin EPUB 2 / EPUB 3 reader implementing [HtmlReadableBook].
 */
class EpubBook(file: File) : HtmlReadableBook {
    private val zip = ZipFile(file, Charsets.UTF_8)
    private val zipEntriesByLowerPath = HashMap<String, ZipEntry>()
    private val manifestById = HashMap<String, ManifestItem>()
    private val manifestByPath = HashMap<String, ManifestItem>()
    private val pageCache = HashMap<String, EpubPageText>()

    override val type: DocumentType = DocumentType.EPUB
    override val supportsEncodingOverride: Boolean = false
    override val currentEncodingOverride: ChmEncodingOverride = ChmEncodingOverride.AUTO

    override val title: String
    override val pages: List<String>
    override val toc: List<TocNode>
    override val defaultPage: String

    init {
        val entriesEnum = zip.entries()
        while (entriesEnum.hasMoreElements()) {
            val e = entriesEnum.nextElement()
            if (!e.isDirectory) {
                zipEntriesByLowerPath[canonicalPath(e.name)] = e
            }
        }

        val opfPath = locateOpfPath()
        val opfDir = opfPath.substringBeforeLast('/', "")

        val opfDoc = readXml(opfPath)
        val root = opfDoc.documentElement

        val rawTitle = firstElementText(root, "title")
        title = rawTitle?.takeIf { it.isNotBlank() } ?: file.nameWithoutExtension

        val manifestEl = firstChildByLocalName(root, "manifest")
        if (manifestEl != null) {
            val items = elementsByLocalName(manifestEl, "item")
            for (itemEl in items) {
                val id = itemEl.getAttribute("id")
                val href = decodeUriPath(itemEl.getAttribute("href"))
                val mediaType = itemEl.getAttribute("media-type")
                val properties = itemEl.getAttribute("properties")
                if (id.isNotBlank() && href.isNotBlank()) {
                    val resolved = resolveZipPath(opfDir, href)
                    val item = ManifestItem(id = id, fullPath = resolved, mediaType = mediaType, properties = properties)
                    manifestById[id] = item
                    manifestByPath[resolved] = item
                }
            }
        }

        val spineEl = firstChildByLocalName(root, "spine")
        val ncxId = spineEl?.getAttribute("toc").orEmpty()
        val spinePages = mutableListOf<String>()
        if (spineEl != null) {
            for (ref in elementsByLocalName(spineEl, "itemref")) {
                val idref = ref.getAttribute("idref")
                val item = manifestById[idref] ?: continue
                if (zipEntriesByLowerPath.containsKey(item.fullPath)) {
                    spinePages.add("/${item.fullPath}")
                }
            }
        }
        pages = spinePages.ifEmpty {
            manifestByPath.values
                .filter { it.mediaType.contains("html", ignoreCase = true) }
                .map { "/${it.fullPath}" }
        }
        if (pages.isEmpty()) {
            zip.close()
            throw IllegalStateException("此 EPUB 沒有可閱讀的章節頁面。")
        }

        defaultPage = pages.first()
        toc = parseToc(ncxId)
    }

    override fun rebuildWithEncoding(override: ChmEncodingOverride) {
        // EPUB documents are UTF-8 / UTF-16 XML by specification.
    }

    override fun renderPageHtml(
        pagePath: String,
        prefs: ReaderPreferences,
        highlightQuery: String?,
    ): String {
        val raw = readEntryText(pagePath)
        return HtmlRenderTemplate.wrapHtml(
            rawBodyOrFullHtml = raw,
            prefs = prefs,
            highlightQuery = highlightQuery,
        )
    }

    override fun readResource(path: String): Pair<ByteArray, String>? {
        val norm = canonicalPath(path)
        val entry = zipEntriesByLowerPath[norm] ?: return null
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        val mime = manifestByPath[norm]?.mediaType?.takeIf { it.isNotBlank() }
            ?: HtmlRenderTemplate.guessMimeType(norm)
        return bytes to mime
    }

    override fun resolveLink(href: String, currentPage: String): Pair<String?, String> {
        val cleaned = href.trim().replace('\\', '/')
        val hashIdx = cleaned.indexOf('#')
        val pathRaw = if (hashIdx >= 0) cleaned.substring(0, hashIdx) else cleaned
        val fragment = if (hashIdx >= 0) decodeUriPath(cleaned.substring(hashIdx + 1)) else ""

        val colonIdx = pathRaw.indexOf(':')
        if (colonIdx > 0 && !pathRaw.startsWith('/')) {
            val scheme = pathRaw.substring(0, colonIdx).lowercase(Locale.ROOT)
            if (scheme in setOf("http", "https", "mailto", "javascript", "data", "tel")) {
                return null to fragment
            }
        }

        val decoded = decodeUriPath(pathRaw)
        if (decoded.isEmpty()) {
            return currentPage to fragment
        }

        val baseDir = currentPage.trimStart('/').substringBeforeLast('/', "")
        val resolved = if (decoded.startsWith('/')) {
            canonicalPath(decoded)
        } else {
            resolveZipPath(baseDir, decoded)
        }
        return if (zipEntriesByLowerPath.containsKey(resolved)) {
            "/$resolved" to fragment
        } else {
            null to fragment
        }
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
        val total = pages.size
        for ((idx, pagePath) in pages.withIndex()) {
            if (isCancelled() || hits.size >= maxResults) break
            if (idx % 10 == 0) onProgress(idx, total)

            val parsed = getOrParsePage(pagePath)
            val firstIdx = parsed.normalizedText.indexOf(needle)
            if (firstIdx >= 0) {
                var count = 0
                var pos = firstIdx
                while (pos >= 0) {
                    count++
                    pos = parsed.normalizedText.indexOf(needle, pos + needle.length)
                }
                val snippet = ChineseNormalizer.extractSnippet(
                    originalText = parsed.plainText,
                    matchStart = firstIdx,
                    matchLength = needle.length,
                )
                hits.add(
                    SearchHit(
                        title = parsed.title,
                        targetPath = pagePath,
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
        try {
            zip.close()
        } catch (_: Throwable) {
        }
    }

    private fun getOrParsePage(pagePath: String): EpubPageText {
        pageCache[pagePath]?.let { return it }
        val html = readEntryText(pagePath)
        val fallback = toc.firstOrNull { it.targetPath == pagePath }?.title
            ?: pagePath.substringAfterLast('/')
        val (t, plain, norm) = HtmlRenderTemplate.extractTitleAndText(html, fallback)
        val parsed = EpubPageText(t, plain, norm)
        pageCache[pagePath] = parsed
        return parsed
    }

    private fun readEntryText(pagePath: String): String {
        val norm = canonicalPath(pagePath)
        val entry = zipEntriesByLowerPath[norm]
            ?: throw IllegalArgumentException("找不到 EPUB 章節：$pagePath")
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        return String(bytes, Charsets.UTF_8)
    }

    private fun locateOpfPath(): String {
        val containerDoc = readXml("META-INF/container.xml")
        val rootFiles = elementsByLocalName(containerDoc.documentElement, "rootfile")
        val path = rootFiles.firstOrNull()?.getAttribute("full-path")?.trim().orEmpty()
        if (path.isNotBlank()) return canonicalPath(path)
        return zipEntriesByLowerPath.keys.firstOrNull { it.endsWith(".opf") }
            ?: throw IllegalStateException("此 EPUB 缺少 OPF 封裝檔。")
    }

    private fun parseToc(ncxId: String): List<TocNode> {
        val navItem = manifestByPath.values.firstOrNull { item ->
            item.properties.split(' ').any { it == "nav" }
        }
        if (navItem != null && zipEntriesByLowerPath.containsKey(navItem.fullPath)) {
            val navNodes = parseNavHtml(navItem.fullPath)
            if (navNodes.isNotEmpty()) return navNodes
        }

        val ncxItem = manifestById[ncxId]
            ?: manifestByPath.values.firstOrNull {
                it.mediaType.equals("application/x-dtbncx+xml", ignoreCase = true) ||
                    it.fullPath.endsWith(".ncx")
            }
        if (ncxItem != null && zipEntriesByLowerPath.containsKey(ncxItem.fullPath)) {
            val ncxNodes = parseNcx(ncxItem.fullPath)
            if (ncxNodes.isNotEmpty()) return ncxNodes
        }

        return pages.mapIndexed { idx, p ->
            TocNode(title = "第 ${idx + 1} 章", targetPath = p, depth = 0)
        }
    }

    private fun parseNavHtml(navPath: String): List<TocNode> {
        val html = readEntryText("/$navPath")
        val navBlock = Regex("<nav\\b[^>]*>.*?</nav>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(html)
            .firstOrNull { it.value.contains("toc", ignoreCase = true) }
            ?.value ?: html

        val nodes = mutableListOf<TocNode>()
        var depth = -1
        val tokenRegex = Regex("<(/?)(ol|ul)\\b[^>]*>|<a\\b([^>]*)>(.*?)</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (m in tokenRegex.findAll(navBlock)) {
            val listTag = m.groupValues[2].lowercase(Locale.ROOT)
            if (listTag == "ol" || listTag == "ul") {
                val isClose = m.groupValues[1] == "/"
                depth = if (isClose) (depth - 1).coerceAtLeast(-1) else depth + 1
            } else {
                val attrs = m.groupValues[3]
                val hrefMatch = Regex("href\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(attrs)
                val href = hrefMatch?.groupValues?.getOrNull(1).orEmpty()
                val label = HtmlRenderTemplate.decodeHtmlEntities(
                    m.groupValues[4].replace(Regex("<[^>]+>"), ""),
                ).trim()
                if (label.isNotEmpty() && href.isNotEmpty()) {
                    val (resolved, fragment) = resolveLink(href, "/$navPath")
                    if (resolved != null) {
                        nodes.add(
                            TocNode(
                                title = label,
                                targetPath = resolved,
                                fragment = fragment,
                                depth = depth.coerceAtLeast(0),
                            ),
                        )
                    }
                }
            }
        }
        return nodes
    }

    private fun parseNcx(ncxPath: String): List<TocNode> {
        return try {
            val doc = readXml(ncxPath)
            val navMap = firstChildByLocalName(doc.documentElement, "navMap") ?: return emptyList()
            val out = mutableListOf<TocNode>()
            fun walk(parent: Element, depth: Int) {
                val children = parent.childNodes
                for (i in 0 until children.length) {
                    val node = children.item(i)
                    if (node.nodeType == Node.ELEMENT_NODE && localNameOf(node) == "navPoint") {
                        val el = node as Element
                        val labelEl = firstChildByLocalName(el, "navLabel")
                        val label = labelEl?.let { firstElementText(it, "text") }?.trim().orEmpty()
                        val contentEl = firstChildByLocalName(el, "content")
                        val src = contentEl?.getAttribute("src").orEmpty()
                        if (label.isNotEmpty() && src.isNotEmpty()) {
                            val (resolved, fragment) = resolveLink(src, "/$ncxPath")
                            if (resolved != null) {
                                out.add(
                                    TocNode(
                                        title = label,
                                        targetPath = resolved,
                                        fragment = fragment,
                                        depth = depth,
                                    ),
                                )
                            }
                        }
                        walk(el, depth + 1)
                    }
                }
            }
            walk(navMap, 0)
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun readXml(path: String): org.w3c.dom.Document {
        val entry = zipEntriesByLowerPath[canonicalPath(path)]
            ?: throw IllegalStateException("找不到 XML 檔：$path")
        return zip.getInputStream(entry).use { parseSafeXml(it) }
    }

    private fun parseSafeXml(stream: InputStream): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            trySetFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            trySetFeature("http://xml.org/sax/features/external-general-entities", false)
            trySetFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        return factory.newDocumentBuilder().parse(stream)
    }

    private fun DocumentBuilderFactory.trySetFeature(name: String, value: Boolean) {
        try {
            setFeature(name, value)
        } catch (_: Throwable) {
        }
    }

    private fun firstChildByLocalName(parent: Element, name: String): Element? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType == Node.ELEMENT_NODE && localNameOf(child) == name) {
                return child as Element
            }
        }
        return null
    }

    private fun elementsByLocalName(parent: Element, name: String): List<Element> {
        val list = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType == Node.ELEMENT_NODE && localNameOf(child) == name) {
                list.add(child as Element)
            }
        }
        return list
    }

    private fun firstElementText(parent: Element, localName: String): String? {
        val byTag = parent.getElementsByTagNameNS("*", localName)
        if (byTag.length > 0) {
            return byTag.item(0)?.textContent
        }
        val plain = parent.getElementsByTagName(localName)
        return if (plain.length > 0) plain.item(0)?.textContent else null
    }

    private fun localNameOf(node: Node): String {
        return node.localName ?: node.nodeName.substringAfter(':')
    }

    private fun resolveZipPath(baseDir: String, relative: String): String {
        val combined = if (baseDir.isEmpty()) relative else "$baseDir/$relative"
        return canonicalPath(combined)
    }

    private fun canonicalPath(path: String): String {
        val replaced = "/" + path.replace('\\', '/').trimStart('/')
        return try {
            URI(null, null, replaced, null).normalize().path.trimStart('/').lowercase(Locale.ROOT)
        } catch (_: Throwable) {
            replaced.trimStart('/').lowercase(Locale.ROOT)
        }
    }

    private fun decodeUriPath(raw: String): String {
        if (!raw.contains('%')) return raw
        return try {
            URLDecoder.decode(raw, "UTF-8")
        } catch (_: Throwable) {
            raw
        }
    }
}
