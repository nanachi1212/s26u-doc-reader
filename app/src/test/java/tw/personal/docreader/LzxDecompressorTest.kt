package tw.personal.docreader

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.personal.docreader.chm.LzxDecompressor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LzxDecompressorTest {

    @Test
    fun `decompresses synthetic lzx type-3 uncompressed block with 16-bit alignment`() {
        val payload = "Hello LZX Type 3 Uncompressed Block!".toByteArray(Charsets.UTF_8)
        // Header: 1 bit intel=0, 3 bits blockType=3, 24 bits blockLen = 28 bits total.
        // Stored MSB-first across 2 16-bit LE words -> 4 bits padding before R0,R1,R2.
        val bw = BitWriterLE16()
        bw.writeBits(0, 1) // no intel E8
        bw.writeBits(3, 3) // blockType = 3 (uncompressed)
        bw.writeBits(payload.size, 24)
        bw.alignTo16BitWord()
        bw.writeInt32LE(1)
        bw.writeInt32LE(1)
        bw.writeInt32LE(1)
        bw.writeBytes(payload)
        if (payload.size % 2 != 0) bw.writeByte(0)

        val out = LzxDecompressor(15).decompress(bw.toByteArray(), payload.size)
        assertArrayEquals(payload, out)
    }

    @Test
    fun `decompresses synthetic lzx type-1 verbatim huffman literals and lz77 match`() {
        // Build a Type-1 block outputting "ABABABAB" (8 bytes):
        // Emit literals 'A' (65) and 'B' (66), then match length=6, posSlot=0 (offset=R0? Wait: R0=1 so offset=1 gives "ABBBB...",
        // better: use posSlot=3 (posBase=3 -> offset=3-2=1? No! posSlot=4 has extra=1, posBase=4 -> offset=(4-2)+0=2 -> repeats "AB"!).
        val mainLen = IntArray(256 + 30 * 8)
        // Give 4 symbols code length 2 so complete canonical Huffman tree (4 * 2^-2 = 1):
        // 'A' (65), 'B' (66), match slot 4 lenHeader 4 -> 256 + (4 shl 3) + 4 = 292 (len=4+2=6, slot=4 -> offset=2+0=2).
        // Plus dummy symbol 0 so total=4 symbols of length 2.
        mainLen[0] = 2
        mainLen[65] = 2
        mainLen[66] = 2
        mainLen[292] = 2

        val lengthLen = IntArray(249) // unused since lenHeader < 7, keep valid complete tree of 4 symbols (len 2)
        lengthLen[0] = 2
        lengthLen[1] = 2
        lengthLen[2] = 2
        lengthLen[3] = 2

        val bw = BitWriterLE16()
        bw.writeBits(0, 1) // no intel E8
        bw.writeBits(1, 3) // blockType = 1 (verbatim)
        bw.writeBits(8, 24) // blockLen = 8 bytes ("ABABABAB")

        // Write mainTree[0..256) then mainTree[256..496)
        writeLzxLengths(bw, mainLen, 0, 256)
        writeLzxLengths(bw, mainLen, 256, mainLen.size)
        writeLzxLengths(bw, lengthLen, 0, lengthLen.size)

        // Canonical 2-bit codes sorted by symbol: 0->00, 65('A')->01, 66('B')->10, 292->11
        bw.writeBits(0b01, 2) // 'A'
        bw.writeBits(0b10, 2) // 'B'
        bw.writeBits(0b11, 2) // match len=6, posSlot=4
        bw.writeBits(0, 1)    // 1 extra bit for posSlot=4 -> offset = (4 - 2) + 0 = 2

        val out = LzxDecompressor(15).decompress(bw.toByteArray(), 8)
        assertEquals("ABABABAB", String(out, Charsets.US_ASCII))
    }

    @Test
    fun `applies intel e8 reverse call translation on uncompressed frame`() {
        val rawFrame = ByteArray(32)
        // Place 0xE8 at index 2 with absOff = 100 -> curPos=2, relOff = 100 - 2 = 98
        rawFrame[2] = 0xE8.toByte()
        ByteBuffer.wrap(rawFrame, 3, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(100)

        val bw = BitWriterLE16()
        bw.writeBits(1, 1) // intel E8 present
        bw.writeBits(0, 16) // intelFileSize high
        bw.writeBits(1000, 16) // intelFileSize low
        bw.writeBits(3, 3) // blockType = 3
        bw.writeBits(rawFrame.size, 24)
        bw.alignTo16BitWord()
        bw.writeInt32LE(1)
        bw.writeInt32LE(1)
        bw.writeInt32LE(1)
        bw.writeBytes(rawFrame)

        val out = LzxDecompressor(15).decompress(bw.toByteArray(), rawFrame.size)
        val translatedRel = ByteBuffer.wrap(out, 3, 4).order(ByteOrder.LITTLE_ENDIAN).int
        assertEquals(98, translatedRel)
        assertTrue(out[2] == 0xE8.toByte())
    }

    @Test
    fun `aligns bitstream to 16-bit word at 32kb frame boundary inside a single verbatim block`() {
        val totalOut = 65536

        // windowBits = 16 -> 32 position slots -> 256 + 32*8 = 512 main symbols
        val mainLen = IntArray(256 + 32 * 8)
        // 292 = 256 + (4 shl 3) + 4 -> matchLen = 4 + 2 = 6, posSlot = 4 -> offset = 2 + extra(1)
        mainLen[0] = 2
        mainLen[65] = 2
        mainLen[66] = 2
        mainLen[292] = 2

        val lengthLen = IntArray(249)
        lengthLen[0] = 2
        lengthLen[1] = 2
        lengthLen[2] = 2
        lengthLen[3] = 2

        val bw = BitWriterLE16()
        bw.writeBits(0, 1) // no intel E8
        bw.writeBits(1, 3) // Block #1: Verbatim
        bw.writeBits(totalOut, 24) // Single 64 KB block spanning two 32 KB frames
        writeLzxLengths(bw, mainLen, 0, 256)
        writeLzxLengths(bw, mainLen, 256, mainLen.size)
        writeLzxLengths(bw, lengthLen, 0, lengthLen.size)

        // Frame 0 (32768 bytes): ends at an unaligned bit boundary inside a 16-bit word
        repeat(32768) {
            bw.writeBits(0b01, 2) // 'A'
        }
        assertTrue("Frame 0 should end unaligned for this test", bw.bitOffsetInWord() != 0)
        bw.alignTo16BitWord()

        // Frame 1 (32768 bytes): continues inside the SAME Verbatim block without re-reading block header
        bw.writeBits(0b01, 2) // 'A'
        bw.writeBits(0b10, 2) // 'B'
        bw.writeBits(0b11, 2) // match len=6, posSlot=4
        bw.writeBits(0, 1)    // extra bit=0 -> offset = (4 - 2) + 0 = 2 ("ABABAB")
        repeat(32768 - 8) {
            bw.writeBits(0b10, 2) // 'B'
        }

        val out = LzxDecompressor(16).decompress(bw.toByteArray(), totalOut)
        assertEquals(totalOut, out.size)
        for (i in 0 until 32768) {
            assertEquals("Frame 0 mismatch at $i", 'A'.code.toByte(), out[i])
        }
        assertEquals("ABABABAB", String(out, 32768, 8, Charsets.US_ASCII))
        for (i in 32776 until totalOut) {
            assertEquals("Frame 1 mismatch at $i", 'B'.code.toByte(), out[i])
        }
    }

    @Test
    fun `rejects zero-length lzx block without infinite loop`() {
        val bw = BitWriterLE16()
        bw.writeBits(0, 1) // no intel E8
        bw.writeBits(1, 3) // blockType = 1 (verbatim)
        bw.writeBits(0, 24) // invalid blockLen = 0
        assertThrows(IllegalStateException::class.java) {
            LzxDecompressor(15).decompress(bw.toByteArray(), 32)
        }
    }

    private fun writeLzxLengths(bw: BitWriterLE16, lens: IntArray, first: Int, last: Int) {
        // Pretree with 4 symbols of length 2: 0->00, 15->01, 17->10, 18->11.
        // In LZX, newLen = (oldLen - z + 17) % 17; from oldLen=0 to newLen=2 requires z=15.
        for (s in 0 until 20) {
            val l = if (s in setOf(0, 15, 17, 18)) 2 else 0
            bw.writeBits(l, 4)
        }
        var x = first
        while (x < last) {
            if (lens[x] == 0) {
                var zeroRun = 0
                while (x + zeroRun < last && lens[x + zeroRun] == 0 && zeroRun < 51) {
                    zeroRun++
                }
                when {
                    zeroRun >= 20 -> {
                        bw.writeBits(0b11, 2) // pretree sym 18
                        bw.writeBits(zeroRun - 20, 5)
                        x += zeroRun
                    }
                    zeroRun >= 4 -> {
                        bw.writeBits(0b10, 2) // pretree sym 17
                        bw.writeBits(zeroRun - 4, 4)
                        x += zeroRun
                    }
                    else -> {
                        bw.writeBits(0b00, 2) // pretree sym 0 (len=0)
                        x++
                    }
                }
            } else if (lens[x] == 2) {
                bw.writeBits(0b01, 2) // pretree sym 15 -> (0 - 15 + 17) % 17 = 2
                x++
            } else if (lens[x] == 1) {
                // For lengthLen (0->1): encode 1 via z=16? Better: reuse 2-bit symbols for lengthLen too.
                throw IllegalStateException("Use length 2 in synthetic test trees")
            }
        }
    }

    private class BitWriterLE16 {
        private val out = ByteArrayOutputStream()
        private var bitBuf = 0
        private var bitCount = 0

        fun writeBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                val bit = (value ushr i) and 1
                bitBuf = (bitBuf shl 1) or bit
                bitCount++
                if (bitCount == 16) {
                    out.write(bitBuf and 0xFF)
                    out.write((bitBuf ushr 8) and 0xFF)
                    bitBuf = 0
                    bitCount = 0
                }
            }
        }

        fun bitOffsetInWord(): Int = bitCount

        fun alignTo16BitWord() {
            if (bitCount > 0) {
                val pad = 16 - bitCount
                writeBits(0, pad)
            }
        }

        fun writeInt32LE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }

        fun writeByte(b: Int) = out.write(b and 0xFF)
        fun writeBytes(bytes: ByteArray) = out.write(bytes)

        fun toByteArray(): ByteArray {
            alignTo16BitWord()
            return out.toByteArray()
        }
    }
}
