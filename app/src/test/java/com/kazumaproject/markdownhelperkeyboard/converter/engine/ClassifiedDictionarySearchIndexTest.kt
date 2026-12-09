package com.kazumaproject.markdownhelperkeyboard.converter.engine

import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactClassifiedDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.converter.compact.CompactSystemDictionaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.ClassifiedDictionaries
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel

class ClassifiedDictionarySearchIndexTest {

    private fun repoFile(relative: String): File {
        val direct = File(relative)
        if (direct.isFile) return direct
        val fromApp = File("..", relative)
        if (fromApp.isFile) return fromApp
        error("Missing generated dictionary asset: $relative")
    }

    private fun mapReadOnly(file: File) =
        FileInputStream(file).use { fis ->
            fis.channel.use { ch -> ch.map(FileChannel.MapMode.READ_ONLY, 0L, file.length()) }
        }

    private fun loadAll141BundledClassified(): Map<DictionaryCategory, TripleDictionaryData> {
        val sysFile = repoFile("app/build/generated/bundledDictionary/assets/system/system.compact.kdict")
        val clsFile = repoFile("app/build/generated/bundledDictionary/assets/categories/classified.compact.kdict")
        val sys = CompactSystemDictionaryReader.read(mapReadOnly(sysFile))
        val cls = CompactClassifiedDictionaryReader.read(
            mapReadOnly(clsFile),
            sys.sharedLeftIds,
            sys.sharedRightIds,
        )
        return buildMap {
            for (spec in ClassifiedDictionaries.all) {
                val tr = cls.get(spec.id) ?: continue
                put(
                    spec.category,
                    TripleDictionaryData(
                        tangoTrie = tr.tangoTrie,
                        yomiTrie = tr.yomiTrie,
                        tokenArray = tr.tokenArray,
                        succinctBitVectorLBSYomi = tr.yomiLbsIndex,
                        succinctBitVectorIsLeafYomi = tr.yomiLeafIndex,
                        succinctBitVectorTokenArray = tr.tokenIndex,
                        succinctBitVectorTangoLBS = tr.tangoLbsIndex,
                    ),
                )
            }
        }
    }

    @Test
    fun indexMatchesBruteForcePrefixAndExactSearchAcrossAll141Categories() {
        val all141 = loadAll141BundledClassified()
        assertEquals(141, all141.size)

        ClassifiedDictionarySearchIndex.clearCache()
        val index = ClassifiedDictionarySearchIndex.getOrBuild(all141)
        assertSame(index, ClassifiedDictionarySearchIndex.getOrBuild(all141))

        val probes = listOf(
            "あ",
            "あした",
            "にほんご",
            "いいてんきですね",
            "わたしはえきまえであいました",
            "けいたいでにほんごをへんかんする",
            "あいうちなぎ",
            "あいあいみさき",
            "あいかわえき",
            "あいおん",
            "ああいいちろう",
            "んんんんん",
            "xyz",
        )

        for (str in probes) {
            // 1. Verify exact-match lookup parity for every dictionary
            val expectedExact = LinkedHashMap<DictionaryCategory, Int>()
            val readingChars = str.toCharArray()
            for ((cat, data) in all141) {
                val node = data.yomiTrie.getNodeIndex(readingChars, data.succinctBitVectorLBSYomi)
                if (node > 0) expectedExact[cat] = node
            }
            val actualExact = LinkedHashMap<DictionaryCategory, Int>()
            val exactBucket = index.bucketFor(str[0])
            if (exactBucket != null) {
                val isSingle = str.length == 1
                val h1 = if (!isSingle) ClassifiedDictionarySearchIndex.bloomHash1(str[0], str[1]) else 0
                val h2 = if (!isSingle) ClassifiedDictionarySearchIndex.bloomHash2(str[0], str[1]) else 0
                val w1 = h1 ushr 6; val m1 = 1L shl (h1 and 63)
                val w2 = h2 ushr 6; val m2 = 1L shl (h2 and 63)
                var k = 0
                while (k < exactBucket.size) {
                    val entry = index.entries[exactBucket[k]]
                    val d1Node = exactBucket[k + 1]
                    val d1Leaf = exactBucket[k + 2] != 0
                    k += ClassifiedDictionarySearchIndex.BUCKET_STRIDE
                    val node = if (isSingle) {
                        if (d1Leaf) d1Node else -1
                    } else if (entry.mayHavePrefix2(w1, m1, w2, m2)) {
                        entry.data.yomiTrie.getNodeIndexFromDepth1(d1Node, str, entry.data.succinctBitVectorLBSYomi)
                    } else {
                        -1
                    }
                    if (node > 0) actualExact[entry.category] = node
                }
            }
            assertEquals("Exact match parity mismatch for [$str]", expectedExact, actualExact)

            // 2. Verify commonPrefixSearch parity at every starting position i
            for (i in str.indices) {
                val expectedPrefix = LinkedHashMap<DictionaryCategory, List<Pair<Int, Int>>>()
                for ((cat, data) in all141) {
                    val hits = data.yomiTrie.commonPrefixSearchWithNodeIndex(
                        str = str,
                        start = i,
                        succinctBitVector = data.succinctBitVectorLBSYomi,
                    )
                    if (hits.isNotEmpty()) {
                        expectedPrefix[cat] = hits.map { (i + it.yomi.length) to it.nodeIndex }
                    }
                }
                val actualPrefix = LinkedHashMap<DictionaryCategory, MutableList<Pair<Int, Int>>>()
                val bucket = index.bucketFor(str[i])
                if (bucket != null) {
                    val hasNext = i + 1 < str.length
                    val h1 = if (hasNext) ClassifiedDictionarySearchIndex.bloomHash1(str[i], str[i + 1]) else 0
                    val h2 = if (hasNext) ClassifiedDictionarySearchIndex.bloomHash2(str[i], str[i + 1]) else 0
                    val w1 = h1 ushr 6; val m1 = 1L shl (h1 and 63)
                    val w2 = h2 ushr 6; val m2 = 1L shl (h2 and 63)
                    var k = 0
                    while (k < bucket.size) {
                        val entry = index.entries[bucket[k]]
                        val d1Node = bucket[k + 1]
                        val d1Leaf = bucket[k + 2] != 0
                        k += ClassifiedDictionarySearchIndex.BUCKET_STRIDE
                        if (d1Leaf) {
                            actualPrefix.getOrPut(entry.category) { mutableListOf() }.add((i + 1) to d1Node)
                        }
                        if (hasNext && entry.mayHavePrefix2(w1, m1, w2, m2)) {
                            entry.data.yomiTrie.commonPrefixSearchFromDepth1(
                                depth1NodePos = d1Node,
                                input = str,
                                start = i,
                                succinctBitVector = entry.data.succinctBitVectorLBSYomi,
                            ) { endIndex, nodeIndex ->
                                actualPrefix.getOrPut(entry.category) { mutableListOf() }.add(endIndex to nodeIndex)
                            }
                        }
                    }
                }
                assertEquals("Prefix search parity mismatch for [$str] at start=$i", expectedPrefix, actualPrefix)
            }
        }

        // 3. Verify clearCache releases cached index
        ClassifiedDictionarySearchIndex.clearCache()
        assertNotSame(index, ClassifiedDictionarySearchIndex.getOrBuild(all141))
    }

