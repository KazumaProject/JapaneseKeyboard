package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import org.tukaani.xz.XZInputStream

/** Private, reproducible dictionary copies used by the existing memory-mapped readers. */
internal class MappedDictionaryAssetCache(
    private val directory: File,
    manifest: String,
    private val openAsset: (String) -> InputStream,
) {
    private enum class Compression(val extension: String) {
        XZ("xz"), ZSTANDARD("zst")
    }

    private data class Asset(val size: Long, val sha256: String, val compression: Compression)

    private val assets: Map<String, Asset> = JsonParser.parseString(manifest).asJsonObject.let { root ->
        require(root.get("version").asInt == 1) { "Unsupported dictionary asset manifest" }
        root.getAsJsonObject("assets").entrySet().associate { (path, value) ->
            val record = value.asJsonObject
            val compression = when (val encoding = record.get("compression")?.asString) {
                null, "xz" -> Compression.XZ
                "zstd" -> Compression.ZSTANDARD
                else -> error("Unsupported dictionary compression: $encoding")
            }
            val asset = Asset(record.get("size").asLong, record.get("sha256").asString, compression)
            require(asset.size in 1..MAX_ASSET_BYTES && SHA256.matches(asset.sha256)) {
                "Invalid dictionary asset record: $path"
            }
            path to asset
        }.also { require(it.isNotEmpty()) { "Empty dictionary asset manifest" } }
    }

    @Volatile
    private var englishStaleFilesCleaned = false

    @Volatile
    private var coreStaleFilesCleaned = false

    @Volatile
    private var classifiedStaleFilesCleaned = false

    private enum class Partition { CORE, ENGLISH, CLASSIFIED }

    private fun partitionFor(path: String): Partition = when {
        path.startsWith("english/") -> Partition.ENGLISH
        path.startsWith("categories/") -> Partition.CLASSIFIED
        else -> Partition.CORE
    }

    private fun isStaleFilesCleaned(partition: Partition): Boolean = when (partition) {
        Partition.ENGLISH -> englishStaleFilesCleaned
        Partition.CLASSIFIED -> classifiedStaleFilesCleaned
        Partition.CORE -> coreStaleFilesCleaned
    }

    private fun markStaleFilesCleaned(partition: Partition) {
        when (partition) {
            Partition.ENGLISH -> englishStaleFilesCleaned = true
            Partition.CLASSIFIED -> classifiedStaleFilesCleaned = true
            Partition.CORE -> coreStaleFilesCleaned = true
        }
    }

    fun contains(path: String): Boolean = path in assets

    fun isCached(path: String): Boolean {
        val asset = assets[path] ?: return false
        val destination = File(directory, asset.sha256)
        return destination.isFile && destination.length() == asset.size
    }

    fun fileFor(
        path: String,
        checkCancelled: () -> Unit = {},
    ): File {
        checkCancelled()
        val asset = assets.getValue(path)
        val destination = File(directory, asset.sha256)
        val partition = partitionFor(path)
        if (isStaleFilesCleaned(partition) && destination.isFile && destination.length() == asset.size) {
            return destination
        }
        val publishLock = when (partition) {
            Partition.ENGLISH -> englishProcessLock
            Partition.CLASSIFIED -> classifiedProcessLock
            Partition.CORE -> coreProcessLock
        }
        val lockName = when (partition) {
            Partition.ENGLISH -> ".lock"
            Partition.CLASSIFIED -> ".classified.lock"
            Partition.CORE -> ".core.lock"
        }
        val temporaryPrefix = when (partition) {
            Partition.ENGLISH -> "dictionary-"
            Partition.CLASSIFIED -> "classified-dictionary-"
            Partition.CORE -> "core-dictionary-"
        }
        val pathLock = pathLocks.computeIfAbsent("${directory.absoluteFile.normalize().path}:$path") { Any() }
        return synchronized(pathLock) {
            checkCancelled()
            if (destination.isFile && destination.length() == asset.size) {
                if (!isStaleFilesCleaned(partition)) {
                    withPublishLock(publishLock, lockName) {
                        cleanStaleFiles(temporaryPrefix)
                        markStaleFilesCleaned(partition)
                    }
                }
                return@synchronized destination
            }
            if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
                throw IOException("Cannot create private dictionary directory")
            }
            var tempRaf: RandomAccessFile? = null
            var tempLock: FileLock? = null
            val temporary: File = withPublishLock(publishLock, lockName) {
                checkCancelled()
                if (destination.isFile && destination.length() == asset.size) {
                    if (!isStaleFilesCleaned(partition)) {
                        cleanStaleFiles(temporaryPrefix)
                        markStaleFilesCleaned(partition)
                    }
                    return@synchronized destination
                }
                val file = File.createTempFile(temporaryPrefix, ".tmp", directory)
                activeTemporaryFiles.add(file.name)
                try {
                    val raf = RandomAccessFile(file, "rw")
                    tempRaf = raf
                    tempLock = raf.channel.lock()
                    file
                } catch (error: Throwable) {
                    runCatching { tempLock?.release() }
                    runCatching { tempRaf?.close() }
                    file.delete()
                    activeTemporaryFiles.remove(file.name)
                    throw error
                }
            }
            try {
                val raf = checkNotNull(tempRaf)
                copyVerified(path, checkCancelled = checkCancelled) { bytes, count ->
                    raf.write(bytes, 0, count)
                }
                checkCancelled()
                raf.fd.sync()
                withPublishLock(publishLock, lockName) {
                    checkCancelled()
                    cleanStaleFiles(temporaryPrefix)
                    if (destination.isFile && destination.length() == asset.size) {
                        markStaleFilesCleaned(partition)
                        return@withPublishLock destination
                    }
                    tempLock?.release()
                    tempLock = null
                    raf.close()
                    tempRaf = null
                    if (!temporary.setReadOnly()) {
                        throw IOException("Cannot mark private dictionary read-only: $path")
                    }
                    if (!temporary.renameTo(destination)) {
                        throw IOException("Cannot publish private dictionary: $path")
                    }
                    markStaleFilesCleaned(partition)
                    destination
                }
            } finally {
                runCatching { tempLock?.release() }
                runCatching { tempRaf?.close() }
                temporary.delete()
                activeTemporaryFiles.remove(temporary.name)
            }
        }
    }

    private inline fun <T> withPublishLock(publishLock: Any, lockName: String, action: () -> T): T =
        synchronized(publishLock) {
            // Keep English preparation independent of the core dictionary load.
            RandomAccessFile(File(directory, lockName), "rw").channel.use { channel ->
                channel.lock().use { action() }
            }
        }

    private fun cleanStaleFiles(temporaryPrefix: String) {
        val liveFiles = assets.values.mapTo(HashSet()) { it.sha256 }
        directory.listFiles()?.forEach { candidate ->
            when {
                SHA256.matches(candidate.name) && candidate.name !in liveFiles -> {
                    candidate.delete()
                }
                candidate.name.startsWith(temporaryPrefix) &&
                    candidate.name.endsWith(".tmp") &&
                    candidate.name !in activeTemporaryFiles &&
                    isOrphanedTemporaryFile(candidate) -> {
                    if (!candidate.canWrite()) {
                        candidate.setWritable(true)
                    }
                    candidate.delete()
                }
            }
        }
    }

    private fun isOrphanedTemporaryFile(candidate: File): Boolean {
        if (!candidate.isFile) return false
        // Active writers keep temporary files writable until publish inside withPublishLock.
        // A read-only .tmp seen while holding publishLock can only come from a crashed publish
        // between setReadOnly() and renameTo().
        if (!candidate.canWrite()) return true
        return try {
            RandomAccessFile(candidate, "rw").channel.use { channel ->
                val lock = channel.tryLock() ?: return false
                lock.release()
                true
            }
        } catch (_: OverlappingFileLockException) {
            false
        } catch (_: IOException) {
            false
        }
    }

    /** A full/read-only filesystem must not make the bundled dictionary unavailable. */
    fun readBytes(path: String): ByteArray {
        val bytes = ByteArray(assets.getValue(path).size.toInt())
        var offset = 0
        copyVerified(path) { buffer, count ->
            buffer.copyInto(bytes, offset, 0, count)
            offset += count
        }
        return bytes
    }

    private fun copyVerified(
        path: String,
        checkCancelled: () -> Unit = {},
        consume: (ByteArray, Int) -> Unit,
    ) {
        checkCancelled()
        val asset = assets.getValue(path)
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val extension = asset.compression.extension
        openAsset("$path.$extension").use { raw ->
            checkCancelled()
            val decoded = when (asset.compression) {
                // The build uses an 8 MiB XZ dictionary. Also bound memory on damaged streams.
                Compression.XZ -> XZInputStream(raw, 32 * 1024)
                Compression.ZSTANDARD -> openZstandardDictionary(raw)
            }
            decoded.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled()
                    val count = input.read(buffer)
                    if (count < 0) break
                    checkCancelled()
                    size += count
                    if (size > asset.size) throw IOException("Dictionary exceeds expected size: $path")
                    digest.update(buffer, 0, count)
                    consume(buffer, count)
                }
            }
        }
        checkCancelled()
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (size != asset.size || hash != asset.sha256) {
            throw IOException("Dictionary checksum/size mismatch: $path")
        }
    }

    companion object {
        private val englishProcessLock = Any()
        private val coreProcessLock = Any()
        private val classifiedProcessLock = Any()
        private val pathLocks = ConcurrentHashMap<String, Any>()
        private val activeTemporaryFiles = ConcurrentHashMap.newKeySet<String>()
        private val SHA256 = Regex("[0-9a-f]{64}")
        private const val MAX_ASSET_BYTES = 128L * 1024 * 1024
    }
}
