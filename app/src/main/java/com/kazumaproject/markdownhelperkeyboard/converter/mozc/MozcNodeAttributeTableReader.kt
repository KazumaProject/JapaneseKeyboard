package com.kazumaproject.markdownhelperkeyboard.converter.mozc

import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MozcNodeAttributeTableReader {
    fun read(inputStream: InputStream): MozcNodeAttributeTable {
        val bytes = inputStream.use { it.readBytes() }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        if (buf.remaining() < 12) throw EOFException("Truncated Mozc node attribute header")
        val magicBytes = ByteArray(4).also(buf::get)
        val magic = magicBytes.decodeToString()
        require(magic == MAGIC) { "Invalid Mozc node attribute magic: $magic" }

        val version = buf.readUInt32Checked()
        require(version == VERSION) { "Unsupported Mozc node attribute version: $version" }
        val size = buf.readUInt32Checked()
        require(size > 0) { "Mozc node attribute table must not be empty" }

        if (buf.remaining().toLong() < size.toLong() * 4L) {
            throw EOFException("Unexpected EOF while reading Mozc node attribute table")
        }
        val attributes = IntArray(size) { buf.readUInt32Checked() }
        if (buf.hasRemaining()) {
            throw IllegalArgumentException("Unexpected trailing bytes in Mozc node attribute table")
        }
        return MozcNodeAttributeTable(attributes)
    }

    private fun ByteBuffer.readUInt32Checked(): Int {
        if (remaining() < 4) throw EOFException("Unexpected EOF while reading UInt32")
        val value = int.toLong() and 0xFFFF_FFFFL
        require(value <= Int.MAX_VALUE) { "UInt32 value is too large for runtime arrays: $value" }
        return value.toInt()
    }

    private companion object {
        const val MAGIC = "MNAT"
        const val VERSION = 1
    }
}