    @Test
    fun clearCacheDuringInFlightBuildDoesNotResurrectReleasedIndex() {
        val all141 = loadAll141BundledClassified()
        ClassifiedDictionarySearchIndex.clearCache()

        val built = ClassifiedDictionarySearchIndex.getOrBuildInternal(all141) {
            // Simulate releaseClassifiedDictionaries() / clearCache() running after build completes
            // but before the stale build attempts to publish itself into the cache.
            ClassifiedDictionarySearchIndex.clearCache()
        }

        assertEquals(141, built.entries.size)
        assertNull(
            "Stale build must not re-register released dictionaries after clearCache()",
            ClassifiedDictionarySearchIndex.cachedForTesting(),
        )
    }

    @Test
    fun publishDuringInFlightBuildKeepsNewerPublishedIndex() {
        val all141 = loadAll141BundledClassified()
        val firstTen = all141.entries.take(10).associate { it.key to it.value }
        val nextTen = all141.entries.drop(10).take(10).associate { it.key to it.value }
        val newerIndex = ClassifiedDictionarySearchIndex.build(nextTen)
        ClassifiedDictionarySearchIndex.clearCache()

        val staleBuilt = ClassifiedDictionarySearchIndex.getOrBuildInternal(firstTen) {
            ClassifiedDictionarySearchIndex.publish(newerIndex)
        }

        assertEquals(10, staleBuilt.entries.size)
        assertSame(
            "Newer publish() must not be overwritten by an older in-flight getOrBuild()",
            newerIndex,
            ClassifiedDictionarySearchIndex.cachedForTesting(),
        )
        ClassifiedDictionarySearchIndex.clearCache()
    }

    @Test
    fun kanaKanjiEngineBuildsClassifiedIndexOutsideSynchronizedLock() {
        val engineFile = repoFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/converter/engine/KanaKanjiEngine.kt"
        )
        val lines = engineFile.readLines()
        val syncStarts = lines.withIndex()
            .filter { it.value.contains("synchronized(this)") }
            .map { it.index }
        for (start in syncStarts) {
            var depth = 0
            var entered = false
            for (i in start until lines.size) {
                val line = lines[i]
                depth += line.count { it == '{' }
                entered = entered || line.contains('{')
                depth -= line.count { it == '}' }
                assertTrue(
                    "KanaKanjiEngine must not build ClassifiedDictionarySearchIndex while holding synchronized(this) (line ${i + 1})",
                    !line.contains("ClassifiedDictionarySearchIndex.getOrBuild(") &&
                        !line.contains("ClassifiedDictionarySearchIndex.build("),
                )
                if (entered && depth == 0) break
            }
        }
    }
}
