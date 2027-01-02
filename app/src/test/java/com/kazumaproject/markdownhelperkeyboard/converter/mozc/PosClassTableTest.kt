package com.kazumaproject.markdownhelperkeyboard.converter.mozc

import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

class PosClassTableTest {

    @Test
    fun readsBundledPosClassTableAndMatchesExpectedSemantics() {
        val table = FileInputStream(asset("mozc/pos_class_table.dat")).use {
            PosClassTableReader().read(it)
        }

        assertEquals(2672, table.size)

        // ID 16: 副詞,助詞類接続 must NOT be misclassified as PARTICLE or FUNC.
        val advFlags = table.flagsFor(16)
        assertEquals(0L, advFlags and PosClassFlags.PARTICLE)
        assertEquals(0L, advFlags and PosClassFlags.FUNC)

        // ID 370: 助詞,格助詞,一般,*,*,*,で
        val deFlags = table.flagsFor(370)
        assertTrue((deFlags and PosClassFlags.PARTICLE) != 0L)
        assertTrue((deFlags and PosClassFlags.CASE_PARTICLE) != 0L)
        assertTrue((deFlags and PosClassFlags.FUNC) != 0L)

        val binding = asset("id.def").readLines().filter {
            it.substringAfter(' ').startsWith("助詞,係助詞,")
        }.map { it.substringBefore(' ').toInt() }
        assertTrue(binding.isNotEmpty())
        assertEquals(binding.sorted(), (0 until table.size).filter {
            table.flagsFor(it) and PosClassFlags.BINDING_PARTICLE != 0L
        })

        // ID 178: 助動詞,*,*,*,特殊・デス,基本形,デス
        val desuKataFlags = table.flagsFor(178)
        assertTrue((desuKataFlags and PosClassFlags.AUXILIARY_VERB) != 0L)
        assertTrue((desuKataFlags and PosClassFlags.COPULA_DESU_DA) != 0L)
        assertTrue((desuKataFlags and PosClassFlags.ALIEN_FUNC) != 0L)

        // ID 686 (着る) and ID 2127 (筈) have shifted IPADIC baselines >= 3800,
        // while ID 172 (です) has low incoming baseline <= 600.
        assertTrue(
            "expected baseline(686)>=3800, got ${table.baselineInCostFor(686)}",
            table.baselineInCostFor(686) >= 3800,
        )
        assertTrue(
            "expected baseline(2127)>=3800, got ${table.baselineInCostFor(2127)}",
            table.baselineInCostFor(2127) >= 3800,
        )
        assertTrue(
            "expected baseline(172)<=600, got ${table.baselineInCostFor(172)}",
            table.baselineInCostFor(172) <= 600,
        )

        // Out-of-range IDs return safe zeros.
        assertEquals(PosClassFlags.NONE, table.flagsFor(-1))
        assertEquals(PosClassFlags.NONE, table.flagsFor(table.size))
        assertEquals(PosClassFlags.NONE, table.flagsFor(Int.MAX_VALUE))
        assertEquals(0, table.baselineInCostFor(-1))
        assertEquals(0, table.baselineInCostFor(table.size))
        assertEquals(0, table.baselineInCostFor(Int.MAX_VALUE))
    }

    @Test
    fun bundledBaselinesUseTenthSmallestPositiveIncomingCostExcludingBos() {
        val table = asset("mozc/pos_class_table.dat").inputStream().use {
            PosClassTableReader().read(it)
        }
        val matrix = ZipFile(asset("connectionId.dat.zip")).use { zip ->
            val bytes = zip.getInputStream(zip.entries().nextElement()).use { it.readBytes() }
            ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).asShortBuffer()
        }
        assertEquals(table.size * table.size, matrix.remaining())
        val incoming = IntArray(table.size - 1)
        for (lid in 0 until table.size) {
            var count = 0
            for (rid in 1 until table.size) {
                val cost = matrix.get(rid * table.size + lid).toInt()
                if (cost > 0) incoming[count++] = cost
            }
            incoming.sort(0, count)
            val expected = if (count == 0) 0 else incoming[minOf(9, count - 1)]
            assertEquals("lid=$lid", expected, table.baselineInCostFor(lid))
        }
    }

    @Test
    fun rejectsCorruptHeadersAndPayloads() {
        val valid = asset("mozc/pos_class_table.dat").readBytes()

        val badMagic = valid.copyOf().apply { this[0] = 'X'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            PosClassTableReader().read(ByteArrayInputStream(badMagic))
        }

        val badVersion = valid.copyOf().apply { this[4] = 2 }
        assertThrows(IllegalArgumentException::class.java) {
            PosClassTableReader().read(ByteArrayInputStream(badVersion))
        }

        val truncatedHeader = valid.copyOf(8)
        assertThrows(EOFException::class.java) {
            PosClassTableReader().read(ByteArrayInputStream(truncatedHeader))
        }

        val truncatedBody = valid.copyOf(valid.size - 2)
        assertThrows(EOFException::class.java) {
            PosClassTableReader().read(ByteArrayInputStream(truncatedBody))
        }

        val trailing = ByteArrayOutputStream().apply {
            write(valid)
            write(0)
        }.toByteArray()
        assertThrows(IllegalArgumentException::class.java) {
            PosClassTableReader().read(ByteArrayInputStream(trailing))
        }
    }

    @Test
    fun preservesNegativeBaselineAndHighBitFlags() {
        val highFlag = PosClassFlags.TE_SUFFIX
        val out = ByteBuffer.allocate(12 + 10).order(ByteOrder.LITTLE_ENDIAN)
        out.put("MPCT".toByteArray(Charsets.US_ASCII))
        out.putInt(1)
        out.putInt(1)
        out.putLong(highFlag)
        out.putShort((-123).toShort())
        val parsed = PosClassTableReader().read(ByteArrayInputStream(out.array()))
        assertEquals(highFlag, parsed.flagsFor(0))
        assertEquals(-123, parsed.baselineInCostFor(0))
    }

    @Test
    fun nativeHandleLifecycleCreatesAndReleasesWithoutLeaks() {
        if (!ConverterNativeBridge.isAvailable) return

        val bundled = FileInputStream(asset("mozc/pos_class_table.dat")).use {
            PosClassTableReader().read(it)
        }
        val handle = bundled.nativeHandle
        assertNotEquals(0L, handle)
        // Idempotent getter returns the same handle.
        assertEquals(handle, bundled.nativeHandle)
        bundled.releaseNativeHandle()
        assertEquals(0L, bundled.nativeHandle)

        // Repeated create/release cycles + WeakReference cleanup check.
        val flags = longArrayOf(PosClassFlags.PARTICLE or PosClassFlags.FUNC, PosClassFlags.CONTENT_NOUN)
        val baselines = shortArrayOf(120, 900)
        var weakRef: WeakReference<PosClassTable>? = null
        for (i in 0 until 1000) {
            val t = PosClassTable(flags, baselines)
            val h = t.nativeHandle
            assertNotEquals(0L, h)
            if (i == 999) {
                weakRef = WeakReference(t)
            }
            t.releaseNativeHandle()
            assertEquals(0L, t.nativeHandle)
        }
        assertTrue("expected weakRef to be recorded", weakRef != null)
        // Released table must remain zero even if still strongly reachable or collected.
        weakRef?.get()?.let { assertEquals(0L, it.nativeHandle) }
    }

    private fun asset(path: String): File {
        val candidates = listOf(
            File("app/src/main/assets", path),
            File("src/main/assets", path),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Missing test asset: $path")
    }
}
