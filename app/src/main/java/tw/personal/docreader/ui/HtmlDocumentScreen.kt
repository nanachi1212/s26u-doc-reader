package tw.personal.docreader.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import tw.personal.docreader.domain.ChmEncodingOverride
import tw.personal.docreader.domain.ReaderPreferences
import tw.personal.docreader.domain.ReadingTheme
import tw.personal.docreader.domain.SearchHit
import tw.personal.docreader.domain.TocTree
import tw.personal.docreader.ui.components.ReaderSettingsSheet
import tw.personal.docreader.ui.components.SearchResultsSheet
import tw.personal.docreader.ui.components.TocSheet
import java.io.ByteArrayInputStream

private const val LOCAL_HOST = "book.local"
private const val LOCAL_ORIGIN = "https://$LOCAL_HOST"

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HtmlDocumentScreen(
    readerState: ActiveReader.HtmlReader,
    preferences: ReaderPreferences,
    searchState: SearchUiState,
    onBackToShelf: () -> Unit,
    onNavigatePage: (String, String) -> Unit,
    onNavigateBackHistory: () -> Unit,
    onStepChapter: (Int) -> Unit,
    onFontScaleChange: (Int) -> Unit,
    onLineHeightChange: (Float) -> Unit,
    onThemeChange: (ReadingTheme) -> Unit,
    onEncodingChange: (ChmEncodingOverride) -> Unit,
    onRunSearch: (String) -> Unit,
    onCancelSearch: () -> Unit,
    onSelectSearchHit: (Int, SearchHit) -> Unit,
    onClearSearchHighlights: () -> Unit,
) {
    val context = LocalContext.current
    var showTocSheet by remember { mutableStateOf(false) }
    var showSearchSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    val latestState by rememberUpdatedState(readerState)
    val latestPrefs by rememberUpdatedState(preferences)
    val latestSearch by rememberUpdatedState(searchState)

    val webView = remember {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.useWideViewPort = false
            settings.loadWithOverviewMode = true
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    val uri = request?.url ?: return blockedResponse()
                    if (uri.host != LOCAL_HOST) {
                        return blockedResponse()
                    }
                    val reqPath = Uri.decode(uri.encodedPath ?: "/")
                    val state = latestState
                    val matchedPage = state.book.pages.firstOrNull {
                        it.equals(reqPath, ignoreCase = true)
                    } ?: state.book.resolveLink(reqPath, state.currentPage).first?.takeIf { resolved ->
                        resolved in state.book.pages
                    }
                    if (matchedPage != null) {
                        val html = state.book.renderPageHtml(
                            pagePath = matchedPage,
                            prefs = latestPrefs,
                            highlightQuery = latestSearch.activeHighlightQuery,
                        )
                        return WebResourceResponse(
                            "text/html",
                            "utf-8",
                            ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)),
                        )
                    }

                    val resource = state.book.readResource(reqPath)
                    if (resource != null) {
                        return WebResourceResponse(
                            resource.second,
                            null,
                            ByteArrayInputStream(resource.first),
                        )
                    }
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        404,
                        "Not Found",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0)),
                    )
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val uri = request?.url ?: return true
                    if (uri.host == LOCAL_HOST) {
                        val rawHref = (uri.encodedPath ?: "/") + (uri.encodedFragment?.let { "#$it" } ?: "")
                        val (target, frag) = latestState.book.resolveLink(rawHref, latestState.currentPage)
                        if (target != null) {
                            onNavigatePage(target, frag)
                        }
                    }
                    return true
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }

    LaunchedEffect(
        readerState.currentPage,
        readerState.currentFragment,
        readerState.renderVersion,
        searchState.activeHighlightQuery,
    ) {
        val encodedSegments = readerState.currentPage
            .split('/')
            .joinToString("/") { Uri.encode(it) }
        val fragPart = if (readerState.currentFragment.isNotEmpty()) {
            "#${Uri.encode(readerState.currentFragment)}"
        } else {
            ""
        }
        webView.loadUrl("$LOCAL_ORIGIN$encodedSegments$fragPart")
    }

    val pageIdx = readerState.book.pages.indexOf(readerState.currentPage).coerceAtLeast(0)
    val totalPages = readerState.book.pages.size

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBackToShelf) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回書架")
                    }
                },
                title = {
                    Text(
                        text = readerState.book.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    IconButton(onClick = { showSearchSheet = true }) {
                        Icon(Icons.Default.Search, contentDescription = "全文搜尋")
                    }
                    IconButton(onClick = { showTocSheet = true }) {
                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = "目錄")
                    }
                    IconButton(onClick = { showSettingsSheet = true }) {
                        Icon(Icons.Default.TextFields, contentDescription = "排版與編碼")
                    }
                },
            )
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (searchState.activeHighlightQuery != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "高亮：${searchState.activeHighlightQuery}",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = { webView.evaluateJavascript("window.__s26uStepHit && window.__s26uStepHit(-1)", null) }) {
                                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "上一個匹配")
                            }
                            IconButton(onClick = { webView.evaluateJavascript("window.__s26uStepHit && window.__s26uStepHit(1)", null) }) {
                                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "下一個匹配")
                            }
                            TextButton(onClick = { showSearchSheet = true }) {
                                Text("結果")
                            }
                            IconButton(onClick = onClearSearchHighlights) {
                                Icon(Icons.Default.Close, contentDescription = "結束搜尋")
                            }
                        }
                    }
                }

                Surface(tonalElevation = 4.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { onStepChapter(-1) },
                                enabled = pageIdx > 0,
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上一章")
                            }
                            if (readerState.history.isNotEmpty()) {
                                TextButton(onClick = onNavigateBackHistory) {
                                    Text("返回上頁")
                                }
                            }
                        }

                        Text(
                            text = "第 ${pageIdx + 1} / $totalPages 節",
                            style = MaterialTheme.typography.labelMedium,
                        )

                        IconButton(
                            onClick = { onStepChapter(1) },
                            enabled = pageIdx < totalPages - 1,
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "下一章")
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        AndroidView(
            factory = { webView },
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }

    if (showTocSheet) {
        TocSheet(
            title = readerState.book.title,
            nodes = readerState.book.toc,
            onSelectNode = { node ->
                if (node.targetPath.isNotBlank()) {
                    onNavigatePage(node.targetPath, node.fragment)
                }
            },
            onDismiss = { showTocSheet = false },
            currentIndex = TocTree.currentIndex(
                nodes = readerState.book.toc,
                currentPage = readerState.currentPage,
                currentFragment = readerState.currentFragment,
            ),
        )
    }

    if (showSearchSheet) {
        SearchResultsSheet(
            searchState = searchState,
            onRunSearch = onRunSearch,
            onCancelSearch = onCancelSearch,
            onSelectHit = onSelectSearchHit,
            onDismiss = { showSearchSheet = false },
        )
    }

    if (showSettingsSheet) {
        ReaderSettingsSheet(
            preferences = preferences,
            supportsEncodingOverride = readerState.book.supportsEncodingOverride,
            currentEncoding = readerState.book.currentEncodingOverride,
            onFontScaleChange = onFontScaleChange,
            onLineHeightChange = onLineHeightChange,
            onThemeChange = onThemeChange,
            onEncodingChange = onEncodingChange,
            onDismiss = { showSettingsSheet = false },
        )
    }
}

private fun blockedResponse(): WebResourceResponse {
    return WebResourceResponse(
        "text/plain",
        "utf-8",
        403,
        "Forbidden",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )
}
