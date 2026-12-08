package tw.personal.docreader.ui

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import tw.personal.docreader.domain.ReaderPreferences
import tw.personal.docreader.domain.SearchHit
import tw.personal.docreader.pdf.PdfSession
import tw.personal.docreader.ui.components.SearchResultsSheet
import tw.personal.docreader.ui.components.TocSheet
import kotlin.math.roundToInt

private val NIGHT_INVERT_MATRIX = ColorMatrix(
    floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    ),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfReaderScreen(
    readerState: ActiveReader.PdfReader,
    preferences: ReaderPreferences,
    searchState: SearchUiState,
    onBackToShelf: () -> Unit,
    onPageChanged: (Int) -> Unit,
    onToggleNightInvert: () -> Unit,
    onRunSearch: (String) -> Unit,
    onCancelSearch: () -> Unit,
    onSelectSearchHit: (Int, SearchHit) -> Unit,
    onStepSearchHit: (Int) -> Int?,
    onClearSearchHighlights: () -> Unit,
) {
    val session = readerState.session
    val totalPages = session.pageCount.coerceAtLeast(1)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = readerState.currentPage)
    val coroutineScope = rememberCoroutineScope()

    var showSearchSheet by remember { mutableStateOf(false) }
    var showTocSheet by remember { mutableStateOf(false) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var sliderPage by remember(readerState.currentPage) { mutableFloatStateOf(readerState.currentPage.toFloat()) }

    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { idx ->
                onPageChanged(idx)
            }
    }

    LaunchedEffect(readerState.currentPage) {
        if (kotlin.math.abs(listState.firstVisibleItemIndex - readerState.currentPage) > 1) {
            listState.scrollToItem(readerState.currentPage)
        }
    }

    val nightFilter = remember(preferences.pdfNightInvert) {
        if (preferences.pdfNightInvert) ColorFilter.colorMatrix(NIGHT_INVERT_MATRIX) else null
    }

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
                        text = readerState.record.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    IconButton(onClick = {
                        zoomScale = when {
                            zoomScale < 1.3f -> 1.6f
                            zoomScale < 2.0f -> 2.3f
                            else -> 1f
                        }
                    }) {
                        Icon(Icons.Default.ZoomIn, contentDescription = "縮放倍率")
                    }
                    IconButton(onClick = { showSearchSheet = true }) {
                        Icon(Icons.Default.Search, contentDescription = "全文搜尋")
                    }
                    if (readerState.outline.isNotEmpty()) {
                        IconButton(onClick = { showTocSheet = true }) {
                            Icon(Icons.AutoMirrored.Filled.List, contentDescription = "目錄")
                        }
                    }
                    IconButton(onClick = onToggleNightInvert) {
                        Icon(
                            imageVector = Icons.Default.DarkMode,
                            contentDescription = "夜間反色",
                            tint = if (preferences.pdfNightInvert) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    }
                },
            )
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (searchState.activeHighlightQuery != null && searchState.hits.isNotEmpty()) {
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
                                text = "搜尋「${searchState.activeHighlightQuery}」(${searchState.activeHitIndex + 1}/${searchState.hits.size} 頁)",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = {
                                val target = onStepSearchHit(-1)
                                if (target != null) {
                                    coroutineScope.launch { listState.scrollToItem(target) }
                                }
                            }) {
                                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "上一頁結果")
                            }
                            IconButton(onClick = {
                                val target = onStepSearchHit(1)
                                if (target != null) {
                                    coroutineScope.launch { listState.scrollToItem(target) }
                                }
                            }) {
                                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "下一頁結果")
                            }
                            TextButton(onClick = { showSearchSheet = true }) {
                                Text("清單")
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
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "${readerState.currentPage + 1} / $totalPages",
                            style = MaterialTheme.typography.labelMedium,
                        )
                        if (totalPages > 1) {
                            Slider(
                                value = sliderPage,
                                onValueChange = { sliderPage = it },
                                onValueChangeFinished = {
                                    val target = sliderPage.roundToInt().coerceIn(0, totalPages - 1)
                                    onPageChanged(target)
                                    coroutineScope.launch { listState.scrollToItem(target) }
                                },
                                valueRange = 0f..(totalPages - 1).toFloat(),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(if (preferences.pdfNightInvert) Color(0xFF121212) else Color(0xFFE9ECEF)),
        ) {
            val baseWidthDp = maxWidth
            val targetPageWidthPx = with(LocalDensity.current) {
                (baseWidthDp * zoomScale).toPx().roundToInt().coerceIn(720, 2200)
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalScroll(rememberScrollState(), enabled = zoomScale > 1.05f),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.width(baseWidthDp * zoomScale),
                    contentPadding = PaddingValues(vertical = 8.dp, horizontal = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(
                        count = session.pageCount,
                        key = { it },
                    ) { pageIdx ->
                        PdfPageCard(
                            session = session,
                            pageIndex = pageIdx,
                            targetWidthPx = targetPageWidthPx,
                            highlightQuery = searchState.activeHighlightQuery,
                            colorFilter = nightFilter,
                            onDoubleTap = {
                                zoomScale = if (zoomScale > 1.1f) 1f else 2.2f
                            },
                        )
                    }
                }
            }
        }
    }

    if (showSearchSheet) {
        SearchResultsSheet(
            searchState = searchState,
            onRunSearch = onRunSearch,
            onCancelSearch = onCancelSearch,
            onSelectHit = { idx, hit ->
                onSelectSearchHit(idx, hit)
                if (hit.pageIndex >= 0) {
                    coroutineScope.launch { listState.scrollToItem(hit.pageIndex) }
                }
            },
            onDismiss = { showSearchSheet = false },
        )
    }

    if (showTocSheet) {
        TocSheet(
            title = readerState.record.title,
            nodes = readerState.outline,
            onSelectNode = { node ->
                if (node.pageIndex >= 0) {
                    onPageChanged(node.pageIndex)
                    coroutineScope.launch { listState.scrollToItem(node.pageIndex) }
                }
            },
            onDismiss = { showTocSheet = false },
        )
    }
}

