package tw.personal.docreader.chm

import kotlin.math.min

/**
 * Pure-Kotlin Microsoft LZXC decompressor for CHM Section 1 (MSCompressed) streams.
 * Supports Verbatim (Type 1), Aligned Offset (Type 2), Uncompressed (Type 3),
 * window sizes 32 KB..2 MB (windowBits 15..21), and Intel E8 reverse translation.
 */
class LzxDecompressor(windowBits: Int) {
    private val windowSize: Int
    private val positionSlots: Int
    private val mainTreeElements: Int
    private val window: ByteArray

    private var windowPos = 0
    private var r0 = 1
    private var r1 = 1
    private var r2 = 1

    private var headerRead = false
    private var intelFileSize = 0
    private var intelCurPos = 0
    private var intelStarted = false
    private var framesRead = 0

    private val pretreeLen = IntArray(PRETREE_NUM_ELEMENTS)
    private val mainTreeLen: IntArray
    private val lengthTreeLen = IntArray(LENGTH_NUM_ELEMENTS)
    private val alignedLen = IntArray(ALIGNED_NUM_ELEMENTS)

    private var pretreeTable = HuffmanTable(IntArray(0), PRETREE_MAX_BITS)
    private var mainTreeTable = HuffmanTable(IntArray(0), MAIN_MAX_BITS)
    private var lengthTreeTable = HuffmanTable(IntArray(0), LENGTH_MAX_BITS)
    private var alignedTable = HuffmanTable(IntArray(0), ALIGNED_MAX_BITS)

    private var currentBlockType = 0
    private var currentBlockRemaining = 0

    init {
        require(windowBits in 15..21) { "LZX windowBits must be in 15..21, got $windowBits" }
        windowSize = 1 shl windowBits
        positionSlots = when (windowBits) {
            20 -> 42
            21 -> 50
            else -> 30 + (windowBits - 15) * 2
        }
        mainTreeElements = NUM_CHARS + (positionSlots shl 3)
        window = ByteArray(windowSize)
        mainTreeLen = IntArray(mainTreeElements)
        reset()
    }

    fun reset() {
        r0 = 1
        r1 = 1
        r2 = 1
        windowPos = 0
        headerRead = false
        intelFileSize = 0
        intelCurPos = 0
        intelStarted = false
        framesRead = 0
        currentBlockType = 0
        currentBlockRemaining = 0
        window.fill(0)
        pretreeLen.fill(0)
        mainTreeLen.fill(0)
        lengthTreeLen.fill(0)
        alignedLen.fill(0)
    }

