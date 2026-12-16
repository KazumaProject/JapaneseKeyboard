package com.kazumaproject.markdownhelperkeyboard.converter

import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.NgramRuleScorer
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWordDao
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConverterAndDictionaryMemoryLeakRegressionTest {

    @Test
    fun userDictionaryRepositoryClearsSurfaceToReadingsCacheOnInvalidateAndDeleteAll() = runBlocking {
        val words = mutableListOf(
            UserWord(id = 1, word = "東京", reading = "とうきょう", posIndex = 0, posScore = 4000),
        )
        val dao = mock<UserWordDao>()
        whenever(dao.getAllSuspend()).thenAnswer { words.toList() }
        whenever(dao.deleteAll()).thenAnswer {
            words.clear()
            Unit
        }
        val repo = UserDictionaryRepository(dao)

        val map = repo.getSurfaceToReadingsMap()
        assertEquals(listOf("とうきょう"), map["東京"])
        assertNotNull(ReflectionHelpers.getField<Any?>(repo, "surfaceToReadingsCache"))

        repo.deleteAll()
        assertNull(
            "deleteAll() must invalidate surfaceToReadingsCache",
            ReflectionHelpers.getField<Any?>(repo, "surfaceToReadingsCache"),
        )
        assertTrue(repo.getSurfaceToReadingsMap().isEmpty())
        assertNull(
            "Empty user dictionary must not retain stale surfaceToReadingsCache",
            ReflectionHelpers.getField<Any?>(repo, "surfaceToReadingsCache"),
        )
    }

    @Test
    fun findPathBackwardSearchScratchPrunesStaleNodesAndClearsQueuePoolRefs() {
        val scratch = FindPath.BackwardSearchScratch()
        val conn = ConnectionMatrix.fromShortArray(shortArrayOf(0), 1)
        val scorer = NgramRuleScorer(emptyList())
        val nodeA = Node(l = 0, r = 0, score = 10, f = 10, g = 0, tango = "あ", len = 1, sPos = 0, yomiUsed = "あ")
        val nodeB = Node(l = 0, r = 0, score = 20, f = 20, g = 0, tango = "い", len = 1, sPos = 1, yomiUsed = "い")
        val nodeC = Node(l = 0, r = 0, score = 30, f = 30, g = 0, tango = "う", len = 1, sPos = 1, yomiUsed = "う")

        val graph1 = mutableMapOf(
            1 to mutableListOf(nodeA),
            2 to mutableListOf(nodeB),
        )
        scratch.begin(
            graph = graph1,
            preserveNodeIds = false,
            connectionMatrix = conn,
            ngramRuleScorer = scorer,
            mozcSegmenter = null,
            boundaryMode = null,
        )
        scratch.prepareSplitNodeIds(graph1, scorer)
        val elem = scratch.queueElement(nodeB, 10, 5, null, 0, 0)
        assertTrue(scratch.nodeIds.containsKey(nodeB))
        assertTrue(scratch.splitNodeIds.containsKey(nodeB))

        // Incremental query where nodeB was replaced by nodeC (backspace / tail edit).
        val graph2 = mutableMapOf(
            1 to mutableListOf(nodeA),
            2 to mutableListOf(nodeC),
        )
        scratch.begin(
            graph = graph2,
            preserveNodeIds = true,
            connectionMatrix = conn,
            ngramRuleScorer = scorer,
            mozcSegmenter = null,
            boundaryMode = null,
        )
        assertFalse("Removed nodeB must be pruned from nodeIds", scratch.nodeIds.containsKey(nodeB))
        assertTrue("Retained nodeA must stay in nodeIds", scratch.nodeIds.containsKey(nodeA))
        assertTrue("New nodeC must be registered in nodeIds", scratch.nodeIds.containsKey(nodeC))
        assertTrue("splitNodeIds must be cleared at start of next query", scratch.splitNodeIds.isEmpty())
        assertTrue("Pooled element must no longer retain stale nodeB", elem.node !== nodeB)
    }

    @Test
    fun findPathAndGraphBuilderAndEngineClearTransientCaches() {
        val findPath = FindPath()
        val graphBuilder = GraphBuilder()
        val engine = KanaKanjiEngine()
        ReflectionHelpers.setField(engine, "findPath", findPath)
        ReflectionHelpers.setField(engine, "graphBuilder", graphBuilder)

        engine.clearTransientCaches()
        assertNull(ReflectionHelpers.getField<Any?>(findPath, "forwardDpCache"))
        assertNull(ReflectionHelpers.getField<Any?>(graphBuilder, "cachedGraph"))
        assertNull(ReflectionHelpers.getField<Any?>(engine, "cachedReadingEstimator"))
    }

    @Test
    fun loudsWithTermIdDoesNotCacheNonFlickCharactersInTypoCache() {
        val louds = LOUDSWithTermId()
        val method = LOUDSWithTermId::class.java.getDeclaredMethod(
            "getTypoCandidates",
            Char::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }

        method.invoke(louds, '漢', false)
        method.invoke(louds, 'A', false)
        method.invoke(louds, '!', false)

        val cache = ReflectionHelpers.getField<ConcurrentHashMap<Char, *>>(louds, "typoCandidateCache")
        assertFalse("Kanji must not pollute typoCandidateCache", cache.containsKey('漢'))
        assertFalse("ASCII must not pollute typoCandidateCache", cache.containsKey('A'))
        assertFalse("Punctuation must not pollute typoCandidateCache", cache.containsKey('!'))

        method.invoke(louds, 'あ', false)
        assertTrue("Flick kana must still be cached", cache.containsKey('あ'))
    }

    @Test
    fun dictionaryBinaryReaderClosesStreamOnMalformedZipObject() {
        // Create a valid ZIP containing non-Java-serialized bytes so ObjectInputStream throws StreamCorruptedException.
        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("bad.dat"))
                zos.write("not-serialized".toByteArray())
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        var closed = false
        val trackingStream = object : ByteArrayInputStream(zipBytes) {
            override fun close() {
                closed = true
                super.close()
            }
        }
        val thrown = runCatching {
            DictionaryBinaryReader.openZipAwareObject(trackingStream, "bad.dat")
        }.exceptionOrNull()
        assertNotNull("Expected StreamCorruptedException for non-serialized ZIP payload", thrown)
        assertTrue("Underlying ZipInputStream/source stream must be closed on header failure", closed)
    }
}
