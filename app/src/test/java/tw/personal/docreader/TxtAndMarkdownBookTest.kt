package tw.personal.docreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.personal.docreader.domain.ChineseNormalizer
import tw.personal.docreader.domain.ChmEncodingOverride
import tw.personal.docreader.domain.ReaderPreferences
import tw.personal.docreader.text.MarkdownBook
import tw.personal.docreader.text.TxtBook
import java.io.File
import java.nio.charset.Charset

class TxtAndMarkdownBookTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    companion object {
        @JvmStatic
        @BeforeClass
        fun initDict() {
            TxtAndMarkdownBookTest::class.java.classLoader!!
                .getResourceAsStream("TSCharacters.txt")!!
                .use { ChineseNormalizer.loadFromStream(it) }
        }
    }

    @Test
    fun `splits txt chapters decodes gbk and searches trad-simp`() {
        val txtFile = File(tempFolder.root, "novel_gbk.txt")
        val content = """
            楔子 故事之前
            这是楔子内容。

            第一章 相遇
            主角买了一台新电脑准备写程序。

            第二章 启程
            大家一起出发了。
        """.trimIndent()
        txtFile.writeBytes(content.toByteArray(Charset.forName("GB18030")))

        TxtBook(txtFile, ChmEncodingOverride.AUTO).use { book ->
            assertEquals(3, book.pages.size)
            assertEquals(3, book.toc.size)
            assertEquals("第一章 相遇", book.toc[1].title)

            val hits = book.search("電腦")
            assertEquals(1, hits.size)
            assertEquals("第一章 相遇", hits.first().title)

            val html = book.renderPageHtml(hits.first().targetPath, ReaderPreferences(), "電腦")
            assertTrue(html.contains("新电脑"))
        }
    }

    @Test
    fun `converts markdown headings to toc renders tables and searches trad-simp`() {
        val mdFile = File(tempFolder.root, "guide.md")
        val md = """
            # 主標題
            前言介紹。

            ## 安裝與設定
            這裡介紹**電腦**與`代碼`設定：

            | 項目 | 說明 |
            | --- | --- |
            | 編碼 | UTF-8 |

            ```kotlin
            val x = "<escaped>"
            ```
        """.trimIndent()
        mdFile.writeText(md, Charsets.UTF_8)

        MarkdownBook(mdFile, ChmEncodingOverride.UTF8).use { book ->
            assertEquals(2, book.toc.size)
            assertEquals("主標題", book.toc[0].title)
            assertEquals("安裝與設定", book.toc[1].title)
            assertEquals(1, book.toc[1].depth)

            val html = book.renderPageHtml(book.defaultPage, ReaderPreferences(), "电脑")
            assertTrue(html.contains("<table>"))
            assertTrue(html.contains("&lt;escaped&gt;"))
            assertTrue(html.contains("<strong>電腦</strong>"))

            val hits = book.search("电脑")
            assertEquals(1, hits.size)
            assertTrue(hits.first().targetPath.contains("#h-1"))
        }
    }
}