    /**
     * Decompresses [expectedOutSize] bytes from [compressed] starting at byte 0 of this reset-group stream.
     * Decodes blocks continuously across 32 KB frame boundaries without chopping LZ77 matches,
     * discards any partial-word padding bits at the end of each 32 KB frame,
     * and applies Intel E8 reverse translation per 32 KB frame.
     */
    fun decompress(compressed: ByteArray, expectedOutSize: Int): ByteArray {
        val out = ByteArray(expectedOutSize)
        val reader = BitReader(compressed)

        if (!headerRead) {
            val hasIntel = reader.readBits(1)
            if (hasIntel != 0) {
                val hi = reader.readBits(16)
                val lo = reader.readBits(16)
                intelFileSize = (hi shl 16) or lo
            }
            headerRead = true
        }

        var outPos = 0
        while (outPos < expectedOutSize) {
            val frameEnd = min(expectedOutSize, ((outPos / FRAME_SIZE) + 1) * FRAME_SIZE)
            while (outPos < frameEnd) {
                if (currentBlockRemaining == 0) {
                    if (currentBlockType == BLOCKTYPE_UNCOMPRESSED && (reader.bytePosition() and 1) != 0) {
                        reader.skipByte()
                    }
                    currentBlockType = reader.readBits(3)
                    currentBlockRemaining = (reader.readBits(16) shl 8) or reader.readBits(8)
                    if (currentBlockRemaining <= 0) {
                        throw IllegalStateException("無效的 LZX 區塊長度：$currentBlockRemaining")
                    }

                    when (currentBlockType) {
                        BLOCKTYPE_ALIGNED -> {
                            for (i in 0 until ALIGNED_NUM_ELEMENTS) {
                                alignedLen[i] = reader.readBits(3)
                            }
                            alignedTable = buildHuffmanTable(alignedLen, ALIGNED_NUM_ELEMENTS, ALIGNED_MAX_BITS)
                            readMainAndLengthTrees(reader)
                        }
                        BLOCKTYPE_VERBATIM -> {
                            readMainAndLengthTrees(reader)
                        }
                        BLOCKTYPE_UNCOMPRESSED -> {
                            intelStarted = true
                            reader.alignTo16BitWord()
                            r0 = reader.readInt32LE()
                            r1 = reader.readInt32LE()
                            r2 = reader.readInt32LE()
                        }
                        else -> throw IllegalStateException("不支援的 LZX 區塊類型：$currentBlockType")
                    }
                }

                when (currentBlockType) {
                    BLOCKTYPE_UNCOMPRESSED -> {
                        while (currentBlockRemaining > 0 && outPos < frameEnd) {
                            val b = reader.readAlignedByte()
                            window[windowPos] = b
                            windowPos = (windowPos + 1) and (windowSize - 1)
                            out[outPos++] = b
                            currentBlockRemaining--
                        }
                    }
                    BLOCKTYPE_VERBATIM, BLOCKTYPE_ALIGNED -> {
                        while (currentBlockRemaining > 0 && outPos < frameEnd) {
                            val mainSym = mainTreeTable.decode(reader)
                            if (mainSym < NUM_CHARS) {
                                val b = mainSym.toByte()
                                window[windowPos] = b
                                windowPos = (windowPos + 1) and (windowSize - 1)
                                out[outPos++] = b
                                currentBlockRemaining--
                            } else {
                                val sym = mainSym - NUM_CHARS
                                var matchLen = sym and NUM_PRIMARY_LENGTHS
                                if (matchLen == NUM_PRIMARY_LENGTHS) {
                                    matchLen += lengthTreeTable.decode(reader)
                                }
                                matchLen += MIN_MATCH

                                val posSlot = sym shr 3
                                val matchOffset = when (posSlot) {
                                    0 -> r0
                                    1 -> {
                                        val tmp = r1
                                        r1 = r0
                                        r0 = tmp
                                        tmp
                                    }
                                    2 -> {
                                        val tmp = r2
                                        r2 = r0
                                        r0 = tmp
                                        tmp
                                    }
                                    else -> {
                                        val extra = EXTRA_BITS[posSlot]
                                        val formatted = POSITION_BASE[posSlot] - 2
                                        val offset = if (currentBlockType == BLOCKTYPE_ALIGNED && extra >= 3) {
                                            val verbatim = reader.readBits(extra - 3) shl 3
                                            val aligned = alignedTable.decode(reader)
                                            formatted + verbatim + aligned
                                        } else if (extra > 0) {
                                            formatted + reader.readBits(extra)
                                        } else {
                                            formatted
                                        }
                                        r2 = r1
                                        r1 = r0
                                        r0 = offset
                                        offset
                                    }
                                }

                                var copySrc = (windowPos - matchOffset) and (windowSize - 1)
                                var run = matchLen
                                while (run > 0) {
                                    val byteVal = window[copySrc]
                                    window[windowPos] = byteVal
                                    copySrc = (copySrc + 1) and (windowSize - 1)
                                    windowPos = (windowPos + 1) and (windowSize - 1)
                                    if (outPos < expectedOutSize) {
                                        out[outPos++] = byteVal
                                    }
                                    run--
                                }
                                currentBlockRemaining -= matchLen
                                if (currentBlockRemaining < 0) {
                                    throw IllegalStateException("LZX 區塊長度溢位：$currentBlockRemaining")
                                }
                            }
                        }
                    }
                }
            }
            // End of 32 KB frame: discard 0..15 padding bits to next 16-bit word boundary.
            // For BLOCKTYPE_UNCOMPRESSED, bitsLeft is 0 so this is a safe no-op.
            if (outPos < expectedOutSize) {
                reader.alignFrameEndTo16BitWord()
            }
        }

        // Apply Intel E8 reverse call translation per 32 KB frame.
        var frameOff = 0
        while (frameOff < expectedOutSize) {
            val frameLen = min(FRAME_SIZE, expectedOutSize - frameOff)
            if (framesRead < 32768 && intelStarted && intelFileSize != 0 && frameLen > 10) {
                applyIntelE8(out, frameOff, frameLen)
            }
            framesRead++
            intelCurPos += frameLen
            frameOff += frameLen
        }

        return out
    }

    private fun readMainAndLengthTrees(reader: BitReader) {
        readLengths(reader, mainTreeLen, 0, NUM_CHARS)
        readLengths(reader, mainTreeLen, NUM_CHARS, mainTreeElements)
        mainTreeTable = buildHuffmanTable(mainTreeLen, mainTreeElements, MAIN_MAX_BITS)
        if (mainTreeLen[0xE8] != 0) {
            intelStarted = true
        }
        readLengths(reader, lengthTreeLen, 0, LENGTH_NUM_ELEMENTS)
        lengthTreeTable = buildHuffmanTable(lengthTreeLen, LENGTH_NUM_ELEMENTS, LENGTH_MAX_BITS)
    }

