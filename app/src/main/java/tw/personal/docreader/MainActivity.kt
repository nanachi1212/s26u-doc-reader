package tw.personal.docreader

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tw.personal.docreader.ui.ActiveReader
import tw.personal.docreader.ui.BookshelfScreen
import tw.personal.docreader.ui.HtmlDocumentScreen
import tw.personal.docreader.ui.PdfReaderScreen
import tw.personal.docreader.ui.ReaderViewModel
import tw.personal.docreader.ui.theme.DocReaderTheme

class MainActivity : ComponentActivity() {

    private val viewModel: ReaderViewModel by viewModels()

    private val documentPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importAndOpenUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        setContent {
            DocReaderTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                BackHandler(enabled = uiState.activeReader !is ActiveReader.Bookshelf) {
                    val cur = uiState.activeReader
                    if (cur is ActiveReader.HtmlReader && cur.history.isNotEmpty()) {
                        viewModel.navigateHtmlBack()
                    } else {
                        viewModel.returnToBookshelf()
                    }
                }

                when (val reader = uiState.activeReader) {
                    ActiveReader.Bookshelf -> {
                        BookshelfScreen(
                            books = uiState.books,
                            filterType = uiState.shelfFilterType,
                            searchQuery = uiState.shelfSearchQuery,
                            snackbarMessage = uiState.snackbarMessage,
                            onFilterTypeChange = viewModel::setShelfFilter,
                            onSearchQueryChange = viewModel::setShelfSearchQuery,
                            onOpenPicker = { documentPickerLauncher.launch(arrayOf("*/*")) },
                            onOpenBook = viewModel::openBook,
                            onRemoveBook = viewModel::removeBookFromShelf,
                            onClearSnackbar = viewModel::clearSnackbar,
                        )
                    }
                    is ActiveReader.Loading -> {
                        Surface(modifier = Modifier.fillMaxSize()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    text = reader.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.padding(top = 16.dp),
                                )
                            }
                        }
                    }
                    is ActiveReader.HtmlReader -> {
                        HtmlDocumentScreen(
                            readerState = reader,
                            preferences = uiState.preferences,
                            searchState = uiState.searchState,
                            onBackToShelf = viewModel::returnToBookshelf,
                            onNavigatePage = { page, frag ->
                                viewModel.navigateHtmlPage(pagePath = page, fragment = frag, pushHistory = true)
                            },
                            onNavigateBackHistory = { viewModel.navigateHtmlBack() },
                            onStepChapter = viewModel::stepHtmlChapter,
                            onFontScaleChange = viewModel::updateFontScale,
                            onLineHeightChange = viewModel::updateLineHeight,
                            onThemeChange = viewModel::updateReadingTheme,
                            onEncodingChange = viewModel::changeEncodingOverride,
                            onRunSearch = viewModel::runSearch,
                            onCancelSearch = viewModel::cancelSearch,
                            onSelectSearchHit = viewModel::selectSearchHit,
                            onClearSearchHighlights = viewModel::clearSearchHighlights,
                        )
                    }
                    is ActiveReader.PdfReader -> {
                        PdfReaderScreen(
                            readerState = reader,
                            preferences = uiState.preferences,
                            searchState = uiState.searchState,
                            onBackToShelf = viewModel::returnToBookshelf,
                            onPageChanged = viewModel::updatePdfPage,
                            onToggleNightInvert = viewModel::togglePdfNightInvert,
                            onRunSearch = viewModel::runSearch,
                            onCancelSearch = viewModel::cancelSearch,
                            onSelectSearchHit = viewModel::selectSearchHit,
                            onStepSearchHit = viewModel::stepPdfSearchHit,
                            onClearSearchHighlights = viewModel::clearSearchHighlights,
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val uri = incoming.data ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            incoming.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            incoming.getParcelableExtra(Intent.EXTRA_STREAM)
        } ?: return

        incoming.action = null
        viewModel.importAndOpenUri(uri)
    }
}
