package tw.personal.docreader.chm

import tw.personal.docreader.domain.ChmEncodingOverride
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

data class DecodedText(
    val text: String,
    val encoding: String,
)

/**
 * Explicit CHM byte-to-text decoding supporting UTF-8, GB18030 (GB2312/GBK), Big5/Big5-HKSCS, and UTF-16/32.
 */
object ChmEncoding {
    private val META_TAG_REGEX = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val META_CHARSET_REGEX = Regex("charset\\s*=\\s*[\"'\\s]*([a-zA-Z0-9_.-]+)", RegexOption.IGNORE_CASE)
    private val CSS_CHARSET_REGEX = Regex("^\\s*@charset\\s+[\"']([a-zA-Z0-9_.-]+)[\"']", RegexOption.IGNORE_CASE)
    private val WESTERN_SINGLE_BYTE_CHARSETS = setOf("ISO-8859-1", "windows-1252", "US-ASCII")

    fun canonical(name: String): String? {
        val norm = name.trim().lowercase().replace('_', '-')
        if (norm.isEmpty()) return null
        return when (norm) {
            "gb2312", "gbk", "cp936", "ms936", "x-gbk", "gb-2312", "gb18030" -> "GB18030"
            "big5", "big-5", "cp950", "windows-950", "x-big5" -> "Big5"
            "utf-8", "utf8" -> "UTF-8"
            else -> if (Charset.isSupported(norm)) Charset.forName(norm).name() else null
        }
    }

    fun localeEncoding(lcid: Int): String? {
        return when (lcid) {
            4, 0x804, 0x1004, 936, 54936 -> "GB18030"
            0x404, 0xC04, 0x1404, 950 -> "Big5"
            65001 -> "UTF-8"
            else -> null
        }
    }

    fun systemRecords(data: ByteArray): Map<Int, ByteArray> {
        val records = HashMap<Int, ByteArray>()
        var offset = 4
        while (offset + 4 <= data.size) {
            val kind = readUInt16LE(data, offset)
            val size = readUInt16LE(data, offset + 2)
            offset += 4
            if (offset + size > data.size) {
                throw IllegalArgumentException("CHM 的 #SYSTEM 紀錄不完整。")
            }
            records[kind] = data.copyOfRange(offset, offset + size)
            offset += size
        }
        return records
    }

    fun systemEncoding(records: Map<Int, ByteArray>, headerLcid: Int): String? {
        val rec4 = records[4]
        if (rec4 != null && rec4.size >= 4) {
            val lcid = readUInt32LE(rec4, 0).toInt()
            localeEncoding(lcid)?.let { return it }
        }
        val rec16 = records[16]
        if (rec16 != null) {
            val trimmed = trimTrailingNulls(rec16).toString(Charsets.US_ASCII)
            val charsetCode = trimmed.substringAfterLast(',', "").trim()
            when (charsetCode) {
                "134" -> return "GB18030"
                "136" -> return "Big5"
            }
        }
        return localeEncoding(headerLcid)
    }

    fun decodeText(
        data: ByteArray,
        hint: String? = null,
        override: ChmEncodingOverride = ChmEncodingOverride.AUTO,
        isDocument: Boolean = false,
    ): DecodedText {
        var codec: String? = override.charsetName

        if (codec == null) {
            codec = detectBom(data)
            if (codec == null) {
                val headAscii = String(data, 0, minOf(256, data.size), Charsets.ISO_8859_1)
                CSS_CHARSET_REGEX.find(headAscii)?.let { match ->
                    codec = canonical(match.groupValues[1])
                }
            }
            if (codec == null) {
                val headHtml = String(data, 0, minOf(8192, data.size), Charsets.ISO_8859_1)
                for (tag in META_TAG_REGEX.findAll(headHtml)) {
                    val m = META_CHARSET_REGEX.find(tag.value) ?: continue
                    val resolved = canonical(m.groupValues[1])
                    if (resolved != null) {
                        val westernMislabeled = isDocument &&
                            !isPureAscii(data) &&
                            hint in setOf("GB18030", "Big5") &&
                            resolved in WESTERN_SINGLE_BYTE_CHARSETS
                        if (!westernMislabeled) {
                            codec = resolved
                        }
                        break
                    }
                }
            }
            if (isDocument && codec == null && !isPureAscii(data)) {
                decodeStrictOrNull(data, "UTF-8")?.let { utf8 ->
                    return DecodedText(utf8.trimStart('\uFEFF'), "UTF-8")
                }
            }
            codec = codec ?: hint
            if (codec == null) {
                decodeStrictOrNull(data, "UTF-8")?.let { utf8 ->
                    return DecodedText(utf8.trimStart('\uFEFF'), "UTF-8")
                }
                val gbk = decodeStrictOrNull(data, "GB18030")
                val big5 = decodeStrictOrNull(data, "Big5")
                when {
                    gbk != null && big5 != null -> {
                        return if (scoreCjkReadability(big5) > scoreCjkReadability(gbk)) {
                            DecodedText(big5.trimStart('\uFEFF'), "Big5")
                        } else {
                            DecodedText(gbk.trimStart('\uFEFF'), "GB18030")
                        }
                    }
                    gbk != null -> return DecodedText(gbk.trimStart('\uFEFF'), "GB18030")
                    big5 != null -> return DecodedText(big5.trimStart('\uFEFF'), "Big5")
                    else -> codec = "GB18030"
                }
            }
        }

        val strict = decodeStrictOrNull(data, codec)
        if (strict != null) {
            return DecodedText(strict.trimStart('\uFEFF'), codec)
        }
        if (codec == "Big5") {
            for (hkCharset in listOf("Big5-HKSCS", "x-MS950-HKSCS")) {
                if (Charset.isSupported(hkCharset)) {
                    decodeStrictOrNull(data, hkCharset)?.let { hk ->
                        return DecodedText(hk.trimStart('\uFEFF'), hkCharset)
                    }
                }
            }
        }
        val replaced = decodeReplace(data, codec)
        return DecodedText(replaced.trimStart('\uFEFF'), codec)
    }

