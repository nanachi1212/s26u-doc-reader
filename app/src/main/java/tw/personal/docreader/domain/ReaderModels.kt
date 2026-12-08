package tw.personal.docreader.domain

enum class DocumentType(val badge: String) {
    PDF("PDF"),
    CHM("CHM"),
    EPUB("EPUB"),
    TXT("TXT"),
    MARKDOWN("MD"),
}

enum class ReadingTheme(val label: String) {
    LIGHT("日間白"),
    SEPIA("護眼米黃"),
    DARK("夜間深色"),
}

enum class ChmEncodingOverride(val label: String, val charsetName: String?) {
    AUTO("自動偵測", null),
    GB18030("簡體中文 (GB18030 / GBK)", "GB18030"),
    BIG5("繁體中文 (Big5)", "Big5"),
    UTF8("UTF-8", "UTF-8"),
}

data class BookRecord(
    val id: String,
    val title: String,
    val fileName: String,
    val localPath: String,
    val type: DocumentType,
    val fileSizeBytes: Long,
    val lastOpenedMillis: Long,
    val lastPdfPage: Int = 0,
    val lastChmPath: String = "",
    val chmEncodingOverride: ChmEncodingOverride = ChmEncodingOverride.AUTO,
)

data class TocNode(
    val title: String,
    val targetPath: String = "",
    val fragment: String = "",
    val pageIndex: Int = -1,
    val depth: Int = 0,
)

data class SearchHit(
    val title: String,
    val targetPath: String = "",
    val pageIndex: Int = -1,
    val matchCount: Int,
    val snippet: String,
    val query: String,
)

data class ReaderPreferences(
    val chmFontScalePercent: Int = 110,
    val chmLineHeight: Float = 1.6f,
    val theme: ReadingTheme = ReadingTheme.LIGHT,
    val pdfNightInvert: Boolean = false,
)
