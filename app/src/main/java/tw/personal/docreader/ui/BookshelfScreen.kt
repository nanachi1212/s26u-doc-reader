package tw.personal.docreader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.personal.docreader.domain.BookRecord
import tw.personal.docreader.domain.DocumentType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookshelfScreen(
    books: List<BookRecord>,
    filterType: DocumentType?,
    searchQuery: String,
    snackbarMessage: String?,
    onFilterTypeChange: (DocumentType?) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenPicker: () -> Unit,
    onOpenBook: (BookRecord) -> Unit,
    onRemoveBook: (String) -> Unit,
    onClearSnackbar: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        onClearSnackbar()
    }

    var pendingDeleteBook by remember { mutableStateOf<BookRecord?>(null) }

    val visibleBooks = remember(books, filterType, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        books.filter { book ->
            (filterType == null || book.type == filterType) &&
                (q.isEmpty() || book.title.lowercase(Locale.ROOT).contains(q) ||
                    book.fileName.lowercase(Locale.ROOT).contains(q))
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("極速閱讀") },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onOpenPicker,
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("開啟書籍／文件") },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("搜尋書架上的書名或檔名…") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "清除")
                        }
                    }
                },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = filterType == null,
                    onClick = { onFilterTypeChange(null) },
                    label = { Text("全部 (${books.size})") },
                )
                DocumentType.entries.forEach { docType ->
                    val count = books.count { it.type == docType }
                    FilterChip(
                        selected = filterType == docType,
                        onClick = { onFilterTypeChange(if (filterType == docType) null else docType) },
                        label = { Text("${docType.badge} ($count)") },
                    )
                }
            }

            if (visibleBooks.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(24.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MenuBook,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(56.dp),
                        )
                        Text(
                            text = if (books.isEmpty()) "書架還是空的" else "找不到符合條件的書籍",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "支援 PDF、CHM、EPUB、TXT 與 Markdown（.md），全格式支援繁簡互通全文搜尋與純離線閱讀。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 84.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(visibleBooks, key = { it.id }) { book ->
                        BookCard(
                            book = book,
                            onClick = { onOpenBook(book) },
                            onDeleteClick = { pendingDeleteBook = book },
                        )
                    }
                }
            }
        }
    }

    pendingDeleteBook?.let { book ->
        AlertDialog(
            onDismissRequest = { pendingDeleteBook = null },
            title = { Text("從書架移除？") },
            text = { Text("將「${book.title}」從書架與暫存複本中移除（不會影響手機原始位置檔案）。") },
            confirmButton = {
                TextButton(onClick = {
                    val id = book.id
                    pendingDeleteBook = null
                    onRemoveBook(id)
                }) {
                    Text("移除")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteBook = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun BookCard(
    book: BookRecord,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val (badgeBg, badgeFg) = when (book.type) {
        DocumentType.PDF -> Color(0xFFFFE5E5) to Color(0xFFB71C1C)
        DocumentType.CHM -> Color(0xFFE3F2FD) to Color(0xFF0D47A1)
        DocumentType.EPUB -> Color(0xFFE8F5E9) to Color(0xFF1B5E20)
        DocumentType.TXT -> Color(0xFFF3E5F5) to Color(0xFF4A148C)
        DocumentType.MARKDOWN -> Color(0xFFFFF3E0) to Color(0xFFE65100)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = badgeBg,
                contentColor = badgeFg,
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(
                    text = book.type.badge,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                val progressText = when {
                    book.type == DocumentType.PDF && book.lastPdfPage > 0 -> "上次讀到第 ${book.lastPdfPage + 1} 頁"
                    book.lastChmPath.isNotBlank() -> "上次章節：${book.lastChmPath.substringAfterLast('/')}"
                    else -> "尚未閱讀"
                }
                Text(
                    text = "${formatFileSize(book.fileSizeBytes)} · $progressText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "最近開啟：${formatShortDate(book.lastOpenedMillis)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDeleteClick) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "從書架移除",
                )
            }
        }
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
        else -> "$bytes B"
    }
}

private fun formatShortDate(millis: Long): String {
    if (millis <= 0L) return "未知"
    return SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.TAIWAN).format(Date(millis))
}