    /**
     * Prefers locale bytes unless the UTF-8 candidate decodes strictly and contains real CJK characters.
     */
    fun decodeEntryName(
        raw: ByteArray,
        hint: String?,
        override: ChmEncodingOverride = ChmEncodingOverride.AUTO,
    ): DecodedText {
        val localized = decodeText(raw, hint = hint, override = override, isDocument = false)
        if (override != ChmEncodingOverride.AUTO) {
            return localized
        }
        val utf8 = decodeStrictOrNull(raw, "UTF-8") ?: return localized
        val hasCjk = utf8.codePoints().anyMatch { cp ->
            (cp in 0x3400..0x9FFF) || (cp in 0x20000..0x323AF)
        }
        return if (hasCjk) DecodedText(utf8, "UTF-8") else localized
    }

    fun decodeStrictOrNull(data: ByteArray, charsetName: String): String? {
        return try {
            val charset = Charset.forName(charsetName)
            val decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(data)).toString()
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeReplace(data: ByteArray, charsetName: String): String {
        val charset = try {
            Charset.forName(charsetName)
        } catch (_: Throwable) {
            Charsets.UTF_8
        }
        return String(data, charset)
    }

    private fun detectBom(data: ByteArray): String? {
        return when {
            data.size >= 4 && data[0] == 0xFF.toByte() && data[1] == 0xFE.toByte() &&
                data[2] == 0x00.toByte() && data[3] == 0x00.toByte() -> "UTF-32LE"
            data.size >= 4 && data[0] == 0x00.toByte() && data[1] == 0x00.toByte() &&
                data[2] == 0xFE.toByte() && data[3] == 0xFF.toByte() -> "UTF-32BE"
            data.size >= 3 && data[0] == 0xEF.toByte() && data[1] == 0xBB.toByte() &&
                data[2] == 0xBF.toByte() -> "UTF-8"
            data.size >= 2 && data[0] == 0xFF.toByte() && data[1] == 0xFE.toByte() -> "UTF-16LE"
            data.size >= 2 && data[0] == 0xFE.toByte() && data[1] == 0xFF.toByte() -> "UTF-16BE"
            else -> null
        }
    }

    private fun isPureAscii(data: ByteArray): Boolean {
        for (b in data) {
            if ((b.toInt() and 0x80) != 0) return false
        }
        return true
    }

    private fun scoreCjkReadability(text: String): Int {
        var score = 0
        for (ch in text) {
            val cp = ch.code
            when {
                cp in 0x4E00..0x9FFF -> score += 2
                ch in "，。、；：？！「」『』（）【】《》" -> score += 2
                cp in 0x3040..0x30FF -> score -= 4
                cp in 0xE000..0xF8FF || cp in 0x3400..0x4DBF ||
                    cp in 0x0400..0x04FF || cp in 0x2500..0x257F -> score -= 3
            }
        }
        return score
    }

    fun trimTrailingNulls(data: ByteArray): ByteArray {
        var end = data.size
        while (end > 0 && data[end - 1] == 0.toByte()) {
            end--
        }
        return data.copyOf(end)
    }

    fun readUInt16LE(data: ByteArray, offset: Int): Int {
        return (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8)
    }

    fun readUInt32LE(data: ByteArray, offset: Int): Long {
        return (data[offset].toLong() and 0xFFL) or
            ((data[offset + 1].toLong() and 0xFFL) shl 8) or
            ((data[offset + 2].toLong() and 0xFFL) shl 16) or
            ((data[offset + 3].toLong() and 0xFFL) shl 24)
    }
}
