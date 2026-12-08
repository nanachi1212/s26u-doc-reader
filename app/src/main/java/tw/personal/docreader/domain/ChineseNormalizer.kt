package tw.personal.docreader.domain

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

/**
 * 1-to-1 character normalizer converting Traditional Chinese to Simplified Chinese (via TSCharacters.txt)
 * and ASCII uppercase to lowercase so Simplified/Traditional full-text searches inter-match accurately.
 */
object ChineseNormalizer {
    @Volatile
    private var tradToSimp: Map<Char, Char> = emptyMap()

    @Volatile
    private var simpToTrad: Map<Char, List<Char>> = emptyMap()

    fun loadFromStream(stream: InputStream) {
        val t2s = HashMap<Char, Char>(4096)
        val s2t = HashMap<Char, MutableList<Char>>(4096)
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            var line = reader.readLine()
            while (line != null) {
                if (line.isNotEmpty() && !line.startsWith('#')) {
                    val tabIdx = line.indexOf('\t')
                    if (tabIdx > 0) {
                        val key = line.substring(0, tabIdx)
                        val values = line.substring(tabIdx + 1).trim()
                        val firstTarget = values.split(' ', '\t').firstOrNull().orEmpty()
                        if (key.length == 1 && firstTarget.length == 1) {
                            val tc = key[0]
                            val sc = firstTarget[0]
                            t2s[tc] = sc
                            if (tc != sc) {
                                s2t.getOrPut(sc) { mutableListOf() }.add(tc)
                            }
                        }
                    }
                }
                line = reader.readLine()
            }
        }
        tradToSimp = t2s
        simpToTrad = s2t
    }

    fun isLoaded(): Boolean = tradToSimp.isNotEmpty()

    /**
     * Length-preserving normalization so match offsets in normalized text map 1:1 to original text.
     */
    fun normalize(text: String): String {
        if (text.isEmpty()) return ""
        val map = tradToSimp
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val mapped = when {
                ch in 'A'..'Z' -> (ch.code + 32).toChar()
                else -> map[ch] ?: ch
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    /**
     * Generates a compact list of Traditional/Simplified surface variants for native PDF searchText().
     */
    fun buildSurfaceVariants(query: String, maxVariants: Int = 6): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val variants = LinkedHashSet<String>()
        variants.add(trimmed)

        // All-Simplified variant
        val simplified = buildString(trimmed.length) {
            for (ch in trimmed) {
                append(tradToSimp[ch] ?: ch)
            }
        }
        variants.add(simplified)

        // Primary Traditional variant (mapping each Simplified char to its first Traditional match)
        val traditional = buildString(trimmed.length) {
            for (ch in trimmed) {
                append(simpToTrad[ch]?.firstOrNull() ?: ch)
            }
        }
        variants.add(traditional)

        // Secondary Traditional variants if a Simplified char maps to multiple Traditional forms (e.g. 台/臺)
        for (i in trimmed.indices) {
            if (variants.size >= maxVariants) break
            val alts = simpToTrad[simplified[i]] ?: continue
            for (alt in alts.drop(1)) {
                if (variants.size >= maxVariants) break
                val candidate = traditional.substring(0, i) + alt + traditional.substring(i + 1)
                variants.add(candidate)
            }
        }

        return variants.toList()
    }

    fun extractSnippet(
        originalText: String,
        matchStart: Int,
        matchLength: Int,
        contextChars: Int = 36,
    ): String {
        if (originalText.isEmpty()) return ""
        val safeStart = matchStart.coerceIn(0, originalText.length)
        val safeEnd = (safeStart + matchLength).coerceIn(safeStart, originalText.length)
        val windowStart = (safeStart - contextChars).coerceAtLeast(0)
        val windowEnd = (safeEnd + contextChars).coerceAtMost(originalText.length)

        val prefix = if (windowStart > 0) "…" else ""
        val suffix = if (windowEnd < originalText.length) "…" else ""
        val raw = originalText.substring(windowStart, windowEnd)
            .replace(Regex("\\s+"), " ")
            .trim()
        return "$prefix$raw$suffix"
    }
}
