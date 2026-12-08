package tw.personal.docreader.domain

private data class ThemePalette(
    val bgHex: String,
    val fgHex: String,
    val linkHex: String,
    val markBg: String,
    val activeMarkBg: String,
    val codeBg: String,
    val borderCol: String,
)

/**
 * Single source of truth for responsive mobile reader CSS, Light/Sepia/Dark theming,
 * and safe client-side match highlighting (text-node walker without breaking HTML markup).
 */
object HtmlRenderTemplate {

    fun wrapHtml(
        rawBodyOrFullHtml: String,
        prefs: ReaderPreferences,
        highlightQuery: String?,
        extraStyle: String = "",
    ): String {
        val cleaned = rawBodyOrFullHtml
            .replace(Regex("<meta\\b[^>]*charset[^>]*>", RegexOption.IGNORE_CASE), "")

        val palette = when (prefs.theme) {
            ReadingTheme.LIGHT -> ThemePalette("#FFFFFF", "#1C1B1F", "#0F4C81", "#FFF176", "#FF9800", "#F3F5F7", "#D8DEE4")
            ReadingTheme.SEPIA -> ThemePalette("#F6EFE0", "#3B2F23", "#8B4513", "#FFE082", "#EF6C00", "#EDE2CC", "#D5C5A8")
            ReadingTheme.DARK -> ThemePalette("#121212", "#E6E1E5", "#8EC5FF", "#665200", "#E65100", "#1E1F22", "#34373D")
        }
        val bgHex = palette.bgHex
        val fgHex = palette.fgHex
        val linkHex = palette.linkHex
        val markBg = palette.markBg
        val activeMarkBg = palette.activeMarkBg
        val codeBg = palette.codeBg
        val borderCol = palette.borderCol

        val normalizedNeedle = highlightQuery?.let { ChineseNormalizer.normalize(it.trim()) }.orEmpty()
        val rawNeedle = highlightQuery?.trim().orEmpty()

        val injectedHead = """
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0, user-scalable=yes">
            <style id="s26u-reader-style">
              html, body {
                background-color: $bgHex !important;
                color: $fgHex !important;
                font-size: ${prefs.chmFontScalePercent}% !important;
                line-height: ${prefs.chmLineHeight} !important;
                padding: 14px 16px 56px 16px !important;
                margin: 0 !important;
                max-width: 100vw !important;
                overflow-x: hidden !important;
                word-wrap: break-word !important;
              }
              a { color: $linkHex !important; }
              img, svg, video { max-width: 100% !important; height: auto !important; }
              table { display: block; max-width: 100%; overflow-x: auto; border-collapse: collapse; }
              th, td { border: 1px solid $borderCol; padding: 6px 10px; }
              pre {
                background: $codeBg;
                border: 1px solid $borderCol;
                border-radius: 8px;
                padding: 10px 12px;
                overflow-x: auto;
                white-space: pre-wrap !important;
                word-break: break-word !important;
              }
              code {
                background: $codeBg;
                padding: 1px 4px;
                border-radius: 4px;
                font-family: monospace;
              }
              pre code { background: transparent; padding: 0; }
              blockquote {
                margin: 10px 0;
                padding: 4px 12px;
                border-left: 4px solid $linkHex;
                opacity: 0.9;
              }
              mark.s26u-hit { background: $markBg; color: #000; padding: 0 2px; border-radius: 3px; }
              mark.s26u-hit.s26u-active { background: $activeMarkBg; color: #FFF; }
              $extraStyle
            </style>
        """.trimIndent()

        val highlightScript = buildHighlightScript(normalizedNeedle, rawNeedle)

        val headRegex = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE)
        val htmlRegex = Regex("<html\\b[^>]*>", RegexOption.IGNORE_CASE)
        val bodyRegex = Regex("</body>", RegexOption.IGNORE_CASE)
        val withHead = headRegex.find(cleaned)?.let { match ->
            cleaned.replaceRange(match.range, "${match.value}\n$injectedHead")
        } ?: htmlRegex.find(cleaned)?.let { match ->
            cleaned.replaceRange(match.range, "${match.value}\n<head>$injectedHead</head>")
        } ?: "<!DOCTYPE html><html><head>$injectedHead</head><body>$cleaned</body></html>"