    private fun readLengths(reader: BitReader, lens: IntArray, first: Int, last: Int) {
        for (i in 0 until PRETREE_NUM_ELEMENTS) {
            pretreeLen[i] = reader.readBits(4)
        }
        pretreeTable = buildHuffmanTable(pretreeLen, PRETREE_NUM_ELEMENTS, PRETREE_MAX_BITS)

        var x = first
        while (x < last) {
            val z = pretreeTable.decode(reader)
            when (z) {
                17 -> {
                    val count = min(reader.readBits(4) + 4, last - x)
                    for (i in 0 until count) {
                        lens[x++] = 0
                    }
                }
                18 -> {
                    val count = min(reader.readBits(5) + 20, last - x)
                    for (i in 0 until count) {
                        lens[x++] = 0
                    }
                }
                19 -> {
                    val count = min(reader.readBits(1) + 4, last - x)
                    val delta = pretreeTable.decode(reader)
                    val value = (lens[x] - delta + 17) % 17
                    for (i in 0 until count) {
                        lens[x++] = value
                    }
                }
                else -> {
                    lens[x] = (lens[x] - z + 17) % 17
                    x++
                }
            }
        }
    }

    private fun applyIntelE8(buf: ByteArray, offset: Int, frameLen: Int) {
        val end = offset + frameLen - 10
        var i = offset
        var curPos = intelCurPos
        val fileSize = intelFileSize
        while (i <= end) {
            if ((buf[i].toInt() and 0xFF) == 0xE8) {
                val absOff = (buf[i + 1].toInt() and 0xFF) or
                    ((buf[i + 2].toInt() and 0xFF) shl 8) or
                    ((buf[i + 3].toInt() and 0xFF) shl 16) or
                    (buf[i + 4].toInt() shl 24)
                if (absOff >= -curPos && absOff < fileSize) {
                    val relOff = if (absOff >= 0) absOff - curPos else absOff + fileSize
                    buf[i + 1] = (relOff and 0xFF).toByte()
                    buf[i + 2] = ((relOff ushr 8) and 0xFF).toByte()
                    buf[i + 3] = ((relOff ushr 16) and 0xFF).toByte()
                    buf[i + 4] = ((relOff ushr 24) and 0xFF).toByte()
                }
                i += 5
                curPos += 5
            } else {
                i++
                curPos++
            }
        }
    }

    private class BitReader(private val data: ByteArray) {
        private var pos = 0
        private var bitBuf = 0
        private var bitsLeft = 0

        fun ensureBits(n: Int) {
            while (bitsLeft < n) {
                val b0 = if (pos < data.size) data[pos++].toInt() and 0xFF else 0
                val b1 = if (pos < data.size) data[pos++].toInt() and 0xFF else 0
                val word = b0 or (b1 shl 8)
                bitBuf = bitBuf or (word shl (16 - bitsLeft))
                bitsLeft += 16
            }
        }

        fun peekBits(n: Int): Int {
            if (n == 0) return 0
            ensureBits(n)
            return bitBuf ushr (32 - n)
        }

        fun removeBits(n: Int) {
            if (n == 0) return
            bitBuf = bitBuf shl n
            bitsLeft -= n
        }

        fun readBits(n: Int): Int {
            if (n == 0) return 0
            val v = peekBits(n)
            removeBits(n)
            return v
        }

        fun alignTo16BitWord() {
            ensureBits(16)
            if (bitsLeft > 16) {
                pos -= 2
            }
            bitBuf = 0
            bitsLeft = 0
        }

        fun alignFrameEndTo16BitWord() {
            val rem = bitsLeft and 15
            if (rem != 0) {
                removeBits(rem)
            }
        }

        fun bytePosition(): Int = pos

        fun skipByte() {
            if (pos < data.size) pos++
        }

        fun readAlignedByte(): Byte {
            return if (pos < data.size) data[pos++] else 0
        }

        fun readInt32LE(): Int {
            val b0 = if (pos < data.size) data[pos++].toInt() and 0xFF else 0
            val b1 = if (pos < data.size) data[pos++].toInt() and 0xFF else 0
            val b2 = if (pos < data.size) data[pos++].toInt() and 0xFF else 0
            val b3 = if (pos < data.size) data[pos++].toInt() and 0xFF else 0
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }
    }

