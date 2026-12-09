package com.kazumaproject.markdownhelperkeyboard.converter.mozc

import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MozcSegmenterDataReader {
    fun read(inputStream: InputStream): MozcSegmenterData {
        val bytes = inputStream.use { it.readBytes() }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        if (buf.remaining() < 32) throw EOFException("Truncated Mozc segmenter header")
        val magicBytes = ByteArray(4).also(buf::get)
        val magic = magicBytes.decodeToString()
        require(magic == MAGIC) { "Invalid Mozc segmenter magic: $magic" }

        val version = buf.readUInt32Checked()
        require(version == VERSION) { "Unsupported Mozc segmenter version: $version" }

        val lNumElements = buf.readUInt32Checked()
        val rNumElements = buf.readUInt32Checked()
        val lTableSize = buf.readUInt32Checked()
        val rTableSize = buf.readUInt32Checked()
        val bitArraySize = buf.readUInt32Checked()
        val boundaryDataSize = buf.readUInt32Checked()

        require(lNumElements > 0) { "lNumElements must be positive" }
        require(rNumElements > 0) { "rNumElements must be positive" }
        require(lTableSize > 0) { "lTableSize must be positive" }
        require(rTableSize > 0) { "rTableSize must be positive" }
        require(bitArraySize > 0) { "bitArraySize must be positive" }
        require(boundaryDataSize > 0) { "boundaryDataSize must be positive" }

        val expectedBytes = lTableSize.toLong() * 2L +
            rTableSize.toLong() * 2L +
            bitArraySize.toLong() +
            boundaryDataSize.toLong() * 2L
        if (buf.remaining().toLong() < expectedBytes) {
            throw EOFException("Unexpected EOF while reading Mozc segmenter data")
        }

        val lTable = IntArray(lTableSize) { buf.short.toInt() and 0xFFFF }
        val rTable = IntArray(rTableSize) { buf.short.toInt() and 0xFFFF }
        val bitArrayData = ByteArray(bitArraySize).also(buf::get)
        val boundaryData = IntArray(boundaryDataSize) { buf.short.toInt() and 0xFFFF }

        require(lTable.all { it in 0 until lNumElements }) { "lTable contains an out-of-range compressed id" }
        require(rTable.all { it in 0 until rNumElements }) { "rTable contains an out-of-range compressed id" }
        require(lNumElements.toLong() * rNumElements.toLong() <= bitArrayData.size.toLong() * 8L) {
            "bitArrayData is too small for compressed matrix"
        }

        if (buf.hasRemaining()) {
            throw IllegalArgumentException("Unexpected trailing bytes in Mozc segmenter data")
        }

        return MozcSegmenterData(
            lNumElements = lNumElements,
            rNumElements = rNumElements,
            lTable = lTable,
            rTable = rTable,
            bitArrayData = bitArrayData,
            boundaryData = boundaryData,
        )
    }

    private fun ByteBuffer.readUInt32Checked(): Int {
        if (remaining() < 4) throw EOFException("Unexpected EOF while reading UInt32")
        val value = int.toLong() and 0xFFFF_FFFFL
        require(value <= Int.MAX_VALUE) { "UInt32 value is too large for runtime arrays: $value" }
        return value.toInt()
    }

    private companion object {
        const val MAGIC = "MSGM"
        const val VERSION = 1
    }
}
