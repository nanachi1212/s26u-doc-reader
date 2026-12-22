package tw.personal.docreader.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import tw.personal.docreader.domain.ChmEncodingOverride
import tw.personal.docreader.domain.ReaderPreferences
import tw.personal.docreader.domain.ReadingTheme
import tw.personal.docreader.domain.SearchHit
import tw.personal.docreader.domain.TocNode
import tw.personal.docreader.domain.TocTree
import tw.personal.docreader.ui.SearchUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TocSheet(
    title: String,
    nodes: List<TocNode>,
    onSelectNode: (TocNode) -> Unit,
    onDismiss: () -> Unit,
    currentIndex: Int = -1,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val hasChildren = remember(nodes) { TocTree.hasChildren(nodes) }
    val anyParent = remember(hasChildren) { hasChildren.any { it } }
    val allParents = remember(hasChildren) { hasChildren.indices.filter { hasChildren[it] }.toSet() }
    var expanded by remember(nodes, currentIndex) { mutableStateOf(TocTree.initialExpanded(nodes, currentIndex)) }
    var query by remember { mutableStateOf("") }
    val filtering = query.isNotBlank()
    val rows = remember(nodes, expanded, query) {
        if (filtering) TocTree.filterIndices(nodes, query) else TocTree.visibleIndices(nodes, expanded)
    }
    val listState = rememberLazyListState()

    // 打開目錄時直接捲到目前章節，不用從頭找。
    LaunchedEffect(nodes, currentIndex) {
        val pos = rows.indexOf(currentIndex)
        if (pos > 0) listState.scrollToItem((pos - 2).coerceAtLeast(0))
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "目錄 · $title",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (anyParent && !filtering) {
                    val allOpen = expanded.containsAll(allParents)
                    TextButton(onClick = { expanded = if (allOpen) emptySet() else allParents }) {
                        Text(if (allOpen) "全部收合" else "全部展開")
                    }
                }
            }
            if (nodes.size > 8) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("搜尋章節標題（繁簡互通）") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "清除")
                            }
                        }
                    },
                )
            }
            HorizontalDivider()
            if (nodes.isEmpty()) {
                Text(
                    text = "此文件沒有內建章節目錄。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 20.dp),
                )
            } else if (rows.isEmpty()) {
                Text(
                    text = "沒有符合「${query.trim()}」的章節。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 20.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(460.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(rows, key = { it }) { index ->
                        val node = nodes[index]
                        val isCurrent = index == currentIndex
                        val indent = (node.depth * 16).coerceAtMost(80).dp
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectNode(node)
                                    onDismiss()
                                }
                                .padding(start = indent, top = 2.dp, bottom = 2.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasChildren[index] && !filtering) {
                                val isOpen = index in expanded
                                IconButton(
                                    onClick = { expanded = if (isOpen) expanded - index else expanded + index },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isOpen) {
                                            Icons.Default.KeyboardArrowDown
                                        } else {
                                            Icons.AutoMirrored.Filled.KeyboardArrowRight
                                        },
                                        contentDescription = if (isOpen) "收合" else "展開",
                                    )
                                }
                            } else {
                                Spacer(modifier = Modifier.width(36.dp))
                            }
                            Text(
                                text = node.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else null,
                                color = if (isCurrent) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 6.dp),
                            )
                            if (node.pageIndex >= 0) {
                                Text(
                                    text = "p.${node.pageIndex + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchResultsSheet(
    searchState: SearchUiState,
    onRunSearch: (String) -> Unit,
    onCancelSearch: () -> Unit,
    onSelectHit: (Int, SearchHit) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var inputQuery by remember(searchState.query) { mutableStateOf(searchState.query) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "全文搜尋（支援繁簡互通）",
                style = MaterialTheme.typography.titleMedium,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = inputQuery,
                    onValueChange = { inputQuery = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("輸入關鍵字…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (inputQuery.isNotEmpty()) {
                            IconButton(onClick = { inputQuery = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "清除")
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onRunSearch(inputQuery) }),
                )
                Button(onClick = { onRunSearch(inputQuery) }) {
                    Text("搜尋")
                }
            }

            if (searchState.isSearching) {
                val total = searchState.progressTotal.coerceAtLeast(1)
                val fraction = (searchState.progressCurrent.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "正在索引搜尋（${searchState.progressCurrent} / ${searchState.progressTotal}）…",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = onCancelSearch) {
                        Text("停止")
                    }
                }
            } else if (searchState.query.isNotEmpty()) {
                Text(
                    text = if (searchState.hits.isEmpty()) {
                        "找不到「${searchState.query}」的相關內容"
                    } else {
                        "共找到 ${searchState.hits.size} 處章節／頁面符合"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider()

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(searchState.hits) { idx, hit ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelectHit(idx, hit)
                                onDismiss()
                            }
                            .padding(vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = hit.title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${hit.matchCount} 處",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (hit.snippet.isNotBlank()) {
                            Text(
                                text = hit.snippet,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderSettingsSheet(
    preferences: ReaderPreferences,
    supportsEncodingOverride: Boolean,
    currentEncoding: ChmEncodingOverride,
    onFontScaleChange: (Int) -> Unit,
    onLineHeightChange: (Float) -> Unit,
    onThemeChange: (ReadingTheme) -> Unit,
    onEncodingChange: (ChmEncodingOverride) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("閱讀排版與編碼設定", style = MaterialTheme.typography.titleMedium)

            Text(
                text = "字體大小：${preferences.chmFontScalePercent}%",
                style = MaterialTheme.typography.bodyMedium,
            )
            Slider(
                value = preferences.chmFontScalePercent.toFloat(),
                onValueChange = { onFontScaleChange(((it / 5f).roundToInt() * 5).coerceIn(75, 200)) },
                valueRange = 75f..200f,
            )

            Text("行距倍率", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1.4f, 1.6f, 1.8f, 2.0f).forEach { lh ->
                    FilterChip(
                        selected = kotlin.math.abs(preferences.chmLineHeight - lh) < 0.05f,
                        onClick = { onLineHeightChange(lh) },
                        label = { Text("${lh}x") },
                    )
                }
            }

            Text("閱讀底色主題", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReadingTheme.entries.forEach { t ->
                    FilterChip(
                        selected = preferences.theme == t,
                        onClick = { onThemeChange(t) },
                        label = { Text(t.label) },
                    )
                }
            }

            if (supportsEncodingOverride) {
                Spacer(modifier = Modifier.height(2.dp))
                Text("文字編碼（舊書亂碼時可手動切換）", style = MaterialTheme.typography.bodyMedium)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ChmEncodingOverride.entries.forEach { enc ->
                        FilterChip(
                            selected = currentEncoding == enc,
                            onClick = { onEncodingChange(enc) },
                            label = { Text(enc.label) },
                        )
                    }
                }
            }
        }
    }
}
