package com.kazumaproject.markdownhelperkeyboard.converter.compact

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.MappedBitSet
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.ClassifiedDictionaries
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileRole
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileSpecs
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.BitSet
import java.util.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CompactDictionaryZeroCopyParityTest {

    @Test
    fun mappedBitSetAndSuccinctBitVectorMatchDenseBitVectorForBothByteOrders() {
        val random = Random(20261208L)
        val nBits = 12_345
        val bitSet = BitSet(nBits)
        for (i in 0 until nBits) {
            if (random.nextInt(3) == 0) bitSet.set(i)
        }
        val words = bitSet.toLongArray()
        val dense = SuccinctBitVector(bitSet)
        val snap = dense.snapshotForNative()!!
        val totalOnes = snap.totalOnes
        val totalZeros = dense.size() - totalOnes

        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val buf = ByteBuffer.allocateDirect(words.size * Long.SIZE_BYTES).order(order)
            for (w in words) buf.putLong(w)
            buf.flip()

            val mappedBs = MappedBitSet(buf.duplicate().order(order), words.size)
            assertEquals(bitSet.length(), mappedBs.length())
            assertEquals(bitSet.cardinality(), mappedBs.cardinality())
            assertArrayEquals(words, mappedBs.toLongArray())
            assertArrayEquals(bitSet.toByteArray(), mappedBs.toByteArray())
            assertEquals(bitSet.toString(), mappedBs.toString())
            assertTrue("MappedBitSet.equals(BitSet) must be true", mappedBs == bitSet)
            assertEquals(bitSet.hashCode(), mappedBs.hashCode())
            assertTrue(mappedBs.intersects(bitSet))
            for ((from, to) in listOf(0 to 4, 0 to 64, 5 to 70, 63 to 129, 100 to 100, 12000 to 13000)) {
                assertEquals("get($from, $to) order=$order", bitSet.get(from, to), mappedBs.get(from, to))
            }
            for (i in listOf(-1, 0, 1, 63, 64, 65, 500, nBits - 1, nBits + 100)) {
                assertEquals("previousSetBit($i) order=$order", bitSet.previousSetBit(i), mappedBs.previousSetBit(i))
                assertEquals("previousClearBit($i) order=$order", bitSet.previousClearBit(i), mappedBs.previousClearBit(i))
            }

            val bbBuf = ByteBuffer.allocateDirect(snap.bigBlockRanks.size * Int.SIZE_BYTES).order(order)
            for (r in snap.bigBlockRanks) bbBuf.putInt(r)
            bbBuf.flip()

            val mappedSbv = SuccinctBitVector.fromMapped(
                wordsBuf = buf.duplicate().order(order),
                wordCount = words.size,
                bigBlockRanksBuf = bbBuf,
                bigBlockCount = snap.bigBlockRanks.size,
                totalOnes = totalOnes,
            )
            assertEquals(dense.size(), mappedSbv.size())

            for (i in 0 until dense.size() step 17) {
                assertEquals("get($i) order=$order", bitSet.get(i), mappedBs.get(i))
                assertEquals("nextSetBit($i) order=$order", bitSet.nextSetBit(i), mappedBs.nextSetBit(i))
                assertEquals("nextClearBit($i) order=$order", bitSet.nextClearBit(i), mappedBs.nextClearBit(i))
                assertEquals("rank1($i) order=$order", dense.rank1(i), mappedSbv.rank1(i))
                assertEquals("rank0($i) order=$order", dense.rank0(i), mappedSbv.rank0(i))
                assertEquals("nextZero($i) order=$order", dense.nextZero(i), mappedSbv.nextZero(i))
            }
            for (k in 1..totalOnes step 19) {
                assertEquals("select1($k) order=$order", dense.select1(k), mappedSbv.select1(k))
            }
            for (k in 1..totalZeros step 23) {
                assertEquals("select0($k) order=$order", dense.select0(k), mappedSbv.select0(k))
            }
            assertEquals(-1, mappedSbv.select1(0))
            assertEquals(-1, mappedSbv.select1(totalOnes + 1))
            assertEquals(-1, mappedSbv.select0(0))
            assertEquals(-1, mappedSbv.select0(totalZeros + 1))
        }
    }

    @Test
    fun packedIntArrayFromMappedMatchesHeapPackedIntArray() {
        val samples = listOf(
            intArrayOf(),
            intArrayOf(42, 42, 42, 42),
            intArrayOf(0, 1, 0, 1, 1, 0, 1),
            IntArray(513) { it * 7 - 1000 },
            IntArray(257) { (it * 131_071) and 0x7FFF_FFFF },
        )
        for (values in samples) {
            val packed = PackedIntArray.from(values)
            val words = packed.words
            val buf = ByteBuffer.allocateDirect(words.size * Long.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            for (w in words) buf.putLong(w)
            buf.flip()
            val mapped = PackedIntArray.fromMapped(
                size = packed.size,
                minimum = packed.minimum,
                bitWidth = packed.bitWidth,
                wordsBuf = buf,
                wordCount = words.size,
            )
            assertEquals(values.size, mapped.size)
            for (i in values.indices) {
                assertEquals(values[i], mapped[i])
            }
            assertArrayEquals(values, mapped.toIntArray())
        }
    }

    @Test
    fun compactClassifiedContainerMatchesLegacySerializedDictionariesBitForBit() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val resolver = spy(DictionarySourceResolver(context, store))
        val reader = DictionaryBinaryReader(resolver, store)

        val categoriesToVerify = listOf(
            DictionaryCategory.ENGLISH_READING to listOf("あぷり", "こんぴゅーた", "ぐーぐる", "てすと"),
            DictionaryCategory.CLASSIFIED_STATION to listOf("しんじゅく", "とうきょう", "しぶや", "おおさか"),
            DictionaryCategory.CLASSIFIED_PERSON_ACTOR to listOf("さとう", "たなか", "やまだ"),
            DictionaryCategory.CLASSIFIED_FACILITY_RELIGIOUS_SHRINE to listOf("いせじんぐう", "めいじじんぐう"),
        )

        val (sharedLeftIds, sharedRightIds) = reader.loadBundledPosTable()!!

        for ((category, probes) in categoriesToVerify) {
            val specs = DictionaryFileSpecs.forCategory(category)
            val tangoKey = specs.first { it.role == DictionaryFileRole.TANGO }.key
            val yomiKey = specs.first { it.role == DictionaryFileRole.YOMI }.key
            val tokenKey = specs.first { it.role == DictionaryFileRole.TOKEN }.key

            val zeroCopyTango = reader.loadLouds(tangoKey)
            val zeroCopyYomi = reader.loadLoudsWithTermId(yomiKey)
            val zeroCopyToken = reader.loadTokenArray(tokenKey)
            val zeroCopyYomiLbs = reader.loadYomiLbsIndex(yomiKey, zeroCopyYomi)
            val zeroCopyYomiLeaf = reader.loadYomiLeafIndex(yomiKey, zeroCopyYomi)
            val zeroCopyTokenIdx = reader.loadTokenIndex(tokenKey, zeroCopyToken)
            val zeroCopyTangoLbs = reader.loadTangoLbsIndex(tangoKey, zeroCopyTango)

            // Verify zero-copy KDC1 path did NOT open the legacy .dat.zip files.
            verify(resolver, never()).openBundledForKey(tangoKey)
            verify(resolver, never()).openBundledForKey(yomiKey)
            verify(resolver, never()).openBundledForKey(tokenKey)

            // Load legacy serialized .dat.zip directly for ground-truth parity comparison.
            val legacyTango = resolver.openBundledForKey(tangoKey).use { input ->
                reader.openZipAwareObjectInputStream(input, tangoKey.name).use {
                    LOUDS().readExternalNotCompress(it)
                }
            }
            val legacyYomi = resolver.openBundledForKey(yomiKey).use { input ->
                reader.openZipAwareObjectInputStream(input, yomiKey.name).use {
                    LOUDSWithTermId().readExternalNotCompress(it)
                }
            }
            val legacyToken = resolver.openBundledForKey(tokenKey).use { input ->
                TokenArray().also { ta ->
                    reader.openZipAwareObjectInputStream(input, tokenKey.name).use(ta::readExternal)
                    ta.setPOSTable(sharedLeftIds, sharedRightIds)
                }
            }
            val legacyYomiLbs = SuccinctBitVector(legacyYomi.LBS)
            val legacyYomiLeaf = SuccinctBitVector(legacyYomi.isLeaf)
            val legacyTokenIdx = SuccinctBitVector(legacyToken.bitvector)
            val legacyTangoLbs = SuccinctBitVector(legacyTango.LBS)

            assertEquals(legacyToken.minPosTableIndex(), zeroCopyToken.minPosTableIndex())
            assertEquals(legacyToken.maxPosTableIndex(), zeroCopyToken.maxPosTableIndex())

            for (probe in probes) {
                val zcIdx = zeroCopyYomi.getNodeIndex(probe, zeroCopyYomiLbs)
                val lgIdx = legacyYomi.getNodeIndex(probe, legacyYomiLbs)
                assertEquals("nodeIndex mismatch for $category:$probe", lgIdx, zcIdx)
                if (lgIdx >= 0) {
                    val zcTerm = zeroCopyYomi.getTermId(zcIdx, zeroCopyYomiLeaf)
                    val lgTerm = legacyYomi.getTermId(lgIdx, legacyYomiLeaf)
                    assertEquals("termId mismatch for $category:$probe", lgTerm, zcTerm)
                    if (lgTerm >= 0) {
                        val zcTokens = zeroCopyToken.getListDictionaryByYomiTermId(zcTerm, zeroCopyTokenIdx)
                        val lgTokens = legacyToken.getListDictionaryByYomiTermId(lgTerm, legacyTokenIdx)
                        assertEquals("tokens mismatch for $category:$probe", lgTokens, zcTokens)
                        for (tok in lgTokens) {
                            val zcWord = zeroCopyTango.getLetter(tok.nodeId, zeroCopyTangoLbs)
                            val lgWord = legacyTango.getLetter(tok.nodeId, legacyTangoLbs)
                            assertEquals("surface mismatch for $category:$probe", lgWord, zcWord)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun all141ClassifiedCategoriesAndEnglishReadingLoadFromKdc1WithoutTouchingDatZips() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val resolver = spy(DictionarySourceResolver(context, store))
        val reader = DictionaryBinaryReader(resolver, store)

        val allOptionalCategories = ClassifiedDictionaries.all.map { it.category } + DictionaryCategory.ENGLISH_READING
        assertEquals(142, allOptionalCategories.size)
        // With default settings (0 classified categories enabled), english_reading lives in
        // system.compact.kdict so KDC1 must NOT be considered enabled/required.
        assertTrue(!reader.hasEnabledOptionalBundledCategories())
        assertTrue(reader.isBundledClassifiedCacheReadyForFastMmap())

        for (category in allOptionalCategories) {
            val specs = DictionaryFileSpecs.forCategory(category)
            val tangoKey = specs.first { it.role == DictionaryFileRole.TANGO }.key
            val yomiKey = specs.first { it.role == DictionaryFileRole.YOMI }.key
            val tokenKey = specs.first { it.role == DictionaryFileRole.TOKEN }.key

            val tango = reader.loadLouds(tangoKey)
            val yomi = reader.loadLoudsWithTermId(yomiKey)
            val token = reader.loadTokenArray(tokenKey)
            assertNotNull(tango)
            assertNotNull(yomi)
            assertNotNull(token)
            assertTrue("Expected non-empty yomi trie for $category", yomi.LBS.length() > 0)
            verify(resolver, never()).openBundledForKey(tangoKey)
            verify(resolver, never()).openBundledForKey(yomiKey)
            verify(resolver, never()).openBundledForKey(tokenKey)
        }
    }

    @Test
    fun zeroCopySystemAndEnglishDictionariesLoadAndReturnExpectedEntries() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        val resolver = DictionarySourceResolver(context, store)
        val reader = DictionaryBinaryReader(resolver, store)

        val sysYomi = reader.loadLoudsWithTermId(DictionaryFileKey.SYSTEM_YOMI)
        val sysTango = reader.loadLouds(DictionaryFileKey.SYSTEM_TANGO)
        val sysToken = reader.loadTokenArray(DictionaryFileKey.SYSTEM_TOKEN)
        val sysYomiLbs = reader.loadSystemYomiLbsIndex(sysYomi)
        val sysYomiLeaf = reader.loadSystemYomiLeafIndex(sysYomi)
        val sysTokenIdx = reader.loadSystemTokenIndex(sysToken)
        val sysTangoLbs = reader.loadSystemTangoLbsIndex(sysTango)

        val nodeIdx = sysYomi.getNodeIndex("きょう", sysYomiLbs)
        assertTrue("Expected 'きょう' in system dictionary", nodeIdx >= 0)
        val termId = sysYomi.getTermId(nodeIdx, sysYomiLeaf)
        val surfaces = sysToken.getListDictionaryByYomiTermId(termId, sysTokenIdx)
            .map { sysTango.getLetter(it.nodeId, sysTangoLbs) }
        assertTrue("Expected '今日' in system surfaces: $surfaces", "今日" in surfaces)

        val english = reader.loadBundledEnglishForEngine()
        assertNotNull("Expected bundled zero-copy English dictionary", english)
        fun lookupEnglish(reading: String): List<String> {
            val idx = english!!.readingTrie.getNodeIndex(reading, english.readingLbsIndex)
            assertTrue("Expected '$reading' in zero-copy English dictionary", idx >= 0)
            val termId = english.readingTrie.getTermId(idx, english.readingLeafIndex)
            return english.tokenArray.getListDictionaryByYomiTermId(termId, english.tokenIndex).map { tok ->
                if (tok.nodeId < 0) reading else english.wordTrie.getLetter(tok.nodeId, english.wordLbsIndex)
            }
        }
        val engWords = lookupEnglish("hello")
        assertTrue("Expected 'hello' in English words: $engWords", "hello" in engWords)
        val upperWords = lookupEnglish("english")
        assertTrue("Expected 'English' in English words: $upperWords", "English" in upperWords)
    }

    @Test
    fun kdc1ClassifiedAndEnglishReadingDictionariesApplyExternalPosTableAndRefreshOnChange() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("kdc1-pos-override-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val defaults = context.getSharedPreferences("kdc1-pos-override-defaults", Context.MODE_PRIVATE)
        defaults.edit().clear().commit()
        val dir = java.io.File(context.cacheDir, "kdc1-pos-override-test").apply { deleteRecursively() }
        val store = DictionaryOverrideStore(dir, prefs, defaults)
        val resolver = DictionarySourceResolver(context, store)
        val reader = DictionaryBinaryReader(resolver, store)

        val (bundledLeft, bundledRight) = reader.loadBundledPosTable()!!
        val actorBefore = reader.loadTokenArray(DictionaryFileKey.CLASSIFIED_PERSON_ACTOR_TOKEN)
        val erBefore = reader.loadTokenArray(DictionaryFileKey.ENGLISH_READING_TOKEN)
        assertArrayEquals(bundledLeft, actorBefore.leftIds)
        assertArrayEquals(bundledRight, erBefore.rightIds)

        // Install a compatible external POS table with distinct left/right IDs (1 and 2).
        val customLeft = ShortArray(bundledLeft.size) { 1.toShort() }
        val customRight = ShortArray(bundledRight.size) { 2.toShort() }
        val posBytes = java.io.ByteArrayOutputStream().use { out ->
            java.io.ObjectOutputStream(out).use { oos ->
                oos.writeObject(customLeft)
                oos.writeObject(customRight)
            }
            out.toByteArray()
        }
        val saved = store.saveOverrideFromInputStream(DictionaryFileKey.POS_TABLE, posBytes.inputStream())
        assertTrue("External POS table must validate cleanly", saved.isValid)
        store.setExternalEnabledForKey(DictionaryFileKey.POS_TABLE, true)

        val actorCustom = reader.loadTokenArray(DictionaryFileKey.CLASSIFIED_PERSON_ACTOR_TOKEN)
        val erCustom = reader.loadTokenArray(DictionaryFileKey.ENGLISH_READING_TOKEN)
        assertEquals(1.toShort(), actorCustom.leftIds[actorCustom.getPosTableIndices()[0].toInt()])
        assertEquals(2.toShort(), actorCustom.rightIds[actorCustom.getPosTableIndices()[0].toInt()])
        assertEquals(1.toShort(), erCustom.leftIds[erCustom.getPosTableIndices()[0].toInt()])
        assertEquals(2.toShort(), erCustom.rightIds[erCustom.getPosTableIndices()[0].toInt()])

        // Disabling the external POS table must immediately restore the bundled POS table IDs.
        store.setExternalEnabledForKey(DictionaryFileKey.POS_TABLE, false)
        val actorRestored = reader.loadTokenArray(DictionaryFileKey.CLASSIFIED_PERSON_ACTOR_TOKEN)
        val erRestored = reader.loadTokenArray(DictionaryFileKey.ENGLISH_READING_TOKEN)
        assertArrayEquals(bundledLeft, actorRestored.leftIds)
        assertArrayEquals(bundledRight, erRestored.rightIds)
    }

    @Test
    fun nazunaThreadsPreferenceXmlDoesNotPersist4OnFourCoreDevice() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().clear().commit()

        for (xmlRes in listOf(
            com.kazumaproject.markdownhelperkeyboard.R.xml.pref_nazuna,
            com.kazumaproject.markdownhelperkeyboard.R.xml.pref_conversion_engine,
        )) {
            androidx.preference.PreferenceManager.setDefaultValues(context, xmlRes, true)
            assertTrue(
                "Inflating $xmlRes must not persist a hardcoded thread count",
                !prefs.contains("joint_ime_reranker_threads_preference"),
            )
            val listPref = androidx.preference.ListPreference(context).apply {
                key = "joint_ime_reranker_threads_preference"
                entries = arrayOf("1", "2", "3", "4")
                entryValues = arrayOf("1", "2", "3", "4")
            }
            com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.syncNazunaThreadsPreference(
                preference = listPref,
                preferences = prefs,
                availableProcessors = 4,
            )
            assertEquals("2", listPref.value)
            assertTrue(
                "syncNazunaThreadsPreference must not persist default value on open",
                !prefs.contains("joint_ime_reranker_threads_preference"),
            )
        }
    }

    @Test
    fun unreadableKdc1InReleaseModeSkipsBrokenBundledCategoryWithoutFailingOtherDictionaries() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("kdc1-corrupt-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val defaults = context.getSharedPreferences("kdc1-corrupt-defaults", Context.MODE_PRIVATE)
        defaults.edit().clear().commit()
        val dir = java.io.File(context.cacheDir, "kdc1-corrupt-test").apply { deleteRecursively() }
        val store = DictionaryOverrideStore(dir, prefs, defaults)
        store.setOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_STATION, true)
        store.setOptionalBundledEnabled(DictionaryCategory.CLASSIFIED_PERSON_ACTOR, true)

        // Install a valid external override for CLASSIFIED_PERSON_ACTOR so we can verify it still
        // loads cleanly even when bundled KDC1 is corrupt and release .dat.zip assets are excluded.
        for (spec in DictionaryFileSpecs.forCategory(DictionaryCategory.CLASSIFIED_PERSON_ACTOR)) {
            assertTrue(
                store.saveOverrideFromInputStream(spec.key, context.assets.open(spec.bundledAssetPath)).isValid,
            )
        }
        store.setDisableableCategoryEnabled(DictionaryCategory.CLASSIFIED_PERSON_ACTOR, true, true)

        val spiedResolver = spy(DictionarySourceResolver(context, store))
        // Native search can map the same container independently of the JVM buffer.
        val classifiedAsset = "categories/classified.compact.kdict"
        org.mockito.kotlin.doAnswer { null }.`when`(spiedResolver).openBundledAssetMmapDescriptor(classifiedAsset)
        org.mockito.kotlin.doAnswer {
            throw java.io.IOException("Simulated corrupt KDC1")
        }.`when`(spiedResolver).readBundledAssetBuffer<Any?>(
            org.mockito.kotlin.eq(classifiedAsset),
            org.mockito.kotlin.any(),
        )
        for (spec in DictionaryFileSpecs.forCategory(DictionaryCategory.CLASSIFIED_STATION)) {
            org.mockito.kotlin.doAnswer {
                throw java.io.FileNotFoundException("Excluded from release APK: ${spec.bundledAssetPath}")
            }.`when`(spiedResolver).openBundledForKey(spec.key)
        }

        val reader = DictionaryBinaryReader(spiedResolver, store)
        val engine = KanaKanjiEngine()
        try {
            engine.setDictionaryBinaryReader(reader)
            engine.initializeOptionalDictionaryStateFromCurrentSources()
            assertTrue("Optional state must finish even if one bundled KDC1 category is unreadable", engine.isInitialOptionalDictionaryStateLoaded())
            assertTrue("english_reading (in system.compact.kdict) must still load cleanly", engine.isEnglishReadingDictionaryLoaded())

            // With native lookup the Kotlin map stays empty until a fallback is needed.
            val config = PredictionConfig()
            val actor = DictionaryCategory.CLASSIFIED_PERSON_ACTOR
            val station = DictionaryCategory.CLASSIFIED_STATION
            val actors = engine.getClassifiedCandidates("さとう", setOf(actor), config)
            assertTrue("External classified override must still load", actors.isNotEmpty())
            assertTrue(actors.all { it.dictionaryCategories == setOf(actor) && it.string.isNotEmpty() })
            for (spec in DictionaryFileSpecs.forCategory(actor)) {
                verify(spiedResolver, atLeastOnce()).openOverrideForKey(spec.key)
                verify(spiedResolver, never()).openBundledForKey(spec.key)
            }
            assertTrue(
                "Unreadable bundled category must be skipped safely",
                engine.getClassifiedCandidates("とうきょう", setOf(station), config).isEmpty(),
            )
        } finally {
            engine.releaseClassifiedDictionaries()
            dir.deleteRecursively()
        }
    }
}