@Composable
private fun PdfPageCard(
    session: PdfSession,
    pageIndex: Int,
    targetWidthPx: Int,
    highlightQuery: String?,
    colorFilter: ColorFilter?,
    onDoubleTap: () -> Unit,
) {
    var aspectRatio by remember(pageIndex) { mutableFloatStateOf(0.707f) }
    var bitmap by remember(pageIndex, targetWidthPx) { mutableStateOf<Bitmap?>(null) }
    var matchRects by remember(pageIndex, highlightQuery) { mutableStateOf<List<RectF>>(emptyList()) }

    LaunchedEffect(pageIndex, targetWidthPx) {
        val size = session.getPageAspectSize(pageIndex)
        aspectRatio = size.width.toFloat() / size.height.toFloat().coerceAtLeast(1f)
        bitmap = session.renderPage(pageIndex, targetWidthPx)
    }

    LaunchedEffect(pageIndex, highlightQuery) {
        val q = highlightQuery.orEmpty()
        matchRects = if (q.isNotBlank()) {
            session.findPageMatchBounds(pageIndex, q)
        } else {
            emptyList()
        }
    }

    Surface(
        shape = RoundedCornerShape(4.dp),
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspectRatio)
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { onDoubleTap() })
            },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val currentBmp = bitmap
            if (currentBmp != null && !currentBmp.isRecycled) {
                Image(
                    bitmap = currentBmp.asImageBitmap(),
                    contentDescription = "PDF 第 ${pageIndex + 1} 頁",
                    contentScale = ContentScale.FillBounds,
                    colorFilter = colorFilter,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            if (matchRects.isNotEmpty()) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    for (r in matchRects) {
                        drawRect(
                            color = Color(0x66FFC107),
                            topLeft = Offset(r.left * size.width, r.top * size.height),
                            size = Size(
                                width = (r.right - r.left) * size.width,
                                height = (r.bottom - r.top) * size.height,
                            ),
                        )
                    }
                }
            }
        }
    }
}
