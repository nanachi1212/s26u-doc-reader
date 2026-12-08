package tw.personal.docreader.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tw.personal.docreader.domain.ChineseNormalizer
import java.io.Closeable
import java.io.File
import kotlin.math.roundToInt

data class PdfPageSize(
    val width: Int,
    val height: Int,
)

/**
 * Thread-safe wrapper around Android's single-threaded [PdfRenderer] with bitmap LRU caching
 * and API 35+ native bounding-box search highlights.
 */
class PdfSession(val file: File) : Closeable {
    private val mutex = Mutex()
    private val pfd: ParcelFileDescriptor =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer: PdfRenderer = PdfRenderer(pfd)

    val pageCount: Int = renderer.pageCount

    private val bitmapCache = object : LruCache<String, Bitmap>(6) {}
    private val boundsCache = HashMap<String, List<RectF>>()

    suspend fun getPageAspectSize(pageIndex: Int): PdfPageSize = withContext(Dispatchers.IO) {
        mutex.withLock {
            renderer.openPage(pageIndex).use { page ->
                PdfPageSize(page.width.coerceAtLeast(1), page.height.coerceAtLeast(1))
            }
        }
    }

    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap = withContext(Dispatchers.IO) {
        val safeWidth = targetWidthPx.coerceIn(320, 2400)
        val cacheKey = "${pageIndex}_$safeWidth"
        bitmapCache.get(cacheKey)?.let { if (!it.isRecycled) return@withContext it }

        mutex.withLock {
            bitmapCache.get(cacheKey)?.let { if (!it.isRecycled) return@withLock it }
            renderer.openPage(pageIndex).use { page ->
                val aspect = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                val bmpWidth = safeWidth
                val bmpHeight = (safeWidth * aspect).roundToInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(bmpWidth, bmpHeight, Bitmap.Config.ARGB_8888)
                Canvas(bitmap).drawColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmapCache.put(cacheKey, bitmap)
                bitmap
            }
        }
    }

    /**
     * Returns normalized [0..1] highlight rectangles on Android 15 (API 35)+ devices.
     */
    suspend fun findPageMatchBounds(pageIndex: Int, query: String): List<RectF> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            return@withContext emptyList()
        }
        val cacheKey = "${pageIndex}_$clean"
        boundsCache[cacheKey]?.let { return@withContext it }

        val variants = ChineseNormalizer.buildSurfaceVariants(clean)
        val rects = mutex.withLock {
            renderer.openPage(pageIndex).use { page ->
                val pageW = page.width.toFloat().coerceAtLeast(1f)
                val pageH = page.height.toFloat().coerceAtLeast(1f)
                val collected = mutableListOf<RectF>()
                for (variant in variants) {
                    val matches = page.searchText(variant)
                    for (match in matches) {
                        for (rect in match.bounds) {
                            collected.add(
                                RectF(
                                    (rect.left / pageW).coerceIn(0f, 1f),
                                    (rect.top / pageH).coerceIn(0f, 1f),
                                    (rect.right / pageW).coerceIn(0f, 1f),
                                    (rect.bottom / pageH).coerceIn(0f, 1f),
                                ),
                            )
                        }
                    }
                }
                collected
            }
        }
        boundsCache[cacheKey] = rects
        rects
    }

    override fun close() {
        try {
            bitmapCache.evictAll()
            renderer.close()
        } catch (_: Throwable) {
        }
        try {
            pfd.close()
        } catch (_: Throwable) {
        }
    }
}
