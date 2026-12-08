package tw.personal.docreader.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import tw.personal.docreader.domain.BookRecord
import tw.personal.docreader.domain.ChmEncodingOverride
import tw.personal.docreader.domain.DocumentType
import tw.personal.docreader.domain.ReaderPreferences
import tw.personal.docreader.domain.ReadingTheme
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipFile

/**
 * Handles SAF/ACTION_VIEW document import into app-private storage, magic-header format detection,
 * and persistent bookshelf + reader preferences storage.
 */
class BookImportAndStore(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val booksDir = File(context.filesDir, "books").apply { mkdirs() }

    fun loadBooks(): List<BookRecord> {
        val raw = prefs.getString(KEY_BOOKS, null) ?: return emptyList()
        val parsed = try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                val path = obj.optString("localPath")
                if (path.isBlank() || !File(path).exists()) return@mapNotNull null
                BookRecord(
                    id = obj.optString("id"),
                    title = obj.optString("title"),
                    fileName = obj.optString("fileName"),
                    localPath = path,
                    type = runCatching { DocumentType.valueOf(obj.optString("type")) }.getOrDefault(DocumentType.PDF),
                    fileSizeBytes = obj.optLong("fileSizeBytes"),
                    lastOpenedMillis = obj.optLong("lastOpenedMillis"),
                    lastPdfPage = obj.optInt("lastPdfPage", 0),
                    lastChmPath = obj.optString("lastChmPath", ""),
                    chmEncodingOverride = runCatching {
                        ChmEncodingOverride.valueOf(obj.optString("chmEncodingOverride"))
                    }.getOrDefault(ChmEncodingOverride.AUTO),
                )
            }
        } catch (_: Throwable) {
            emptyList()
        }
        return parsed.sortedByDescending { it.lastOpenedMillis }
    }

    fun saveBooks(books: List<BookRecord>) {
        val arr = JSONArray()
        for (book in books) {
            arr.put(
                JSONObject().apply {
                    put("id", book.id)
                    put("title", book.title)
                    put("fileName", book.fileName)
                    put("localPath", book.localPath)
                    put("type", book.type.name)
                    put("fileSizeBytes", book.fileSizeBytes)
                    put("lastOpenedMillis", book.lastOpenedMillis)
                    put("lastPdfPage", book.lastPdfPage)
                    put("lastChmPath", book.lastChmPath)
                    put("chmEncodingOverride", book.chmEncodingOverride.name)
                },
            )
        }
        prefs.edit().putString(KEY_BOOKS, arr.toString()).apply()
    }

    fun upsertBook(record: BookRecord): List<BookRecord> {
        val current = loadBooks().filterNot { it.id == record.id || it.localPath == record.localPath }
        val updated = (listOf(record) + current).sortedByDescending { it.lastOpenedMillis }
        saveBooks(updated)
        return updated
    }

    fun removeBook(bookId: String): List<BookRecord> {
        val current = loadBooks()
        val target = current.firstOrNull { it.id == bookId }
        if (target != null) {
            try {
                File(target.localPath).delete()
            } catch (_: Throwable) {
            }
        }
        val remaining = current.filterNot { it.id == bookId }
        saveBooks(remaining)
        return remaining
    }

    fun loadPreferences(): ReaderPreferences {
        val raw = prefs.getString(KEY_PREFS, null) ?: return ReaderPreferences()
        return try {
            val obj = JSONObject(raw)
            ReaderPreferences(
                chmFontScalePercent = obj.optInt("fontScale", 110).coerceIn(75, 200),
                chmLineHeight = obj.optDouble("lineHeight", 1.6).toFloat().coerceIn(1.2f, 2.2f),
                theme = runCatching { ReadingTheme.valueOf(obj.optString("theme")) }.getOrDefault(ReadingTheme.LIGHT),
                pdfNightInvert = obj.optBoolean("pdfNightInvert", false),
            )
        } catch (_: Throwable) {
            ReaderPreferences()
        }
    }

    fun savePreferences(preferences: ReaderPreferences) {
        val obj = JSONObject().apply {
            put("fontScale", preferences.chmFontScalePercent)
            put("lineHeight", preferences.chmLineHeight.toDouble())
            put("theme", preferences.theme.name)
            put("pdfNightInvert", preferences.pdfNightInvert)
        }
        prefs.edit().putString(KEY_PREFS, obj.toString()).apply()
    }

    fun importFromUri(uri: Uri): Result<BookRecord> {
        return try {
            val displayName = resolveDisplayName(uri)
            val safeName = displayName.replace(Regex("[\\\\/:*?\"<>|\\x00]"), "_").ifBlank { "document" }
            val tempFile = File(booksDir, "import_${UUID.randomUUID()}.tmp")

            val digest = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var read = input.read(buffer)
                    while (read != -1) {
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        read = input.read(buffer)
                    }
                    output.flush()
                }
            } ?: return Result.failure(IllegalStateException("無法讀取選取的檔案串流"))

            val shaPrefix = digest.digest().take(6).joinToString("") { "%02x".format(it) }
            val mime = context.contentResolver.getType(uri).orEmpty()
            val detectedType = detectDocumentType(tempFile, safeName, mime)
            if (detectedType == null) {
                tempFile.delete()
                return Result.failure(
                    IllegalArgumentException("不支援的檔案格式（僅支援 PDF、CHM、EPUB、TXT、Markdown）"),
                )
            }

            val finalName = ensureExtension(safeName, detectedType)
            val destFile = File(booksDir, "${shaPrefix}_$finalName")
            if (destFile.exists()) {
                tempFile.delete()
            } else if (!tempFile.renameTo(destFile)) {
                tempFile.copyTo(destFile, overwrite = true)
                tempFile.delete()
            }

            val existing = loadBooks().firstOrNull { it.localPath == destFile.absolutePath }
            val now = System.currentTimeMillis()
            val record = existing?.copy(lastOpenedMillis = now) ?: BookRecord(
                id = UUID.randomUUID().toString(),
                title = finalName.substringBeforeLast('.').ifBlank { finalName },
                fileName = finalName,
                localPath = destFile.absolutePath,
                type = detectedType,
                fileSizeBytes = destFile.length(),
                lastOpenedMillis = now,
            )
            upsertBook(record)
            Result.success(record)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        if (uri.scheme == "file") {
            return uri.lastPathSegment ?: "document"
        }
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "document"
    }

    private fun detectDocumentType(file: File, fileName: String, mime: String): DocumentType? {
        val header = ByteArray(8)
        val readCount = file.inputStream().use { it.read(header) }
        if (readCount >= 4) {
            val h4 = String(header, 0, 4, Charsets.US_ASCII)
            if (h4 == "%PDF") return DocumentType.PDF
            if (h4 == "ITSF") return DocumentType.CHM
            if (header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte() &&
                header[2] == 3.toByte() && header[3] == 4.toByte()
            ) {
                val isEpub = try {
                    ZipFile(file).use { z -> z.getEntry("META-INF/container.xml") != null }
                } catch (_: Throwable) {
                    false
                }
                if (isEpub) return DocumentType.EPUB
            }
        }

        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            ext == "pdf" || mime == "application/pdf" -> DocumentType.PDF
            ext == "chm" || mime.contains("htmlhelp") || mime.contains("chm") -> DocumentType.CHM
            ext == "epub" || mime == "application/epub+zip" -> DocumentType.EPUB
            ext == "md" || ext == "markdown" || mime.contains("markdown") -> DocumentType.MARKDOWN
            ext == "txt" || ext == "log" || mime == "text/plain" -> DocumentType.TXT
            else -> null
        }
    }

    private fun ensureExtension(name: String, type: DocumentType): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val expected = when (type) {
            DocumentType.PDF -> "pdf"
            DocumentType.CHM -> "chm"
            DocumentType.EPUB -> "epub"
            DocumentType.TXT -> "txt"
            DocumentType.MARKDOWN -> "md"
        }
        return if (ext.isEmpty() || ext == name.lowercase(Locale.ROOT)) "$name.$expected" else name
    }

    private companion object {
        const val PREFS_NAME = "s26u_doc_reader_prefs"
        const val KEY_BOOKS = "bookshelf_v1"
        const val KEY_PREFS = "reader_prefs_v1"
    }
}
