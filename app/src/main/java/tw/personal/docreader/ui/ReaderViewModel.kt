package tw.personal.docreader.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.personal.docreader.chm.ChmBook
import tw.personal.docreader.data.BookImportAndStore
import tw.personal.docreader.domain.BookRecord
import tw.personal.docreader.domain.ChmEncodingOverride
import tw.personal.docreader.domain.DocumentType
import tw.personal.docreader.domain.HtmlReadableBook
import tw.personal.docreader.domain.ReaderPreferences
import tw.personal.docreader.domain.ReadingTheme
import tw.personal.docreader.domain.SearchHit
import tw.personal.docreader.domain.TocNode
import tw.personal.docreader.epub.EpubBook
import tw.personal.docreader.pdf.PdfPageText
import tw.personal.docreader.pdf.PdfSearchAndOutline
import tw.personal.docreader.pdf.PdfSession
import tw.personal.docreader.text.MarkdownBook
import tw.personal.docreader.text.TxtBook
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

sealed interface ActiveReader {
    data object Bookshelf : ActiveReader
    data class Loading(val title: String) : ActiveReader
    data class HtmlReader(
        val record: BookRecord,
        val book: HtmlReadableBook,
        val currentPage: String,
        val currentFragment: String = "",
        val renderVersion: Int = 0,
        val history: List<String> = emptyList(),
    ) : ActiveReader

    data class PdfReader(
        val record: BookRecord,
        val session: PdfSession,
        val currentPage: Int,
        val outline: List<TocNode> = emptyList(),
    ) : ActiveReader
}

data class SearchUiState(
    val query: String = "",
    val isSearching: Boolean = false,
    val progressCurrent: Int = 0,
    val progressTotal: Int = 0,
    val hits: List<SearchHit> = emptyList(),
    val activeHighlightQuery: String? = null,
    val activeHitIndex: Int = 0,
)

data class ReaderUiState(
    val books: List<BookRecord> = emptyList(),
    val shelfFilterType: DocumentType? = null,
    val shelfSearchQuery: String = "",
    val preferences: ReaderPreferences = ReaderPreferences(),
    val activeReader: ActiveReader = ActiveReader.Bookshelf,
    val searchState: SearchUiState = SearchUiState(),
    val snackbarMessage: String? = null,
)

class ReaderViewModel(application: Application) : AndroidViewModel(application) {
    private val store = BookImportAndStore(application)

    private val _uiState = MutableStateFlow(
        ReaderUiState(
            books = store.loadBooks(),
            preferences = store.loadPreferences(),
        ),
    )
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null
    private val searchCancelled = AtomicBoolean(false)
    private var cachedPdfTextPath: String? = null
    private var cachedPdfTexts: List<PdfPageText>? = null

    fun setShelfFilter(type: DocumentType?) {
        _uiState.update { it.copy(shelfFilterType = type) }
    }

    fun setShelfSearchQuery(query: String) {
        _uiState.update { it.copy(shelfSearchQuery = query) }
    }

