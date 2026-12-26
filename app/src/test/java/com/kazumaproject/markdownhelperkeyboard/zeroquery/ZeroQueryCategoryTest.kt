package com.kazumaproject.markdownhelperkeyboard.zeroquery

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateDictionaryOrigin
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class ZeroQueryCategoryTest {
    private val provider = ZeroQueryProvider(object : ZeroQueryAssetReader {
        override fun readBytes(path: String) = File("src/main/assets", path).readBytes()
    })

    @Before
    fun requireNative() {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)
    }

    @Test
    fun bundledMatchesStayFirstAndKeepTheirProvenance() {
        val station = lookup("渋谷駅")
        assertEquals(listOf("から", "まで", "に"), station.candidates.map { it.string })
        assertEquals(setOf("まで", "に"), station.categoryOnly)

        val drink = lookup("お茶を")
        assertEquals(listOf("飲む", "飲んで", "飲みながら"), drink.candidates.map { it.string })
        assertEquals(setOf("飲んで", "飲みながら"), drink.categoryOnly)
        assertEquals("お茶を", drink.categoryInput)
        assertTrue(drink.candidates.all { it.commitText == it.string })
    }

    @Test
    fun oneSemanticKeyForCombinedAndSeparateCommits() {
        val combined = native("電車に")
        assertEquals("乗る", combined.first())
        assertEquals(combined, native("に", previous = "電車"))
        assertEquals(combined, native("バスに"))
        assertEquals(combined, native("飛行機に"))
        assertFalse(native("電車には").contains("乗る"))
        assertTrue(native("電車にに").isEmpty())
        assertTrue(native("に").isEmpty())
        assertEquals("食べる", native("ご飯を").first())
        assertEquals("読む", native("本を").first())
        assertEquals("聴く", native("音楽を").first())
    }

    @Test
    fun genericPromotionsKeepTheirOriginalCandidatesAndDoNotCountAsNew() {
        val generic = ZeroQuerySuggestion("から", ZeroQueryType.None, 960, ZeroQuerySource.GenericParticle)
        val decoration = ZeroQuerySuggestion("🚉", ZeroQueryType.Emoji, source = ZeroQuerySource.Decoration)
        val result = mergeZeroQueryCandidates(
            emptyList(), listOf(generic.copy(value = "が"), generic, decoration),
            ZeroQueryContext("渋谷駅"), true, false,
        )
        assertEquals(listOf("から", "まで", "が", "🚉"), result.candidates.map { it.string })
        assertEquals(960, result.candidates.first().score)
        assertEquals(setOf("まで"), result.categoryOnly)
    }

    @Test
    fun personalAndDictionaryResultsAreProtectedAfterDeduplication() {
        val custom = ZeroQuerySuggestion("飲む", ZeroQueryType.None).toCandidate()
        val learned = custom.copy(
            string = "飲みたい",
            dictionaryOrigins = setOf(CandidateDictionaryOrigin.LEARNED_DICTIONARY),
        )
        val result = mergeZeroQueryCandidates(
            listOf(custom, learned), provider.lookup("お茶を"), ZeroQueryContext("お茶を"), true, false,
        )
        assertEquals(listOf(custom, learned), result.candidates.take(2))
        assertEquals("飲んで", result.candidates.last().string)
        assertEquals(setOf("飲んで"), result.categoryOnly)
        val protected = mergeZeroQueryCandidates(
            result.candidates, emptyList(), ZeroQueryContext("お茶を"), true, false,
        )
        assertEquals(result.candidates, protected.candidates)
        assertTrue(protected.categoryOnly.isEmpty())
    }

    @Test
    fun aDictionaryCommaDoesNotHideTheClauseRuleDuringDeduplication() {
        val result = lookup("ターミナル駅で")
        assertEquals(listOf("、", "ある"), result.candidates.map { it.string })
        assertTrue(result.categoryOnly.isEmpty())
    }

    @Test
    fun punctuationAndCountersKeepTheOriginalOrderAndLimit() {
        for (key in listOf("お疲れ様です", "いかがでしょうか", "3月15", "30", "１０")) {
            val original = provider.lookup(key)
            val merged = mergeZeroQueryCandidates(
                emptyList(), original, ZeroQueryContext("電車に"), true, normalizeNumberKeyOrNull(key) != null,
            )
            assertEquals(original.map { it.value }, merged.candidates.map { it.string })
            assertTrue(merged.categoryOnly.isEmpty())
        }
    }

    @Test
    fun disabledParticlesStillAllowVerbsAndDoNotRepeatCommittedText() {
        assertTrue(lookup("渋谷駅", includeParticles = false).candidates.isEmpty())
        val result = lookup("お茶を", includeParticles = false)
        assertTrue(result.categoryOnly.contains("飲んで"))
        assertFalse(result.candidates.any { it.string.startsWith("を") })
        assertEquals("支払う", native("１，０００円を").first())
        assertEquals("集合", native("12時に").first())
        assertTrue(native("25時に").isEmpty())
        assertTrue(native("2月30日").isEmpty())
    }

    @Test
    fun hintsDoNotResolveConflictsOrTruncatedText() {
        assertTrue(native("渋谷").isEmpty())
        assertEquals("さん", native("渋谷", rightId = 1921).first())
        assertTrue(native("渋谷", hint = 201, rightId = 1921).isEmpty())
        assertTrue(native("お疲れ様").isEmpty())
        assertTrue(native("たから").isEmpty())
        assertTrue(native("あ".repeat(10_000) + "渋谷駅").isEmpty())
        assertTrue(native("を", previous = "本".repeat(65), hint = 602).isEmpty())
        assertTrue(native("資料", hint = Int.MAX_VALUE).isEmpty())
    }

    @Test
    fun nativeUnavailableLeavesExistingDictionaryUsable() {
        val previous = ConverterNativeBridge.forceKotlinFallbackForTest
        try {
            ConverterNativeBridge.forceKotlinFallbackForTest = true
            val result = lookup("渋谷駅")
            assertEquals(provider.lookup("渋谷駅").map { it.value }, result.candidates.map { it.string })
            assertNull(result.categoryInput)
            assertTrue(result.categoryOnly.isEmpty())
        } finally {
            ConverterNativeBridge.forceKotlinFallbackForTest = previous
        }
    }

    private fun lookup(key: String, includeParticles: Boolean = true): ZeroQueryResult =
        mergeZeroQueryCandidates(
            emptyList(), provider.lookupContextual(key, includeParticlesAndPunctuation = includeParticles),
            ZeroQueryContext(key), includeParticles, normalizeNumberKeyOrNull(key) != null,
        )

    private fun native(key: String, previous: String? = null, hint: Int = 0, rightId: Int = -1) =
        NativeZeroQuery.lookup(ZeroQueryContext(key, previous, hint, rightId), true).orEmpty().toList()
}
