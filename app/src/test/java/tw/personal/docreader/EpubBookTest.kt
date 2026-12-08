package tw.personal.docreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.personal.docreader.domain.ChineseNormalizer
import tw.personal.docreader.domain.ReaderPreferences
import tw.personal.docreader.epub.EpubBook
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubBookTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    companion object {
        @JvmStatic
        @BeforeClass
        fun initDict() {
            EpubBookTest::class.java.classLoader!!
                .getResourceAsStream("TSCharacters.txt")!!
                .use { ChineseNormalizer.loadFromStream(it) }
        }
    }

    @Test
    fun `parses epub container opf ncx chapters images and searches trad-simp`() {
        val epubFile = File(tempFolder.root, "sample.epub")
        ZipOutputStream(FileOutputStream(epubFile)).use { zos ->
            fun add(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            add("mimetype", "application/epub+zip")
            add(
                "META-INF/container.xml",
                """<?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>""".trimIndent(),
            )
            add(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>測試電子書</dc:title>
                  </metadata>
                  <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="img" href="cover.svg" media-type="image/svg+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>""".trimIndent(),
            )
            add(
                "OEBPS/toc.ncx",
                """<?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="n1" playOrder="1">
                      <navLabel><text>第一章：開始</text></navLabel>
                      <content src="ch1.xhtml"/>
                    </navPoint>
                    <navPoint id="n2" playOrder="2">
                      <navLabel><text>第二章：進階</text></navLabel>
                      <content src="ch2.xhtml"/>
                    </navPoint>
                  </navMap>
                </ncx>""".trimIndent(),
            )
            add(
                "OEBPS/ch1.xhtml",
                "<html><head><title>第一章</title></head><body><h1>第一章</h1><p>歡迎閱讀繁體內容。</p><img src=\"cover.svg\"/></body></html>",
            )
            add(
                "OEBPS/ch2.xhtml",
                "<html><head><title>第二章</title></head><body><h1>第二章</h1><p>这里讨论电脑与软件架构。</p></body></html>",
            )
            add(
                "OEBPS/cover.svg",
                "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"10\" height=\"10\"></svg>",
            )
        }

        EpubBook(epubFile).use { book ->
            assertEquals("測試電子書", book.title)
            assertEquals(2, book.pages.size)
            assertEquals(2, book.toc.size)
            assertEquals("/oebps/ch1.xhtml", book.defaultPage)

            val svg = book.readResource("/oebps/cover.svg")
            assertNotNull(svg)
            assertEquals("image/svg+xml", svg!!.second)

            val hits = book.search("電腦")
            assertEquals(1, hits.size)
            assertEquals("/oebps/ch2.xhtml", hits.first().targetPath)

            val rendered = book.renderPageHtml(hits.first().targetPath, ReaderPreferences(), "電腦")
            assertTrue(rendered.contains("__s26uStepHit"))
        }
    }
}