    fun importAndOpenUri(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(activeReader = ActiveReader.Loading("正在匯入檔案…")) }
            val result = withContext(Dispatchers.IO) {
                store.importFromUri(uri)
            }
            result.onSuccess { record ->
                _uiState.update { it.copy(books = store.loadBooks()) }
                openBook(record)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        activeReader = ActiveReader.Bookshelf,
                        snackbarMessage = err.message ?: "匯入檔案失敗",
                    )
                }
            }
        }
    }

    fun openBook(record: BookRecord) {
        closeActiveResources()
        searchJob?.cancel()
        _uiState.update {
            it.copy(
                activeReader = ActiveReader.Loading("正在開啟《${record.title}》…"),
                searchState = SearchUiState(),
            )
        }

        viewModelScope.launch {
            try {
                val file = File(record.localPath)
                if (!file.exists()) {
                    throw IllegalStateException("找不到書籍檔案，可能已被移除。")
                }

                if (record.type == DocumentType.PDF) {
                    val session = withContext(Dispatchers.IO) { PdfSession(file) }
                    val safePage = record.lastPdfPage.coerceIn(0, (session.pageCount - 1).coerceAtLeast(0))
                    val updated = record.copy(lastOpenedMillis = System.currentTimeMillis())
                    val books = store.upsertBook(updated)
                    _uiState.update {
                        it.copy(
                            books = books,
                            activeReader = ActiveReader.PdfReader(
                                record = updated,
                                session = session,
                                currentPage = safePage,
                            ),
                        )
                    }
                    // Load PDF bookmark outline asynchronously in background.
                    launch {
                        val outline = PdfSearchAndOutline.extractOutline(file)
                        _uiState.update { state ->
                            val cur = state.activeReader
                            if (cur is ActiveReader.PdfReader && cur.record.id == updated.id) {
                                state.copy(activeReader = cur.copy(outline = outline))
                            } else {
                                state
                            }
                        }
                    }
                } else {
                    val book = withContext(Dispatchers.IO) {
                        openHtmlBook(file, record.type, record.chmEncodingOverride)
                    }
                    val initialPage = record.lastChmPath.takeIf { it in book.pages } ?: book.defaultPage
                    val resolvedTitle = book.title.takeIf { it.isNotBlank() } ?: record.title
                    val updated = record.copy(
                        title = resolvedTitle,
                        lastOpenedMillis = System.currentTimeMillis(),
                        lastChmPath = initialPage,
                    )
                    val books = store.upsertBook(updated)
                    _uiState.update {
                        it.copy(
                            books = books,
                            activeReader = ActiveReader.HtmlReader(
                                record = updated,
                                book = book,
                                currentPage = initialPage,
                            ),
                        )
                    }
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        activeReader = ActiveReader.Bookshelf,
                        snackbarMessage = "無法開啟檔案：${t.message ?: t.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun returnToBookshelf() {
        searchJob?.cancel()
        closeActiveResources()
        _uiState.update {
            it.copy(
                activeReader = ActiveReader.Bookshelf,
                searchState = SearchUiState(),
                books = store.loadBooks(),
            )
        }
    }

    fun removeBookFromShelf(bookId: String) {
        val updated = store.removeBook(bookId)
        _uiState.update { it.copy(books = updated, snackbarMessage = "已從書架移除") }
    }

    fun navigateHtmlPage(pagePath: String, fragment: String = "", pushHistory: Boolean = true) {
        val cur = _uiState.value.activeReader as? ActiveReader.HtmlReader ?: return
        if (pagePath !in cur.book.pages) return

        val nextHistory = if (pushHistory && cur.currentPage != pagePath) {
            (cur.history + cur.currentPage).takeLast(50)
        } else {
            cur.history
        }
        val updatedRecord = cur.record.copy(
            lastChmPath = pagePath,
            lastOpenedMillis = System.currentTimeMillis(),
        )
        store.upsertBook(updatedRecord)
        _uiState.update {
            it.copy(
                activeReader = cur.copy(
                    record = updatedRecord,
                    currentPage = pagePath,
                    currentFragment = fragment,
                    renderVersion = cur.renderVersion + 1,
                    history = nextHistory,
                ),
            )
        }
    }

    fun navigateHtmlBack(): Boolean {
        val cur = _uiState.value.activeReader as? ActiveReader.HtmlReader ?: return false
        val previous = cur.history.lastOrNull() ?: return false
        val remaining = cur.history.dropLast(1)
        val updatedRecord = cur.record.copy(lastChmPath = previous)
        store.upsertBook(updatedRecord)
        _uiState.update {
            it.copy(
                activeReader = cur.copy(
                    record = updatedRecord,
                    currentPage = previous,
                    currentFragment = "",
                    renderVersion = cur.renderVersion + 1,
                    history = remaining,
                ),
            )
        }
        return true
    }

    fun stepHtmlChapter(delta: Int) {
        val cur = _uiState.value.activeReader as? ActiveReader.HtmlReader ?: return
        val pages = cur.book.pages
        val idx = pages.indexOf(cur.currentPage)
        val targetIdx = (idx + delta).coerceIn(0, pages.lastIndex)
        if (targetIdx != idx && targetIdx in pages.indices) {
            navigateHtmlPage(pages[targetIdx])
        }
    }

    fun changeEncodingOverride(override: ChmEncodingOverride) {
        val cur = _uiState.value.activeReader as? ActiveReader.HtmlReader ?: return
        if (!cur.book.supportsEncodingOverride) return

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                cur.book.rebuildWithEncoding(override)
            }
            val nextPage = cur.currentPage.takeIf { it in cur.book.pages } ?: cur.book.defaultPage
            val updatedRecord = cur.record.copy(
                title = cur.book.title.ifBlank { cur.record.title },
                chmEncodingOverride = override,
                lastChmPath = nextPage,
            )
            val books = store.upsertBook(updatedRecord)
            _uiState.update {
                it.copy(
                    books = books,
                    activeReader = cur.copy(
                        record = updatedRecord,
                        currentPage = nextPage,
                        currentFragment = "",
                        renderVersion = cur.renderVersion + 1,
                    ),
                )
            }
        }
    }

    fun updatePdfPage(pageIndex: Int) {
        val cur = _uiState.value.activeReader as? ActiveReader.PdfReader ?: return
        val safePage = pageIndex.coerceIn(0, (cur.session.pageCount - 1).coerceAtLeast(0))
        if (safePage == cur.currentPage) return

        val updatedRecord = cur.record.copy(
            lastPdfPage = safePage,
            lastOpenedMillis = System.currentTimeMillis(),
        )
        store.upsertBook(updatedRecord)
        _uiState.update {
            it.copy(
                activeReader = cur.copy(
                    record = updatedRecord,
                    currentPage = safePage,
                ),
            )
        }
    }

    fun updateFontScale(scalePercent: Int) {
        updatePreferences { it.copy(chmFontScalePercent = scalePercent.coerceIn(75, 200)) }
    }

    fun updateLineHeight(lineHeight: Float) {
        updatePreferences { it.copy(chmLineHeight = lineHeight.coerceIn(1.2f, 2.2f)) }
    }

    fun updateReadingTheme(theme: ReadingTheme) {
        updatePreferences { it.copy(theme = theme) }
    }

    fun togglePdfNightInvert() {
        updatePreferences { it.copy(pdfNightInvert = !it.pdfNightInvert) }
    }

    private fun updatePreferences(transform: (ReaderPreferences) -> ReaderPreferences) {
        val next = transform(_uiState.value.preferences)
        store.savePreferences(next)
        _uiState.update { state ->
            val updatedActive = when (val cur = state.activeReader) {
                is ActiveReader.HtmlReader -> cur.copy(renderVersion = cur.renderVersion + 1)
                else -> cur
            }
            state.copy(preferences = next, activeReader = updatedActive)
        }
    }

    fun runSearch(query: String) {
        val trimmed = query.trim()
        searchJob?.cancel()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(searchState = SearchUiState()) }
            return
        }

        val reader = _uiState.value.activeReader
        searchCancelled.set(false)
        _uiState.update {
            it.copy(
                searchState = SearchUiState(
                    query = trimmed,
                    isSearching = true,
                ),
            )
        }

        searchJob = viewModelScope.launch {
            when (reader) {
                is ActiveReader.HtmlReader -> {
                    val hits = withContext(Dispatchers.IO) {
                        reader.book.search(
                            query = trimmed,
                            isCancelled = { searchCancelled.get() },
                            onProgress = { cur, total ->
                                _uiState.update { s ->
                                    s.copy(
                                        searchState = s.searchState.copy(
                                            progressCurrent = cur,
                                            progressTotal = total,
                                        ),
                                    )
                                }
                            },
                        )
                    }
                    _uiState.update { s ->
                        s.copy(
                            searchState = s.searchState.copy(
                                isSearching = false,
                                hits = hits,
                                activeHighlightQuery = if (hits.isNotEmpty()) trimmed else null,
                                activeHitIndex = 0,
                            ),
                        )
                    }
                }
                is ActiveReader.PdfReader -> {
                    val path = reader.record.localPath
                    val pageTexts = if (cachedPdfTextPath == path && cachedPdfTexts != null) {
                        cachedPdfTexts!!
                    } else {
                        val extracted = PdfSearchAndOutline.extractAllPageTexts(
                            file = File(path),
                            isCancelled = { searchCancelled.get() },
                            onProgress = { cur, total ->
                                _uiState.update { s ->
                                    s.copy(
                                        searchState = s.searchState.copy(
                                            progressCurrent = cur,
                                            progressTotal = total,
                                        ),
                                    )
                                }
                            },
                        )
                        if (!searchCancelled.get()) {
                            cachedPdfTextPath = path
                            cachedPdfTexts = extracted
                        }
                        extracted
                    }
                    val hits = withContext(Dispatchers.Default) {
                        PdfSearchAndOutline.searchCachedPages(pageTexts, trimmed)
                    }
                    _uiState.update { s ->
                        s.copy(
                            searchState = s.searchState.copy(
                                isSearching = false,
                                hits = hits,
                                activeHighlightQuery = if (hits.isNotEmpty()) trimmed else null,
                                activeHitIndex = 0,
                            ),
                        )
                    }
                }
                else -> Unit
            }
        }
    }

    fun cancelSearch() {
        searchCancelled.set(true)
        searchJob?.cancel()
        _uiState.update { s -> s.copy(searchState = s.searchState.copy(isSearching = false)) }
    }

    fun clearSearchHighlights() {
        searchCancelled.set(true)
        searchJob?.cancel()
        _uiState.update { s ->
            val nextActive = when (val cur = s.activeReader) {
                is ActiveReader.HtmlReader -> cur.copy(renderVersion = cur.renderVersion + 1)
                else -> cur
            }
            s.copy(activeReader = nextActive, searchState = SearchUiState())
        }
    }

    fun selectSearchHit(index: Int, hit: SearchHit) {
        _uiState.update { s ->
            s.copy(
                searchState = s.searchState.copy(
                    activeHighlightQuery = hit.query,
                    activeHitIndex = index,
                ),
            )
        }
        when (_uiState.value.activeReader) {
            is ActiveReader.HtmlReader -> {
                val hashIdx = hit.targetPath.indexOf('#')
                val pagePath = if (hashIdx >= 0) hit.targetPath.substring(0, hashIdx) else hit.targetPath
                val fragment = if (hashIdx >= 0) hit.targetPath.substring(hashIdx + 1) else ""
                navigateHtmlPage(pagePath = pagePath, fragment = fragment, pushHistory = true)
            }
            is ActiveReader.PdfReader -> {
                if (hit.pageIndex >= 0) {
                    updatePdfPage(hit.pageIndex)
                }
            }
            else -> Unit
        }
    }

    fun stepPdfSearchHit(delta: Int): Int? {
        val search = _uiState.value.searchState
        if (search.hits.isEmpty()) return null
        val nextIdx = ((search.activeHitIndex + delta) % search.hits.size + search.hits.size) % search.hits.size
        val hit = search.hits[nextIdx]
        selectSearchHit(nextIdx, hit)
        return hit.pageIndex
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    override fun onCleared() {
        closeActiveResources()
        super.onCleared()
    }

    private fun closeActiveResources() {
        when (val cur = _uiState.value.activeReader) {
            is ActiveReader.HtmlReader -> cur.book.close()
            is ActiveReader.PdfReader -> cur.session.close()
            else -> Unit
        }
    }

    private fun openHtmlBook(
        file: File,
        type: DocumentType,
        override: ChmEncodingOverride,
    ): HtmlReadableBook {
        return when (type) {
            DocumentType.CHM -> ChmBook(file, override)
            DocumentType.EPUB -> EpubBook(file)
            DocumentType.TXT -> TxtBook(file, override)
            DocumentType.MARKDOWN -> MarkdownBook(file, override)
            DocumentType.PDF -> throw IllegalArgumentException("PDF 不使用 HTML 引擎")
        }
    }
}
