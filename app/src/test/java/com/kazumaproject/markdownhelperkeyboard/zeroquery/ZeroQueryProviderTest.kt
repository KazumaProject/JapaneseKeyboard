package com.kazumaproject.markdownhelperkeyboard.zeroquery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ZeroQueryProviderTest {

    @Test
    fun lookup_returnsNormalZeroQuerySuggestionWithPrimaryGreetingFirst() {
        val values = provider().lookup("あけまして").map { it.value }

        assertTrue(values.isNotEmpty())
        assertEquals("おめでとうございます", values.first())
        assertTrue(values.contains("おめでとう"))
    }

    @Test
    fun lookup_returnsBundledCorpusBigramsAndCuratedPhrases() {
        val p = provider()

        val otsukare = p.lookup("お疲れ様").map { it.value }
        assertEquals(listOf("です", "でした"), otsukare.take(2))

        val kakunin = p.lookup("ご確認").map { it.value }
        assertTrue(kakunin.contains("ください"))
        assertTrue(kakunin.contains("お願いします"))

        val kanousei = p.lookup("可能性").map { it.value }
        assertTrue(kanousei.contains("あります"))
        assertTrue(kanousei.contains("高い"))

        val dinner = p.lookup("晩御飯は").map { it.value }
        assertTrue(dinner.isNotEmpty())
    }

    @Test
    fun lookupContextual_resolvesTrigramsAndClippedLeftContext() {
        val p = provider()

        val thanks = p.lookupContextual(
            currentKey = "ありがとう",
            previousKey = "いつも",
        ).map { it.value }
        assertEquals("ございます", thanks.first())

        val clipped = p.lookupContextual(
            currentKey = "ありがとう",
            previousKey = "今日はいつも",
        ).map { it.value }
        assertEquals("ございます", clipped.first())

        val businessTrigram = p.lookupContextual(
            currentKey = "ほど",
            previousKey = "ご確認の",
        ).map { it.value }
        assertEquals("よろしくお願いいたします", businessTrigram.first())

        val rainTrigram = p.lookupContextual(
            currentKey = "降って",
            previousKey = "雨が",
        ).map { it.value }
        assertTrue(rainTrigram.contains("きました"))
    }

    @Test
    fun lookupContextual_supportsBoundaryAwareCompoundBackoffAndBlocksFalseSplits() {
        val p = provider()

        // Valid particle-boundary backoff: "資料をご確認" -> "ご確認" -> ["ください", "お願いします", ...]
        val compound = p.lookup("資料をご確認").map { it.value }
        assertTrue(compound.contains("ください"))
        assertTrue(compound.contains("お願いします"))

        // Multi-clause voice/live-conversion sentence & oversized paste must still reach tail "ご確認" in O(1)
        val multiClause = p.lookup("先日はお忙しい中資料をご確認").map { it.value }
        assertTrue(multiClause.contains("ください"))
        assertTrue(multiClause.contains("お願いします"))

        val hugePaste = p.lookup("あ".repeat(10_000) + "資料をご確認").map { it.value }
        assertTrue(hugePaste.contains("ください"))

        // Short 2-char hiragana suffix false match must be blocked: "たから" must NOT match "から"
        assertEquals(emptyList<String>(), p.lookup("たから").map { it.value })

        // Contiguous Kanji run must NOT split mid-word (`東|京都` or `無|関心`)
        assertFalse(extractBoundaryAwareSuffixes("東京都").contains("京都"))
        assertFalse(extractBoundaryAwareSuffixes("無関心").contains("関心"))
        assertFalse(extractBoundaryAwareSuffixes("インターネット").contains("ーネット"))
        assertFalse(extractBoundaryAwareSuffixes("インターネット").contains("ネット"))
    }

    @Test
    fun lookup_supportsTrailingNumberCountersAndBlocksAsciiModelIdentifiers() {
        val p = provider()

        val dateDay = p.lookup("3月15").map { it.value }
        assertEquals("日", dateDay.first())
        // Must not redundantly suggest "月" immediately after "3月15"
        assertFalse(dateDay.contains("月"))

        val yearMonth = p.lookup("2026年12").map { it.value }
        assertEquals("月", yearMonth.first())
        assertFalse(yearMonth.contains("年"))

        val approx = p.lookup("約30").map { it.value }
        assertTrue(approx.contains("分"))

        // ASCII model/format identifiers must NOT trigger Japanese counter suffixes
        assertFalse(p.lookup("MP3").any { it.type == ZeroQueryType.NumberSuffix })
        assertFalse(p.lookup("iPhone15").any { it.type == ZeroQueryType.NumberSuffix })
        assertFalse(p.lookup("v1.2").any { it.type == ZeroQueryType.NumberSuffix })
    }

    @Test
    fun lookup_normalizesFullWidthAsciiInNgramLookupAndOrdersWordsAheadOfEmoji() {
        val p = provider()

        assertTrue(p.lookup("ＱＲ").map { it.value }.contains("コード"))

        val thanksAll = p.lookupContextual(currentKey = "ありがとう", wordOnly = false)
        val firstWordIdx = thanksAll.indexOfFirst { it.value == "ございます" }
        val firstEmojiIdx = thanksAll.indexOfFirst { it.type == ZeroQueryType.Emoji }
        assertTrue(firstWordIdx >= 0)
        if (firstEmojiIdx >= 0) {
            assertTrue("Words must appear ahead of emoji", firstWordIdx < firstEmojiIdx)
        }

        val thanksWordOnly = p.lookupContextual(currentKey = "ありがとう", wordOnly = true)
        assertTrue(thanksWordOnly.all { it.isWordOrNumberContinuation })
        assertFalse(thanksWordOnly.any { it.type == ZeroQueryType.Emoji || it.type == ZeroQueryType.Emoticon })
    }

    @Test
    fun lookup_returnsNumberZeroQuerySuggestionInExpectedOrder() {
        val values = provider().lookup("30").map { it.value }

        assertEquals(listOf("分", "日", "年", "歳", "代"), values.take(5))
    }

    @Test
    fun lookup_returnsNumberZeroQuerySuggestionFor10() {
        val values = provider().lookup("10").map { it.value }

        assertEquals(listOf("分", "時", "月", "年", "個"), values.take(5))
    }

    @Test
    fun lookup_normalizesFullWidthNumberKey() {
        val provider = provider()

        assertEquals(
            provider.lookup("10").map { it.value },
            provider.lookup("１０").map { it.value }
        )
    }

    @Test
    fun lookup_appendsDefaultNumberSuffix() {
        val values = provider().lookup("30").map { it.value }

        assertTrue(values.contains("円"))
        assertTrue(values.indexOf("円") > values.indexOf("分"))
    }

    @Test
    fun lookup_deduplicatesPreservingOrder() {
        val values = provider().lookup("30").map { it.value }

        assertEquals(values.distinct(), values)
        assertEquals(listOf("分", "日", "年", "歳", "代"), values.take(5))
    }

    @Test
    fun lookup_filtersBlankSuggestions() {
        val values = provider().lookup("30").map { it.value }

        assertFalse(values.any { it.isBlank() })
    }

    @Test
    fun getIfEnabled_doesNotInitializeProviderWhenDisabledAndReleasesCleanly() {
        var factoryCalled = false
        val holder = LazyZeroQueryProvider {
            factoryCalled = true
            ZeroQueryProvider(
                object : ZeroQueryAssetReader {
                    override fun readBytes(path: String): ByteArray =
                        error("Reader must not be touched while zero-query is disabled")
                }
            )
        }

        assertNull(holder.getIfEnabled(enabled = false))
        assertFalse(factoryCalled)
        assertFalse(holder.isInitialized)

        assertNotNull(holder.getIfEnabled(enabled = true))
        assertTrue(holder.isInitialized)
        holder.release()
        assertFalse(holder.isInitialized)
    }

    @Test
    fun particleToggleFiltersNumberSuffixesAndPreservesCounters() {
        val p = provider()
        val particles = setOf("から", "まで", "より")
        for (key in listOf("0", "０", "30", "約0")) {
            val enabled = p.lookupContextual(key).map { it.value }
            val disabled = p.lookupContextual(key, includeParticlesAndPunctuation = false).map { it.value }
            assertTrue(key, enabled.containsAll(listOf("から", "まで")))
            assertFalse(key, disabled.any { it in particles })
            assertTrue(key, disabled.containsAll(listOf("円", "分", "人")))
        }
        val trailing = p.lookupContextual("約0", includeParticlesAndPunctuation = false)
        assertEquals(10, trailing.size)
        assertTrue(p.lookupContextual("1", includeParticlesAndPunctuation = false).any { it.value == "つ" })
    }

    @Test
    fun particleToggleFiltersNormalAndContextualMozcHits() {
        val p = provider()
        for ((key, previousKey) in listOf("都合に" to null, "に" to "都合")) {
            val enabled = p.lookupContextual(key, previousKey, wordOnly = true)
            val disabled = p.lookupContextual(
                key, previousKey, wordOnly = true, includeParticlesAndPunctuation = false,
            )
            assertTrue(enabled.any { it.value == "より" })
            assertFalse(disabled.any { it.value == "より" })
            assertTrue(disabled.any { it.value == "よっては" })
        }
    }

    @Test
    fun punctuationToggleAlsoAppliesToCuratedEntries() {
        val p = provider()
        val key = "お詫び申し上げます"
        assertTrue(p.lookupContextual(key).any { it.value == "。" })
        assertFalse(p.lookupContextual(key, includeParticlesAndPunctuation = false).any { it.value == "。" })
        assertTrue(p.lookupContextual("ご確認", includeParticlesAndPunctuation = false)
            .any { it.value == "お願いします" })
    }

    @Test
    fun lookupContextual_supportsGboardStyleParticlesAndPunctuationAndRespectsToggle() {
        val p = provider()

        // 1. Bare nouns & pronouns suggest corpus-appropriate particles when enabled
        val watashiOn = p.lookupContextual("私", includeParticlesAndPunctuation = true).map { it.value }
        assertTrue(watashiOn.take(4).contains("は"))
        assertTrue(watashiOn.take(4).contains("の"))
        val watashiOff = p.lookupContextual("私", includeParticlesAndPunctuation = false).map { it.value }
        assertFalse(watashiOff.contains("は"))
        assertFalse(watashiOff.contains("の"))

        val gohanOn = p.lookupContextual("ご飯", includeParticlesAndPunctuation = true).map { it.value }
        assertTrue(gohanOn.take(3).contains("を"))
        val gohanOff = p.lookupContextual("ご飯", includeParticlesAndPunctuation = false).map { it.value }
        assertFalse(gohanOff.contains("を"))
        assertTrue(gohanOff.contains("食べる"))

        // 2. Corpus place nouns & true OOV proper nouns/honorifics receive particles without double-particles
        val stationOn = p.lookupContextual("渋谷駅", includeParticlesAndPunctuation = true).map { it.value }
        assertTrue(stationOn.any { it in setOf("の", "に", "から", "で", "は") })

        val trueOovNoun = p.lookupContextual("スミレキーボード", includeParticlesAndPunctuation = true).map { it.value }
        assertTrue(trueOovNoun.contains("は"))
        assertTrue(trueOovNoun.contains("を"))
        assertTrue(p.lookupContextual("スミレキーボード", includeParticlesAndPunctuation = false).isEmpty())

        val oovPerson = p.lookupContextual("山田さん", includeParticlesAndPunctuation = true).map { it.value }
        assertTrue(oovPerson.contains("は"))
        assertTrue(oovPerson.contains("に"))

        // Already particle-marked chunks must NEVER suggest bare double case particles (`*私はは`, `*資料をが`)
        val alreadyMarked = p.lookupContextual("資料を", includeParticlesAndPunctuation = true).map { it.value }
        assertFalse(alreadyMarked.contains("は"))
        assertFalse(alreadyMarked.contains("が"))
        assertFalse(alreadyMarked.contains("を"))

        // 3. Terminal predicates, questions, and conjunctions suggest context-appropriate punctuation
        val politeEnd = p.lookupContextual("お疲れ様です", includeParticlesAndPunctuation = true).map { it.value }
        assertEquals("。", politeEnd.first())
        assertTrue(politeEnd.contains("、"))
        assertTrue(p.lookupContextual("お疲れ様です", includeParticlesAndPunctuation = false).isEmpty())

        val questionEnd = p.lookupContextual("いかがでしょうか", includeParticlesAndPunctuation = true).map { it.value }
        assertEquals("？", questionEnd.first())

        val conjunction = p.lookupContextual("しかし", includeParticlesAndPunctuation = true).map { it.value }
        assertTrue(conjunction.contains("、"))

        // 4. Punctuation-only mode for post-terminal-predicate tap
        val punctOnly = p.lookupContextual("ございます", includeParticlesAndPunctuation = true, punctuationOnly = true)
            .map { it.value }
        assertEquals(listOf("。", "、", "！", "？"), punctOnly)

        // 5. Surrogate pair (emoji / supplementary Kanji) right at the 12-char left-context window boundary must never corrupt UTF-8 trigram lookup
        val emojiBoundaryPrev = "😊" + "あいうえおかきく" + "いつも" // 2 + 8 + 3 = 13 UTF-16 chars -> 13 - 12 = index 1 (low surrogate of '😊'!)
        val emojiTrigram = p.lookupContextual(
            currentKey = "ありがとう",
            previousKey = emojiBoundaryPrev,
        ).map { it.value }
        assertEquals("ございます", emojiTrigram.first())

        // 6. Corrupted ZQNG binary is strictly rejected by PackedZeroQueryNgramDictionary.read,
        // while ZeroQueryProvider degrades gracefully without crashing!
        val context = ApplicationProvider.getApplicationContext<Context>()
        val realReader = AndroidZeroQueryAssetReader(context.assets)
        val corruptedBytes = realReader.readBytes(ZERO_QUERY_NGRAM_ASSET_PATH).copyOf()
        val buf = java.nio.ByteBuffer.wrap(corruptedBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.putInt(32 + 4, corruptedBytes.size) // non-monotonic interior string offset
        val crc = java.util.zip.CRC32().apply {
            update(corruptedBytes, 32, corruptedBytes.size - 32)
        }.value.toInt()
        buf.putInt(24, crc)
        var threwOnCorruptedRead = false
        try {
            PackedZeroQueryNgramDictionary.read(corruptedBytes)
        } catch (_: IllegalArgumentException) {
            threwOnCorruptedRead = true
        }
        assertTrue("PackedZeroQueryNgramDictionary.read must reject crafted non-monotonic offsets", threwOnCorruptedRead)

        val fallbackProvider = ZeroQueryProvider(
            object : ZeroQueryAssetReader {
                override fun readBytes(path: String): ByteArray =
                    if (path == ZERO_QUERY_NGRAM_ASSET_PATH) corruptedBytes else realReader.readBytes(path)
            }
        )
        assertEquals("おめでとうございます", fallbackProvider.lookup("あけまして").first().value)
    }

    private fun provider(): ZeroQueryProvider {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return ZeroQueryProvider(AndroidZeroQueryAssetReader(context.assets))
    }
}
