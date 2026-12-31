package com.kazumaproject.markdownhelperkeyboard.converter.mozc

import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PosClassTableReader {
    fun read(inputStream: InputStream): PosClassTable {
        val bytes = inputStream.use { it.readBytes() }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        if (buf.remaining() < HEADER_BYTES) throw EOFException("Truncated POS class table header")
        val magicBytes = ByteArray(4).also(buf::get)
        val magic = magicBytes.decodeToString()
        require(magic == MAGIC) { "Invalid POS class table magic: $magic" }

        val version = buf.readUInt32Checked()
        require(version == VERSION) { "Unsupported POS class table version: $version" }
        val numPosIds = buf.readUInt32Checked()
        require(numPosIds > 0) { "POS class table must not be empty" }

        val expectedRemaining = numPosIds.toLong() * (8L + 2L)
        if (buf.remaining().toLong() < expectedRemaining) {
            throw EOFException("Unexpected EOF while reading POS class table payload")
        }
        val flags = LongArray(numPosIds) { buf.long }
        val baselineInCost = ShortArray(numPosIds) { buf.short }
        if (buf.hasRemaining()) {
            throw IllegalArgumentException("Unexpected trailing bytes in POS class table")
        }
        return PosClassTable(flags, baselineInCost)
    }

    private fun ByteBuffer.readUInt32Checked(): Int {
        if (remaining() < 4) throw EOFException("Unexpected EOF while reading UInt32")
        val value = int.toLong() and 0xFFFF_FFFFL
        require(value <= Int.MAX_VALUE) { "UInt32 value is too large for runtime arrays: $value" }
        return value.toInt()
    }

    companion object {
        const val MAGIC: String = "MPCT"
        const val VERSION: Int = 1
        private const val HEADER_BYTES: Int = 12
    }
}
