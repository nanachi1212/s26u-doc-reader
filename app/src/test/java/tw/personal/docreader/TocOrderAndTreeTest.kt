package tw.personal.docreader

import org.junit.Assert.assertEquals
import org.junit.Test
import tw.personal.docreader.chm.ChmBook
import tw.personal.docreader.domain.TocNode
import tw.personal.docreader.domain.TocTree

class TocOrderAndTreeTest {

    @Test
    fun `chm reading order follows toc instead of file name order`() {
        // 封存檔依檔名排序：飛行人 → 飛行掃帚 → 魔法學校；目錄順序卻是 飛行人 → 魔法學校 → 飛行掃帚。
        val archive = listOf("/飛行人.htm", "/飛行掃帚.htm", "/魔法學校.htm", "/附錄.htm")
        val toc = listOf(
            TocNode(title = "第一章 飛行人", targetPath = "/飛行人.htm"),
            TocNode(title = "第一節", targetPath = "/飛行人.htm", fragment = "s1"),
            TocNode(title = "第二章 魔法學校", targetPath = "/魔法學校.htm"),
            TocNode(title = "第三章 飛行掃帚", targetPath = "/飛行掃帚.htm"),
            TocNode(title = "外部連結"),
            TocNode(title = "失效連結", targetPath = "/不存在.htm"),
        )

        val order = ChmBook.readingOrder(toc, archive)

        assertEquals(listOf("/飛行人.htm", "/魔法學校.htm", "/飛行掃帚.htm", "/附錄.htm"), order)
        assertEquals("/魔法學校.htm", order[order.indexOf("/飛行人.htm") + 1])
    }

    @Test
    fun `chm reading order keeps archive order without toc`() {
        val archive = listOf("/a.htm", "/b.htm")
        assertEquals(archive, ChmBook.readingOrder(emptyList(), archive))
    }

    private val tree = listOf(
        TocNode(title = "卷一", depth = 0), // 0
        TocNode(title = "第一章", targetPath = "/1.htm", depth = 1), // 1
        TocNode(title = "第一節", targetPath = "/1.htm", fragment = "a", depth = 2), // 2
        TocNode(title = "第二章", targetPath = "/2.htm", depth = 1), // 3
        TocNode(title = "卷二", depth = 0), // 4
        TocNode(title = "第三章", targetPath = "/3.htm", depth = 1), // 5
    )

    @Test
    fun `collapsed parents hide their children`() {
        assertEquals(listOf(0, 4), TocTree.visibleIndices(tree, emptySet()))
        assertEquals(listOf(0, 1, 3, 4), TocTree.visibleIndices(tree, setOf(0)))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), TocTree.visibleIndices(tree, setOf(0, 1, 4)))
        // 上層收合時，底下就算展開也不顯示。
        assertEquals(listOf(0, 4), TocTree.visibleIndices(tree, setOf(1)))
    }

    @Test
    fun `finds ancestors and current chapter`() {
        assertEquals(listOf(0, 1), TocTree.ancestors(tree, 2))
        assertEquals(emptyList<Int>(), TocTree.ancestors(tree, 4))
        assertEquals(2, TocTree.currentIndex(tree, "/1.htm", "a"))
        assertEquals(1, TocTree.currentIndex(tree, "/1.htm", "zz"))
        assertEquals(-1, TocTree.currentIndex(tree, "/9.htm"))
    }

    @Test
    fun `initially expands the path to the current chapter`() {
        assertEquals(setOf(0, 1), TocTree.initialExpanded(tree, 2))
        assertEquals(emptySet<Int>(), TocTree.initialExpanded(tree, -1))

        val singleRoot = listOf(
            TocNode(title = "書名", depth = 0),
            TocNode(title = "第一章", targetPath = "/1.htm", depth = 1),
            TocNode(title = "第二章", targetPath = "/2.htm", depth = 1),
        )
        assertEquals(setOf(0), TocTree.initialExpanded(singleRoot, -1))
    }

    @Test
    fun `filters chapter titles`() {
        assertEquals(listOf(1, 3, 5), TocTree.filterIndices(tree, "章"))
        assertEquals(tree.indices.toList(), TocTree.filterIndices(tree, "  "))
    }
}
