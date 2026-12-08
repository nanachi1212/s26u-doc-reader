package tw.personal.docreader.chm

import tw.personal.docreader.domain.ChmEncodingOverride
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.util.LinkedHashMap
import kotlin.math.min

data class ChmEntry(
    val rawName: ByteArray,
    val section: Int,
    val offset: Long,
    val size: Long,
)

private data class LzxConfig(
    val windowBits: Int,
    val resetIntervalBytes: Long,
    val blockLen: Long,
    val uncompressedLength: Long,
    val contentStartOffset: Long,
    val contentLength: Long,
    val resetOffsets: LongArray,
)

/**
 * RandomAccessFile-backed ITSF v2/v3 CHM archive reader with on-demand LZXC reset-group LRU caching.
 */
class ChmArchive(private val file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    private val fileLength = raf.length()

    val lcid: Int
    val contentOffset: Long
    val entries = LinkedHashMap<String, ChmEntry>() // hex rawName key -> ChmEntry
    val rawNames = ArrayList<ByteArray>()
    val systemRecords: Map<Int, ByteArray>
    val hintEncoding: String?

    private var lzxConfig: LzxConfig? = null

    // Cache up to ~16 MB of decompressed reset groups so large books don't OOM.
    private val groupCache = object : LinkedHashMap<Int, ByteArray>(16, 0.75f, true) {
        private var cachedBytes = 0L

        override fun put(key: Int, value: ByteArray): ByteArray? {
            val prev = super.put(key, value)
            if (prev != null) cachedBytes -= prev.size
            cachedBytes += value.size
            while (cachedBytes > 16L * 1024L * 1024L && size > 1) {
                val eldest = entries.iterator().next()
                cachedBytes -= eldest.value.size
                remove(eldest.key)
            }
            return prev
        }
    }

    init {
        try {
            if (fileLength < 96L) {
                throw IllegalArgumentException("選取的檔案不是有效的 CHM。")
            }
            val header = readBytesAt(0L, 96)
            if (header[0] != 'I'.code.toByte() || header[1] != 'T'.code.toByte() ||
                header[2] != 'S'.code.toByte() || header[3] != 'F'.code.toByte()
            ) {
                throw IllegalArgumentException("選取的檔案不是有效的 CHM。")
            }
            val version = ChmEncoding.readUInt32LE(header, 4).toInt()
            if (version != 2 && version != 3) {
                throw IllegalArgumentException("僅支援 ITSF v2／v3 CHM。")
            }
            lcid = ChmEncoding.readUInt32LE(header, 20).toInt()
            val dirOffset = readUInt64LE(header, 72)
            val dirSize = readUInt64LE(header, 80)
            contentOffset = if (version == 3) readUInt64LE(header, 88) else dirOffset + dirSize

            if (dirOffset + dirSize > fileLength || dirSize < 84L || contentOffset > fileLength) {
                throw IllegalArgumentException("CHM 區段超出檔案範圍。")
            }

            val dirBytes = readBytesAt(dirOffset, dirSize.toInt())
            if (dirBytes[0] != 'I'.code.toByte() || dirBytes[1] != 'T'.code.toByte() ||
                dirBytes[2] != 'S'.code.toByte() || dirBytes[3] != 'P'.code.toByte()
            ) {
                throw IllegalArgumentException("CHM 缺少 ITSP 目錄。")
            }
            val headerSize = ChmEncoding.readUInt32LE(dirBytes, 8).toInt()
            val blockSize = ChmEncoding.readUInt32LE(dirBytes, 16).toInt()
            if (headerSize < 84 || blockSize < 22 || headerSize > dirSize) {
                throw IllegalArgumentException("CHM 目錄區塊大小無效。")
            }

            var blockStart = headerSize
            while (blockStart < dirBytes.size) {
                if (blockStart + blockSize > dirBytes.size) {
                    throw IllegalArgumentException("CHM 目錄區塊不完整。")
                }
                if (dirBytes[blockStart] == 'P'.code.toByte() &&
                    dirBytes[blockStart + 1] == 'M'.code.toByte() &&
                    dirBytes[blockStart + 2] == 'G'.code.toByte() &&
                    dirBytes[blockStart + 3] == 'L'.code.toByte()
                ) {
                    val freeSpace = ChmEncoding.readUInt32LE(dirBytes, blockStart + 4).toInt()
                    val end = blockStart + blockSize - freeSpace
                    if (end < blockStart + 20 || end > blockStart + blockSize - 2) {
                        throw IllegalArgumentException("CHM 目錄的可用空間無效。")
                    }
                    var pos = blockStart + 20
                    while (pos < end) {
                        val (nameLen, afterLen) = readEncInt(dirBytes, pos, end)
                        if (nameLen <= 0 || afterLen + nameLen > end) {
                            throw IllegalArgumentException("CHM 目錄檔名不完整。")
                        }
                        val rawName = dirBytes.copyOfRange(afterLen, afterLen + nameLen)
                        pos = afterLen + nameLen
                        val (sec, p1) = readEncInt(dirBytes, pos, end)
                        val (off, p2) = readEncIntLong(dirBytes, p1, end)
                        val (sz, p3) = readEncIntLong(dirBytes, p2, end)
                        pos = p3
                        val entry = ChmEntry(rawName = rawName, section = sec, offset = off, size = sz)
                        if (entry.section == 0 && contentOffset + entry.offset + entry.size > fileLength) {
                            throw IllegalArgumentException("CHM 項目內容超出檔案範圍。")
                        }
                        val key = rawKey(rawName)
                        entries[key] = entry
                        rawNames.add(rawName)
                    }
                }
                blockStart += blockSize
            }

            prepareLzxConfigIfPresent()

            val sysEntry = findAsciiEntry("/#SYSTEM")
            systemRecords = if (sysEntry != null) {
                ChmEncoding.systemRecords(readRaw(sysEntry))
            } else {
                emptyMap()
            }
            hintEncoding = ChmEncoding.systemEncoding(systemRecords, lcid)
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    fun findAsciiEntry(asciiName: String): ChmEntry? {
        return entries[rawKey(asciiName.toByteArray(Charsets.US_ASCII))]
    }

    fun readRaw(entry: ChmEntry): ByteArray {
        if (entry.size <= 0L) return ByteArray(0)
        if (entry.section == 0) {
            return readBytesAt(contentOffset + entry.offset, entry.size.toInt())
        }
        if (entry.section != 1) {
            throw IllegalStateException("此 CHM 的壓縮區段 (${entry.section}) 不受支援。")
        }
        val cfg = lzxConfig ?: throw IllegalStateException("此 CHM 缺少 LZXC 壓縮中繼資料。")
        val result = ByteArray(entry.size.toInt())
        var written = 0
        var curOffset = entry.offset
        var remaining = entry.size

        while (remaining > 0L) {
            val groupIdx = (curOffset / cfg.resetIntervalBytes).toInt()
            val groupBytes = getOrDecompressResetGroup(cfg, groupIdx)
            val offsetInGroup = (curOffset % cfg.resetIntervalBytes).toInt()
            val avail = min(remaining.toInt(), groupBytes.size - offsetInGroup)
            if (avail <= 0) {
                throw IllegalStateException("LZX 解壓長度不足：offset=$curOffset")
            }
            System.arraycopy(groupBytes, offsetInGroup, result, written, avail)
            written += avail
            curOffset += avail
            remaining -= avail
        }
        return result
    }

    fun listDecodedNames(override: ChmEncodingOverride): LinkedHashMap<String, ChmEntry> {
        val result = LinkedHashMap<String, ChmEntry>(entries.size)
        for (raw in rawNames) {
            val entry = entries[rawKey(raw)] ?: continue
            val decoded = ChmEncoding.decodeEntryName(raw, hintEncoding, override).text
            result[decoded] = entry
        }
        return result
    }

    @Synchronized
    private fun getOrDecompressResetGroup(cfg: LzxConfig, groupIdx: Int): ByteArray {
        groupCache[groupIdx]?.let { return it }

        val framesPerReset = (cfg.resetIntervalBytes / cfg.blockLen).toInt().coerceAtLeast(1)
        val firstFrame = groupIdx * framesPerReset
        val compressedStart = if (cfg.resetOffsets.isNotEmpty() && firstFrame < cfg.resetOffsets.size) {
            cfg.resetOffsets[firstFrame]
        } else if (groupIdx == 0) {
            0L
        } else {
            throw IllegalStateException("LZX ResetTable 缺少索引：$firstFrame")
        }

        val nextGroupFirstFrame = (groupIdx + 1) * framesPerReset
        val compressedEnd = if (cfg.resetOffsets.isNotEmpty() && nextGroupFirstFrame < cfg.resetOffsets.size) {
            cfg.resetOffsets[nextGroupFirstFrame]
        } else {
            cfg.contentLength
        }

        val compressedLen = (compressedEnd - compressedStart).toInt().coerceAtLeast(0)
        val compressedChunk = readBytesAt(cfg.contentStartOffset + compressedStart, compressedLen)

        val groupUncompressedStart = groupIdx.toLong() * cfg.resetIntervalBytes
        val expectedGroupBytes = min(
            cfg.resetIntervalBytes,
            (cfg.uncompressedLength - groupUncompressedStart).coerceAtLeast(0L),
        ).toInt()

        val decompressor = LzxDecompressor(cfg.windowBits)
        val plain = decompressor.decompress(compressedChunk, expectedGroupBytes)
        groupCache[groupIdx] = plain
        return plain
    }

    private fun prepareLzxConfigIfPresent() {
        val contentEntry = findAsciiEntry("::DataSpace/Storage/MSCompressed/Content") ?: return
        val controlEntry = findAsciiEntry("::DataSpace/Storage/MSCompressed/ControlData") ?: return
        val controlBytes = readRaw(controlEntry)
        if (controlBytes.size < 24) return

        val sig = String(controlBytes, 4, 4, Charsets.US_ASCII)
        if (sig != "LZXC") {
            throw IllegalStateException("不支援的 CHM 壓縮標記：$sig")
        }
        val version = ChmEncoding.readUInt32LE(controlBytes, 8).toInt()
        val rawResetInterval = ChmEncoding.readUInt32LE(controlBytes, 12)
        val rawWindowSize = ChmEncoding.readUInt32LE(controlBytes, 16)

        val windowBytes = when {
            version == 2 && rawWindowSize < 1024L -> rawWindowSize * 32768L
            else -> rawWindowSize
        }.coerceIn(32768L, 2L * 1024L * 1024L)

        var windowBits = 15
        var sizeCheck = 1L shl 15
        while (sizeCheck < windowBytes && windowBits < 21) {
            windowBits++
            sizeCheck = 1L shl windowBits
        }

        val resetIntervalBytes = when {
            version == 2 && rawResetInterval < 1024L -> rawResetInterval * 32768L
            rawResetInterval > 0L -> rawResetInterval
            else -> 2L * 32768L
        }

        val resetTableEntry = findAsciiEntry(
            "::DataSpace/Storage/MSCompressed/Transform/{7FC28940-9D31-11D0-9B27-00A0C91E9C7C}/InstanceData/ResetTable",
        )
        var blockLen = LzxDecompressor.FRAME_SIZE.toLong()
        var uncompressedLength = contentEntry.size
        var resetOffsets = LongArray(0)
        if (resetTableEntry != null) {
            val rtBytes = readRaw(resetTableEntry)
            if (rtBytes.size >= 40) {
                val numEntries = ChmEncoding.readUInt32LE(rtBytes, 4).toInt()
                val entrySize = ChmEncoding.readUInt32LE(rtBytes, 8).toInt()
                val tableOffset = ChmEncoding.readUInt32LE(rtBytes, 12).toInt()
                uncompressedLength = readUInt64LE(rtBytes, 16)
                val rawBlockLen = readUInt64LE(rtBytes, 32)
                if (rawBlockLen >= 32768L && (rawBlockLen and (rawBlockLen - 1L)) == 0L) {
                    blockLen = rawBlockLen
                }
                if (entrySize == 8 && tableOffset >= 40 && tableOffset + numEntries * 8 <= rtBytes.size) {
                    resetOffsets = LongArray(numEntries) { idx ->
                        readUInt64LE(rtBytes, tableOffset + idx * 8)
                    }
                }
            }
        }

        lzxConfig = LzxConfig(
            windowBits = windowBits,
            resetIntervalBytes = resetIntervalBytes,
            blockLen = blockLen,
            uncompressedLength = uncompressedLength,
            contentStartOffset = contentOffset + contentEntry.offset,
            contentLength = contentEntry.size,
            resetOffsets = resetOffsets,
        )
    }

    @Synchronized
    private fun readBytesAt(offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val out = ByteArray(length)
        raf.seek(offset)
        raf.readFully(out)
        return out
    }

    private fun readEncInt(data: ByteArray, start: Int, end: Int): Pair<Int, Int> {
        var value = 0
        var offset = start
        for (i in 0 until 10) {
            if (offset >= end) break
            val ch = data[offset++].toInt() and 0xFF
            value = (value shl 7) or (ch and 127)
            if (ch < 128) return value to offset
        }
        throw IllegalArgumentException("CHM 目錄的可變長整數不完整。")
    }

    private fun readEncIntLong(data: ByteArray, start: Int, end: Int): Pair<Long, Int> {
        var value = 0L
        var offset = start
        for (i in 0 until 10) {
            if (offset >= end) break
            val ch = data[offset++].toInt() and 0xFF
            value = (value shl 7) or (ch.toLong() and 127L)
            if (ch < 128) return value to offset
        }
        throw IllegalArgumentException("CHM 目錄的可變長整數不完整。")
    }

    private fun readUInt64LE(data: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 0 until 8) {
            v = v or ((data[offset + i].toLong() and 0xFFL) shl (8 * i))
        }
        return v
    }

    private fun rawKey(raw: ByteArray): String {
        val sb = StringBuilder(raw.size * 2)
        for (b in raw) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4])
            sb.append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    override fun close() {
        try {
            raf.close()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
