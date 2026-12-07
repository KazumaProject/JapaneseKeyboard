package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

class MappedDictionaryAssetCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val path = "english/reading.compact"
    private val bytes = "Dictionary \u0000 \uffff 日本語".repeat(2048).toByteArray()

    @Test fun extractsVerifiedBytesOnceAndReusesReadOnlyFile() {
        val opens = AtomicInteger()
        val cache = cache(temp.newFolder(), bytes, opens)
        val file = cache.fileFor(path)
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(hash(bytes), file.name)
        assertEquals(file, cache.fileFor(path))
        assertEquals(1, opens.get())
    }

    @Test fun changedDictionaryReplacesOldCopyWithoutKeepingOldVersions() {
        val directory = temp.newFolder()
        val old = cache(directory, bytes).fileFor(path)
        val updated = bytes + byteArrayOf(1)
        val file = cache(directory, updated).fileFor(path)
        assertFalse(old.exists())
        assertArrayEquals(updated, file.readBytes())
        assertEquals(2, directory.listFiles()!!.size) // Current copy and process lock.
    }

    @Test fun truncatedExistingCopyIsRebuilt() {
        val cache = cache(temp.newFolder(), bytes)
        val file = cache.fileFor(path)
        assertTrue(file.setWritable(true))
        file.writeBytes(byteArrayOf(0))
        assertArrayEquals(bytes, cache.fileFor(path).readBytes())
    }

    @Test fun damagedStreamLeavesNoPartialDictionaryAndCanBeRetried() {
        val directory = temp.newFolder()
        val compressed = compress(bytes)
        var damaged = true
        val cache = MappedDictionaryAssetCache(directory, manifest(bytes)) {
            ByteArrayInputStream(if (damaged) compressed.copyOf(compressed.size - 8) else compressed)
        }
        assertThrows(IOException::class.java) { cache.fileFor(path) }
        assertEquals(listOf(".lock"), directory.listFiles()!!.map { it.name })
        damaged = false
        assertArrayEquals(bytes, cache.fileFor(path).readBytes())
    }

    @Test fun wrongChecksumAndOversizedOutputAreRejected() {
        for (metadata in listOf(manifest(bytes, digest = "0".repeat(64)), manifest(bytes, size = bytes.size - 1))) {
            val directory = temp.newFolder()
            val cache = MappedDictionaryAssetCache(directory, metadata) { ByteArrayInputStream(compress(bytes)) }
            assertThrows(IOException::class.java) { cache.fileFor(path) }
            assertThrows(IOException::class.java) { cache.readBytes(path) }
            assertFalse(File(directory, hash(bytes)).exists())
        }
    }

    @Test fun memoryFallbackWorksWhenCacheDirectoryCannotBeWritten() {
        val cache = cache(temp.newFile(), bytes)
        assertThrows(IOException::class.java) { cache.fileFor(path) }
        assertArrayEquals(bytes, cache.readBytes(path))
    }

    @Test fun concurrentReadersAndCacheInstancesPublishOnlyOneCopy() {
        val directory = temp.newFolder()
        val opens = AtomicInteger()
        val caches = List(4) { cache(directory, bytes, opens) }
        val executor = Executors.newFixedThreadPool(4)
        try {
            val results = caches.map { cache -> executor.submit<File> { cache.fileFor(path) } }
                .map { it.get(30, TimeUnit.SECONDS) }
            assertEquals(1, results.toSet().size)
            assertEquals(1, opens.get())
            assertArrayEquals(bytes, results.first().readBytes())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun englishCacheCanPublishWhileTheCoreDictionaryIsBeingPrepared() {
        val corePath = "system/system.compact.kdict"
        val coreBytes = byteArrayOf(1, 2, 3)
        val metadata = JsonParser.parseString(manifest(bytes)).asJsonObject
        metadata.getAsJsonObject("assets").add(corePath, JsonObject().apply {
            addProperty("size", coreBytes.size)
            addProperty("sha256", hash(coreBytes))
        })
        val coreCompressed = compress(coreBytes)
        val englishCompressed = compress(bytes)
        val coreStarted = CountDownLatch(1)
        val finishCore = CountDownLatch(1)
        val cache = MappedDictionaryAssetCache(temp.newFolder(), metadata.toString()) { name ->
            if (name == "$corePath.xz") {
                coreStarted.countDown()
                check(finishCore.await(10, TimeUnit.SECONDS))
                ByteArrayInputStream(coreCompressed)
            } else {
                check(name == "$path.xz")
                ByteArrayInputStream(englishCompressed)
            }
        }
        val executor = Executors.newFixedThreadPool(2)
        try {
            val core = executor.submit<File> { cache.fileFor(corePath) }
            assertTrue(coreStarted.await(5, TimeUnit.SECONDS))
            val english = executor.submit<File> { cache.fileFor(path) }
            assertArrayEquals(bytes, english.get(5, TimeUnit.SECONDS).readBytes())
            finishCore.countDown()
            assertArrayEquals(coreBytes, core.get(5, TimeUnit.SECONDS).readBytes())
        } finally {
            finishCore.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun multipleEnglishAssetsCanExtractConcurrently() {
        val secondPath = "english/word.compact"
        val secondBytes = "Second English asset".repeat(512).toByteArray()
        val metadata = JsonParser.parseString(manifest(bytes)).asJsonObject
        metadata.getAsJsonObject("assets").add(secondPath, JsonObject().apply {
            addProperty("size", secondBytes.size)
            addProperty("sha256", hash(secondBytes))
        })
        val firstCompressed = compress(bytes)
        val secondCompressed = compress(secondBytes)
        val firstStarted = CountDownLatch(1)
        val finishFirst = CountDownLatch(1)
        val cache = MappedDictionaryAssetCache(temp.newFolder(), metadata.toString()) { name ->
            when (name) {
                "$path.xz" -> {
                    firstStarted.countDown()
                    check(finishFirst.await(10, TimeUnit.SECONDS))
                    ByteArrayInputStream(firstCompressed)
                }
                "$secondPath.xz" -> ByteArrayInputStream(secondCompressed)
                else -> error("Unexpected asset: $name")
            }
        }
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit<File> { cache.fileFor(path) }
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
            val second = executor.submit<File> { cache.fileFor(secondPath) }
            assertArrayEquals(secondBytes, second.get(5, TimeUnit.SECONDS).readBytes())
            finishFirst.countDown()
            assertArrayEquals(bytes, first.get(5, TimeUnit.SECONDS).readBytes())
        } finally {
            finishFirst.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun staleCleanupPreservesLockedTemporaryFileAndDeletesUnlockedOrphan() {
        val directory = temp.newFolder()
        val lockedForeignTmp = File(directory, "dictionary-foreign-active.tmp")
        val orphanedTmp = File(directory, "dictionary-orphaned.tmp").apply { writeBytes(byteArrayOf(7, 8, 9)) }

        RandomAccessFile(lockedForeignTmp, "rw").use { raf ->
            raf.channel.lock().use {
                val file = cache(directory, bytes).fileFor(path)
                assertArrayEquals(bytes, file.readBytes())
                assertTrue("Locked temp file from another writer must not be deleted", lockedForeignTmp.exists())
                assertFalse("Unlocked orphan temp file should be cleaned up", orphanedTmp.exists())
            }
        }

        // Once the external lock is released, a subsequent stale cleanup removes the orphan.
        val updated = bytes + byteArrayOf(2)
        val file = cache(directory, updated).fileFor(path)
        assertArrayEquals(updated, file.readBytes())
        assertFalse("Released orphan temp file should be cleaned up", lockedForeignTmp.exists())
    }

    @Test fun staleCleanupDeletesReadOnlyOrphanedTemporaryFile() {
        val directory = temp.newFolder()
        val readOnlyOrphan = File(directory, "dictionary-readonly-orphan.tmp").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
            assertTrue(setReadOnly())
        }

        val file = cache(directory, bytes).fileFor(path)
        assertArrayEquals(bytes, file.readBytes())
        assertFalse(
            "Read-only orphan temp file left after crash before rename must be cleaned up",
            readOnlyOrphan.exists(),
        )
    }

    @Test fun openingCachedCoreDictionaryFirstDoesNotSkipEnglishOrphanCleanup() {
        val directory = temp.newFolder()
        val corePath = "system/system.compact.kdict"
        val coreBytes = byteArrayOf(1, 2, 3, 4, 5)
        val metadata = JsonParser.parseString(manifest(bytes)).asJsonObject
        metadata.getAsJsonObject("assets").add(corePath, JsonObject().apply {
            addProperty("size", coreBytes.size)
            addProperty("sha256", hash(coreBytes))
        })
        val coreCompressed = compress(coreBytes)
        val englishCompressed = compress(bytes)
        fun newCache() = MappedDictionaryAssetCache(directory, metadata.toString()) { name ->
            when (name) {
                "$corePath.xz" -> ByteArrayInputStream(coreCompressed)
                "$path.xz" -> ByteArrayInputStream(englishCompressed)
                else -> error("Unexpected asset: $name")
            }
        }

        // Warm both dictionaries into cache.
        assertArrayEquals(coreBytes, newCache().fileFor(corePath).readBytes())
        assertArrayEquals(bytes, newCache().fileFor(path).readBytes())

        // Leave a read-only orphaned English temp file and open core -> english with a fresh cache.
        val englishOrphan = File(directory, "dictionary-readonly-orphan.tmp").apply {
            writeBytes(byteArrayOf(9, 8, 7))
            assertTrue(setReadOnly())
        }
        val reopened = newCache()
        assertArrayEquals(coreBytes, reopened.fileFor(corePath).readBytes())
        assertArrayEquals(bytes, reopened.fileFor(path).readBytes())
        assertFalse(
            "Opening cached core dictionary first must not suppress English temp cleanup",
            englishOrphan.exists(),
        )
    }

    private fun cache(directory: File, data: ByteArray, opens: AtomicInteger = AtomicInteger()): MappedDictionaryAssetCache {
        val compressed = compress(data)
        return MappedDictionaryAssetCache(directory, manifest(data)) { name ->
            assertEquals("$path.xz", name)
            opens.incrementAndGet()
            ByteArrayInputStream(compressed)
        }
    }

    private fun manifest(data: ByteArray, digest: String = hash(data), size: Int = data.size): String =
        JsonObject().apply {
            addProperty("version", 1)
            add("assets", JsonObject().apply {
                add(path, JsonObject().apply {
                    addProperty("size", size)
                    addProperty("sha256", digest)
                })
            })
        }.toString()

    private fun hash(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
        .joinToString("") { "%02x".format(it) }

    private fun compress(data: ByteArray): ByteArray = ByteArrayOutputStream().also { bytes ->
        XZOutputStream(bytes, LZMA2Options(1)).use { it.write(data) }
    }.toByteArray()
}