        return if (highlightScript.isEmpty()) {
            withHead
        } else {
            bodyRegex.find(withHead)?.let { match ->
                withHead.replaceRange(match.range, "$highlightScript\n${match.value}")
            } ?: "$withHead\n$highlightScript"
        }
    }

    fun extractTitleAndText(
        html: String,
        fallbackTitle: String,
    ): Triple<String, String, String> {
        val titleMatch = Regex("<title\\b[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)
        val rawTitle = titleMatch?.groupValues?.getOrNull(1)?.let { decodeHtmlEntities(it).trim() }
        val title = rawTitle?.takeIf { it.isNotEmpty() } ?: fallbackTitle

        val noScriptsOrStyles = html
            .replace(Regex("<script\\b[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("<style\\b[^>]*>.*?</style>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("<title\\b[^>]*>.*?</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")

        val stripped = noScriptsOrStyles.replace(Regex("<[^>]+>"), "")
        val plain = decodeHtmlEntities(stripped)
        return Triple(title, plain, ChineseNormalizer.normalize(plain))
    }

    fun decodeHtmlEntities(text: String): String {
        if (!text.contains('&')) return text
        val entityRegex = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
        return entityRegex.replace(text) { match ->
            val token = match.groupValues[1]
            when {
                token.startsWith("#x", ignoreCase = true) -> {
                    val cp = token.substring(2).toIntOrNull(16)
                    if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else match.value
                }
                token.startsWith('#') -> {
                    val cp = token.substring(1).toIntOrNull()
                    if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else match.value
                }
                else -> NAMED_ENTITIES[token] ?: match.value
            }
        }
    }

    fun escapeHtml(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun guessMimeType(path: String): String {
        return when (path.substringAfterLast('.', "").lowercase()) {
            "htm", "html", "xhtml" -> "text/html"
            "css" -> "text/css"
            "js" -> "application/javascript"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ttf" -> "font/ttf"
            else -> "application/octet-stream"
        }
    }

    private fun buildHighlightScript(normalizedNeedle: String, rawNeedle: String): String {
        if (normalizedNeedle.isEmpty()) return ""
        val normJson = jsonEscape(normalizedNeedle)
        val rawJson = jsonEscape(rawNeedle)
        return """
            <script>
            (function() {
              var rawNeedle = $rawJson;
              var normNeedle = $normJson;
              if (!normNeedle && !rawNeedle) return;
              var hits = [];
              var activeIdx = -1;
              function matchInText(text) {
                var lower = text.toLowerCase();
                var idx = lower.indexOf(rawNeedle.toLowerCase());
                if (idx >= 0) return { start: idx, len: rawNeedle.length };
                idx = lower.indexOf(normNeedle.toLowerCase());
                if (idx >= 0) return { start: idx, len: normNeedle.length };
                return null;
              }
              function walk(node) {
                if (node.nodeType === 3) {
                  var m = matchInText(node.nodeValue);
                  if (m && node.parentNode) {
                    var before = document.createTextNode(node.nodeValue.slice(0, m.start));
                    var mark = document.createElement('mark');
                    mark.className = 's26u-hit';
                    mark.textContent = node.nodeValue.slice(m.start, m.start + m.len);
                    var after = document.createTextNode(node.nodeValue.slice(m.start + m.len));
                    var parent = node.parentNode;
                    parent.insertBefore(before, node);
                    parent.insertBefore(mark, node);
                    parent.insertBefore(after, node);
                    parent.removeChild(node);
                    hits.push(mark);
                    walk(after);
                  }
                } else if (node.nodeType === 1 && node.tagName !== 'SCRIPT' && node.tagName !== 'STYLE' && node.tagName !== 'MARK') {
                  var children = Array.prototype.slice.call(node.childNodes);
                  for (var i = 0; i < children.length; i++) walk(children[i]);
                }
              }
              function focusHit(i) {
                if (!hits.length) return;
                if (activeIdx >= 0 && hits[activeIdx]) hits[activeIdx].classList.remove('s26u-active');
                activeIdx = ((i % hits.length) + hits.length) % hits.length;
                var el = hits[activeIdx];
                el.classList.add('s26u-active');
                el.scrollIntoView({ behavior: 'smooth', block: 'center' });
              }
              window.__s26uStepHit = function(delta) { focusHit(activeIdx + delta); return hits.length; };
              window.addEventListener('DOMContentLoaded', function() {
                if (document.body) { walk(document.body); focusHit(0); }
              });
            })();
            </script>
        """.trimIndent()
    }

    private fun jsonEscape(value: String): String {
        val sb = StringBuilder(value.length + 4)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '<' -> sb.append("\\u003C")
                '>' -> sb.append("\\u003E")
                else -> sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private val NAMED_ENTITIES = mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to " ",
        "copy" to "©",
        "reg" to "®",
        "mdash" to "—",
        "ndash" to "–",
        "hellip" to "…",
    )
}
