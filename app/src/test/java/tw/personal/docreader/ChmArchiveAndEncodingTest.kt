package tw.personal.docreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.personal.docreader.chm.ChmBook
import tw.personal.docreader.chm.ChmEncoding
import tw.personal.docreader.domain.ChineseNormalizer
import tw.personal.docreader.domain.ChmEncodingOverride
import tw.personal.docreader.domain.ReaderPreferences
import java.io.File

class ChmArchiveAndEncodingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    companion object {
        @JvmStatic
        @BeforeClass
        fun initDict() {
            ChmArchiveAndEncodingTest::class.java.classLoader!!
                .getResourceAsStream("TSCharacters.txt")!!
                .use { ChineseNormalizer.loadFromStream(it) }
        }
    }

    private fun copyFixtureToTemp(name: String): File {
        val stream = javaClass.classLoader!!.getResourceAsStream("fixtures/$name")
            ?: error("Missing fixture: $name")
        val out = File(tempFolder.root, name)
        stream.use { input ->
            out.outputStream().use { output -> input.copyTo(output) }
        }
        return out
    }

    @Test
    fun `parses all six real chm fixtures including lzx gbk and gb18030`() {
        val fixtures = listOf(
            "測試 Big5.chm",
            "測試 GB18030.chm",
            "測試 GB2312.chm",
            "測試 GBK.chm",
            "測試 LZX GBK.chm",
            "測試 UTF-8.chm",
        )

        for (fixtureName in fixtures) {
            val file = copyFixtureToTemp(fixtureName)
            ChmBook(file, ChmEncodingOverride.AUTO).use { book ->
                assertTrue("TOC empty in $fixtureName", book.toc.isNotEmpty())
                assertTrue("Pages empty in $fixtureName", book.pages.size >= 2)
                assertTrue("Title blank in $fixtureName", book.title.isNotBlank())

                // 上一章／下一章照目錄順序走：pages 的開頭就是目錄指到的頁面順序。
                val tocTargets = book.toc.map { it.targetPath }.filter { it in book.pages }.distinct()
                assertEquals("Reading order not TOC order in $fixtureName", tocTargets, book.pages.take(tocTargets.size))

                // Verify Traditional<->Simplified inter-matching across every encoding.
                val hitsTrad = book.search("電腦")
                val hitsSimp = book.search("电脑")
                assertTrue("Search 電腦 failed in $fixtureName", hitsTrad.isNotEmpty())
                assertEquals(hitsTrad.size, hitsSimp.size)

                // Script & style text must not be indexed into search hits.
                assertTrue("Script leaked in $fixtureName", book.search("只有腳本不能搜尋").isEmpty())
                assertTrue("Style leaked in $fixtureName", book.search("只有樣式不能搜尋").isEmpty())

                // Verify SVG & CSS resource extraction.
                val svg = book.readResource("/圖片.svg")
                assertNotNull("SVG missing in $fixtureName", svg)
                assertEquals("image/svg+xml", svg!!.second)
                assertTrue(String(svg.first, Charsets.UTF_8).contains("<svg"))

                // Verify GB18030 4-byte supplementary character preserved.
                if (fixtureName == "測試 GB18030.chm") {
                    val subPage = book.pages.first { it.contains("章節") }
                    val html = book.renderPageHtml(subPage, ReaderPreferences(), "電腦")
                    assertTrue(html.contains("𠀀"))
                    assertTrue(html.contains("__s26uStepHit"))
                }
            }
        }
    }

    @Test
    fun `ignores mislabeled western meta charset on chinese chm documents`() {
        val gbkHtml = "<html><head><meta charset=\"iso-8859-1\"></head><body>简体中文测试</body></html>"
            .toByteArray(java.nio.charset.Charset.forName("GB18030"))
        val decodedGbk = ChmEncoding.decodeText(
            data = gbkHtml,
            hint = "GB18030",
            override = ChmEncodingOverride.AUTO,
            isDocument = true,
        )
        assertEquals("GB18030", decodedGbk.encoding)
        assertTrue(decodedGbk.text.contains("简体中文测试"))

        val big5Html = "<html><head><meta charset=\"windows-1252\"></head><body>繁體中文測試</body></html>"
            .toByteArray(java.nio.charset.Charset.forName("Big5"))
        val decodedBig5 = ChmEncoding.decodeText(
            data = big5Html,
            hint = "Big5",
            override = ChmEncodingOverride.AUTO,
            isDocument = true,
        )
        assertEquals("Big5", decodedBig5.encoding)
        assertTrue(decodedBig5.text.contains("繁體中文測試"))
    }

    @Test
    fun `distinguishes big5 from gb18030 when hint and meta charset are absent`() {
        val big5Html = "<html><body><h1>繁體中文文件管理與電子書閱讀器說明</h1><p>這是一份完整的測試檔案，包含常見的標點符號：「你好，世界！」、搜尋功能與書籤紀錄。</p></body></html>"
            .toByteArray(java.nio.charset.Charset.forName("Big5"))
        val decoded = ChmEncoding.decodeText(
            data = big5Html,
            hint = null,
            override = ChmEncodingOverride.AUTO,
            isDocument = true,
        )
        assertEquals("Big5", decoded.encoding)
        assertTrue(decoded.text.contains("繁體中文文件管理與電子書閱讀器說明"))
        assertTrue(decoded.text.contains("「你好，世界！」"))
    }
}
