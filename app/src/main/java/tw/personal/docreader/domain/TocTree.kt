package tw.personal.docreader.domain

/**
 * 目錄（TOC）樹狀操作：以扁平的 [TocNode] 清單加上 depth 表示樹，
 * 提供折疊、篩選與找出目前章節等純函式，讓目錄面板好選章節。
 */
object TocTree {

    /** 每個節點底下是否有子節點（下一個節點的 depth 比它深）。 */
    fun hasChildren(nodes: List<TocNode>): BooleanArray =
        BooleanArray(nodes.size) { i -> i + 1 < nodes.size && nodes[i + 1].depth > nodes[i].depth }

    /** 指定節點的所有上層節點索引（由外到內）。 */
    fun ancestors(nodes: List<TocNode>, index: Int): List<Int> {
        if (index !in nodes.indices) return emptyList()
        val result = ArrayList<Int>()
        var depth = nodes[index].depth
        var i = index - 1
        while (i >= 0 && depth > 0) {
            if (nodes[i].depth < depth) {
                result.add(i)
                depth = nodes[i].depth
            }
            i--
        }
        return result.asReversed()
    }

    /** 在目前的展開狀態下看得到的節點索引；上層有任一層收合，底下就不顯示。 */
    fun visibleIndices(nodes: List<TocNode>, expanded: Set<Int>): List<Int> {
        val result = ArrayList<Int>(nodes.size)
        // 目前所在、收合中的上層節點深度；底下比它深的節點都要略過。
        var hiddenBelowDepth = Int.MAX_VALUE
        val children = hasChildren(nodes)
        for ((i, node) in nodes.withIndex()) {
            if (node.depth > hiddenBelowDepth) continue
            hiddenBelowDepth = Int.MAX_VALUE
            result.add(i)
            if (children[i] && i !in expanded) hiddenBelowDepth = node.depth
        }
        return result
    }

    /** 依標題篩選（不分大小寫，繁簡互通），回傳符合的節點索引。 */
    fun filterIndices(nodes: List<TocNode>, query: String): List<Int> {
        val needle = ChineseNormalizer.normalize(query.trim())
        if (needle.isEmpty()) return nodes.indices.toList()
        return nodes.indices.filter { ChineseNormalizer.normalize(nodes[it].title).contains(needle) }
    }

    /**
     * 目前閱讀頁對應的目錄節點：先找頁面與錨點都相同的，再找同頁面的第一個；找不到回傳 -1。
     */
    fun currentIndex(nodes: List<TocNode>, currentPage: String, currentFragment: String = ""): Int {
        if (currentPage.isEmpty()) return -1
        if (currentFragment.isNotEmpty()) {
            val exact = nodes.indexOfFirst { it.targetPath == currentPage && it.fragment == currentFragment }
            if (exact >= 0) return exact
        }
        return nodes.indexOfFirst { it.targetPath == currentPage }
    }

    /**
     * 打開目錄時預設展開的節點：目前章節的所有上層；
     * 若最外層只剩一個可展開的節點（例如整本書只有一個根節點），就一路往下展開到看得到章節為止。
     */
    fun initialExpanded(nodes: List<TocNode>, currentIndex: Int): Set<Int> {
        val children = hasChildren(nodes)
        val expanded = ancestors(nodes, currentIndex).toMutableSet()
        while (true) {
            val visible = visibleIndices(nodes, expanded)
            if (visible.size != 1) break
            val only = visible[0]
            if (!children[only] || only in expanded) break
            expanded.add(only)
        }
        return expanded
    }
}
