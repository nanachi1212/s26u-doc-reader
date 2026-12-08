package tw.personal.docreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import tw.personal.docreader.domain.ChineseNormalizer

class ChineseNormalizerAndSearchTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun initDict() {
            val stream = ChineseNormalizerAndSearchTest::class.java.classLoader!!
                .getResourceAsStream("TSCharacters.txt")!!
            stream.use { ChineseNormalizer.loadFromStream(it) }
        }
    }

    @Test
    fun `normalizes traditional and simplified chinese 1-to-1 and lowercases ascii`() {
        assertTrue(ChineseNormalizer.isLoaded())
        val trad = "繁體中文與電腦設計 ABC"
        val simp = "繁体中文与电脑设计 abc"
        assertEquals(ChineseNormalizer.normalize(simp), ChineseNormalizer.normalize(trad))
        assertEquals(trad.length, ChineseNormalizer.normalize(trad).length)
    }

    @Test
    fun `builds surface variants for native pdf search`() {
        val variants = ChineseNormalizer.buildSurfaceVariants("電腦")
        assertTrue("電腦" in variants)
        assertTrue("电脑" in variants)
    }

    @Test
    fun `extracts clean context snippet around match`() {
        val text = "這是一段很長的前言內容，用來測試在全文搜尋命中「電腦與程式設計」關鍵字時，前後摘要是否能正確截取。"
        val normText = ChineseNormalizer.normalize(text)
        val needle = ChineseNormalizer.normalize("电脑")
        val idx = normText.indexOf(needle)
        assertTrue(idx >= 0)
        val snippet = ChineseNormalizer.extractSnippet(text, idx, needle.length, contextChars = 8)
        assertTrue(snippet.contains("電腦與程式設計"))
    }
}
