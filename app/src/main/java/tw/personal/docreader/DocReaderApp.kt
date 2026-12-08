package tw.personal.docreader

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import tw.personal.docreader.domain.ChineseNormalizer

class DocReaderApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        try {
            assets.open("TSCharacters.txt").use { stream ->
                ChineseNormalizer.loadFromStream(stream)
            }
        } catch (_: Throwable) {
        }
    }
}