    private class HuffmanTable(
        private val table: IntArray,
        private val maxBits: Int,
        private val lengths: IntArray = IntArray(0),
        private val left: IntArray = IntArray(0),
        private val right: IntArray = IntArray(0),
        private val numSyms: Int = 0,
    ) {
        fun decode(reader: BitReader): Int {
            val idx = reader.peekBits(TABLE_BITS)
            val entry = table[idx]
            if (entry in 0 until numSyms) {
                reader.removeBits(lengths[entry])
                return entry
            }
            if (entry == Int.MIN_VALUE) {
                throw IllegalStateException("LZX Huffman 查表遇到未定義碼字")
            }
            // Fallback traversal for codes longer than TABLE_BITS (12 bits).
            var node = entry
            var bitsRead = TABLE_BITS
            reader.removeBits(TABLE_BITS)
            while (node < 0 || node >= numSyms) {
                if (node == Int.MIN_VALUE) {
                    throw IllegalStateException("LZX Huffman 樹走訪遇到未定義節點")
                }
                val bit = reader.readBits(1)
                val treeIdx = -node - 1
                node = if (bit != 0) right[treeIdx] else left[treeIdx]
                bitsRead++
                if (bitsRead > maxBits + 2) {
                    throw IllegalStateException("LZX Huffman 解碼錯誤")
                }
            }
            return node
        }
    }

    private fun buildHuffmanTable(lengths: IntArray, numSyms: Int, maxBits: Int): HuffmanTable {
        val tableSize = 1 shl TABLE_BITS
        val table = IntArray(tableSize) { Int.MIN_VALUE }
        val maxNodes = numSyms * 2 + 16
        val left = IntArray(maxNodes) { Int.MIN_VALUE }
        val right = IntArray(maxNodes) { Int.MIN_VALUE }
        var nextNode = numSyms

        var pos = 0
        var bitNum = 1
        var bitMask = 1 shl (TABLE_BITS - 1)

        while (bitNum <= TABLE_BITS) {
            for (sym in 0 until numSyms) {
                if (lengths[sym] == bitNum) {
                    val leaf = pos
                    pos += bitMask
                    if (pos > tableSize) {
                        throw IllegalStateException("LZX Huffman 編碼表溢位")
                    }
                    for (fill in leaf until pos) {
                        table[fill] = sym
                    }
                }
            }
            bitMask = bitMask ushr 1
            bitNum++
        }

        if (pos != tableSize) {
            pos = pos shl (16 - TABLE_BITS)
            var bit = TABLE_BITS + 1
            while (bit <= 16) {
                val shift = 16 - bit
                for (sym in 0 until numSyms) {
                    if (lengths[sym] == bit) {
                        val leaf = pos ushr shift
                        var root = table[leaf ushr (bit - TABLE_BITS)]
                        if (root == Int.MIN_VALUE) {
                            val treeIdx = nextNode++
                            root = -treeIdx - 1
                            table[leaf ushr (bit - TABLE_BITS)] = root
                        }
                        var curTree = -root - 1
                        var fillMask = 1 shl (bit - TABLE_BITS - 1)
                        while (fillMask > 0) {
                            val isRight = (leaf and fillMask) != 0
                            val nextVal = if (isRight) right[curTree] else left[curTree]
                            if (fillMask == 1) {
                                if (isRight) right[curTree] = sym else left[curTree] = sym
                            } else {
                                if (nextVal == Int.MIN_VALUE) {
                                    val allocated = nextNode++
                                    val childRef = -allocated - 1
                                    if (isRight) right[curTree] = childRef else left[curTree] = childRef
                                    curTree = allocated
                                } else {
                                    curTree = -nextVal - 1
                                }
                            }
                            fillMask = fillMask ushr 1
                        }
                        pos += 1 shl (16 - bit)
                    }
                }
                bit++
            }
        }

        return HuffmanTable(
            table = table,
            maxBits = maxBits,
            lengths = lengths.copyOf(numSyms),
            left = left,
            right = right,
            numSyms = numSyms,
        )
    }

    companion object {
        const val FRAME_SIZE = 32768
        private const val MIN_MATCH = 2
        private const val NUM_CHARS = 256
        private const val NUM_PRIMARY_LENGTHS = 7
        private const val LENGTH_NUM_ELEMENTS = 249
        private const val PRETREE_NUM_ELEMENTS = 20
        private const val ALIGNED_NUM_ELEMENTS = 8

        private const val BLOCKTYPE_VERBATIM = 1
        private const val BLOCKTYPE_ALIGNED = 2
        private const val BLOCKTYPE_UNCOMPRESSED = 3

        private const val TABLE_BITS = 12
        private const val PRETREE_MAX_BITS = 16
        private const val MAIN_MAX_BITS = 16
        private const val LENGTH_MAX_BITS = 16
        private const val ALIGNED_MAX_BITS = 8

        private val EXTRA_BITS = IntArray(51) { slot ->
            when {
                slot < 4 -> 0
                else -> min((slot / 2) - 1, 17)
            }
        }

        private val POSITION_BASE = IntArray(51).apply {
            this[0] = 0
            for (i in 1 until 51) {
                this[i] = this[i - 1] + (1 shl EXTRA_BITS[i - 1])
            }
        }
    }
}
