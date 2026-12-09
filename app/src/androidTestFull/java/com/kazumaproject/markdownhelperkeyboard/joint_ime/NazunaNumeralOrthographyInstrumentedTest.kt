package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.ai.ImeRerankerEngine
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.NumeralCounterOrthography
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.ime_service.di.KanaKanjiEngineEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Real-device end-to-end verification and latency measurement for Arabic/Kanji numeral+counter
 * orthography consistency across Layer A (C++ LOUDS + C++ Viterbi + SLXB v2) and Layer C
 * (bundled Nazuna `nazuna-xsmall-q4_k_m.gguf` with `[表記:標準]`, `[表記:かな]`, `[表記:硬め]`).
 */
@RunWith(AndroidJUnit4::class)
class NazunaNumeralOrthographyInstrumentedTest {

    @Test
    fun endToEndNumeralConsistencyAcrossStylesAndSafetyHomophones() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            KanaKanjiEngineEntryPoint::class.java,
        )
        val engine = entryPoint.kanaKanjiEngine()
        val userRepo = entryPoint.userDictionaryRepository()
        val modelFile = CandidateRerankerProvider.ensureModelReady(context)
        assertNotNull("Bundled Nazuna GGUF must be available", modelFile)

        // Match default production settings: threads=2, K=5.
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = 2,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        val reranker = ProseBayesianCandidateReranker(scorer)
        try {
            assertTrue("Failed to load Nazuna model", scorer.load(modelFile!!.absolutePath, threads = 2))

            suspend fun runPipeline(
                left: String,
                reading: String,
                style: String,
            ): Triple<List<String>, Double, Double> {
                val tA0 = System.nanoTime()
                val layerA = engine.getCandidates(
                    input = reading,
                    n = 16,
                    enabledDictionaryCategories = emptySet(),
                    userDictionaryRepository = userRepo,
                    learnRepository = null,
                    isOmissionSearchEnable = true,
                    enableTypoCorrectionJapaneseFlick = false,
                    typoCorrectionOffsetScore = 2500,
                    omissionSearchOffsetScore = 2000,
                    predictionConfig = PredictionConfig(),
                )
                val layerAMs = (System.nanoTime() - tA0) / 1e6

                val pool = JointCandidatePoolBuilder.buildPool(
                    rawInput = reading,
                    layerACandidates = layerA,
                    layerBVerified = emptyList(),
                    maxPoolSize = 5,
                )
                val tC0 = System.nanoTime()
                val reranked = reranker.rerank(
                    leftContext = left,
                    rightContext = "",
                    rawInput = reading,
                    style = style,
                    candidates = pool,
                    timeoutMs = 1_000L,
                )
                val layerCMs = (System.nanoTime() - tC0) / 1e6
                val merged = if (reranked != null) {
                    JointCandidatePoolBuilder.mergeRerankedWithRemainder(reranked, layerA)
                } else {
                    layerA
                }
                val finalList = NumeralCounterOrthography.applyPreferenceOrder(
                    candidates = merged,
                    reading = reading,
                    preferKanji = false,
                )
                return Triple(finalList.take(5).map { it.string }, layerAMs, layerCMs)
            }

            // Warmup once
            runPipeline("", "いっしゅうかん", "standard")

            data class NumeralCase(
                val left: String,
                val reading: String,
                val expectedArabic: String,
                val expectedKanji: String,
                /** Multi-digit times (`12時`, `9時20分`, `1時15分`) naturally stay Arabic even in `[表記:硬め]`. */
                val formalAllowsArabicTop1: Boolean = false,
            )

            val numeralCases = listOf(
                NumeralCase("", "いっしゅうかん", "1週間", "一週間"),
                NumeralCase("", "にしゅうかん", "2週間", "二週間"),
                NumeralCase("", "さんしゅうかん", "3週間", "三週間"),
                NumeralCase("", "よんしゅうかん", "4週間", "四週間"),
                NumeralCase("", "ごしゅうかん", "5週間", "五週間"),
                NumeralCase("", "ろくしゅうかん", "6週間", "六週間"),
                NumeralCase("", "ななしゅうかん", "7週間", "七週間"),
                NumeralCase("", "はっしゅうかん", "8週間", "八週間"),
                NumeralCase("", "きゅうしゅうかん", "9週間", "九週間"),
                NumeralCase("", "じゅっしゅうかん", "10週間", "十週間"),
                NumeralCase("", "いちじかん", "1時間", "一時間"),
                NumeralCase("", "にじかん", "2時間", "二時間"),
                NumeralCase("", "さんじかん", "3時間", "三時間"),
                NumeralCase("", "よじかん", "4時間", "四時間"),
                NumeralCase("", "いっかげつ", "1ヶ月", "一ヶ月"),
                NumeralCase("", "にかげつ", "2ヶ月", "二ヶ月"),
                NumeralCase("", "さんかげつ", "3ヶ月", "三ヶ月"),
                NumeralCase("", "いちねん", "1年", "一年"),
                NumeralCase("", "にねん", "2年", "二年"),
                NumeralCase("", "さんねん", "3年", "三年"),
                NumeralCase("", "いっかい", "1回", "一回"),
                NumeralCase("", "いっこ", "1個", "一個"),
                NumeralCase("", "じゅっぷん", "10分", "十分"),
                NumeralCase("", "ごふん", "5分", "五分", formalAllowsArabicTop1 = true),
                NumeralCase("", "ろくじ", "6時", "六時"),
                NumeralCase("", "しちじ", "7時", "七時"),
                NumeralCase("", "はちじ", "8時", "八時"),
                NumeralCase("", "じゅういちじ", "11時", "十一時", formalAllowsArabicTop1 = true),
                NumeralCase("", "じゅうにじ", "12時", "十二時", formalAllowsArabicTop1 = true),
                NumeralCase("", "いちじはん", "1時半", "一時半"),
                NumeralCase("", "よじはん", "4時半", "四時半"),
                NumeralCase("", "くじはん", "9時半", "九時半"),
                NumeralCase("", "じゅうにじはん", "12時半", "十二時半", formalAllowsArabicTop1 = true),
                NumeralCase("", "よじごふん", "4時5分", "四時五分"),
                NumeralCase("", "よじじゅっぷん", "4時10分", "四時十分"),
                NumeralCase("", "さんじごふん", "3時5分", "三時五分"),
                NumeralCase("", "くじにじゅっぷん", "9時20分", "九時二十分", formalAllowsArabicTop1 = true),
                NumeralCase("", "いちじじゅうごふん", "1時15分", "一時十五分", formalAllowsArabicTop1 = true),
                NumeralCase("", "ごぜんくじ", "午前9時", "午前九時"),
                NumeralCase("", "ごごよじ", "午後4時", "午後四時"),
                NumeralCase("", "ごごさんじはん", "午後3時半", "午後三時半"),
                NumeralCase("", "よじごふんにおきる", "4時5分に起きる", "四時五分に起きる"),
                NumeralCase("", "よじにいきます", "4時に行きます", "四時に行きます"),
                NumeralCase("", "いっしゅうかんまえ", "1週間前", "一週間前"),
                NumeralCase("", "にしゅうかんかかります", "2週間かかります", "二週間かかります"),
                NumeralCase("あと", "いっしゅうかん", "1週間", "一週間"),
                NumeralCase("あと", "にしゅうかん", "2週間", "二週間"),
                // Newly expanded ordinals, counters, dates, and 2-digit numerals (11..99)
                NumeralCase("", "いちばんめ", "1番目", "一番目"),
                NumeralCase("", "にばんめ", "2番目", "二番目"),
                NumeralCase("", "さんばんめ", "3番目", "三番目"),
                NumeralCase("", "よんばんめ", "4番目", "四番目"),
                NumeralCase("", "じゅうばんめ", "10番目", "十番目"),
                NumeralCase("", "ひとつめ", "1つ目", "一つ目"),
                NumeralCase("", "いちにちめ", "1日目", "一日目"),
                NumeralCase("", "いちぎょうめ", "1行目", "一行目"),
                NumeralCase("", "いちい", "1位", "一位"),
                NumeralCase("", "さんい", "3位", "三位"),
                NumeralCase("", "だいいっかい", "第1回", "第一回"),
                NumeralCase("", "にばん", "2番", "二番"),
                NumeralCase("", "さんにん", "3人", "三人"),
                NumeralCase("", "じゅうにねん", "12年", "十二年"),
                NumeralCase("", "にじゅうねん", "20年", "二十年"),
                NumeralCase("", "いちがつ", "1月", "一月"),
                NumeralCase("", "じゅうにがつ", "12月", "十二月"),
                NumeralCase("", "いちがつついたち", "1月1日", "一月一日"),
                NumeralCase("", "さんがつみっか", "3月3日", "三月三日"),
            )

            var stdPass = 0
            var kanaPass = 0
            var formalPass = 0
            val layerALatencies = ArrayList<Double>()
            val layerCLatencies = ArrayList<Double>()

            for (c in numeralCases) {
                val (stdTop, aMsStd, cMsStd) = runPipeline(c.left, c.reading, "standard")
                val (kanaTop, _, _) = runPipeline(c.left, c.reading, "kana")
                val (formalTop, _, cMsFrm) = runPipeline(c.left, c.reading, "formal")
                layerALatencies.add(aMsStd)
                layerCLatencies.add(cMsStd)
                layerCLatencies.add(cMsFrm)

                val okStd = stdTop.firstOrNull() == c.expectedArabic && c.expectedKanji in stdTop.take(5)
                val okKana = kanaTop.firstOrNull() == c.expectedArabic && c.expectedKanji in kanaTop.take(5)
                val okFormal = formalTop.firstOrNull() == c.expectedArabic && c.expectedKanji in formalTop.take(5)
                if (okStd) stdPass++
                if (okKana) kanaPass++
                if (okFormal) formalPass++

                Log.i(
                    "NUMERAL_BENCH",
                    String.format(
                        Locale.US,
                        "case=%s%s | std=%s(ok=%b) | kana=%s(ok=%b) | formal=%s(ok=%b) | A=%.2fms C_std=%.1fms C_frm=%.1fms",
                        if (c.left.isEmpty()) "" else "[${c.left}]",
                        c.reading,
                        stdTop.take(2),
                        okStd,
                        kanaTop.take(2),
                        okKana,
                        formalTop.take(2),
                        okFormal,
                        aMsStd,
                        cMsStd,
                        cMsFrm,
                    ),
                )
            }

            // Safety homophones + idiomatic Kanji + proper noun under standard style.
            val safetyCases = listOf(
                "にほん" to "日本",
                "ごかい" to "誤解",
                "いちばん" to "一番",
                "ひとり" to "一人",
                "ふたり" to "二人",
                "いちにち" to "一日",
                "いちど" to "一度",
                "じゅうぶん" to "十分",
                "いっけんや" to "一軒家",
                "いっぽんみち" to "一本道",
                "さんみいったい" to "三位一体",
                "いっこう" to "一行",
                "ふたつへんじ" to "二つ返事",
                "やつあたり" to "八つ当たり",
                "みつあみ" to "三つ編み",
                "にほんにいきました" to "日本に行きました",
                "ごかいしました" to "誤解しました",
                "いちじ" to "一時",
                "にじ" to "虹",
                "ごじ" to "誤字",
                "くじ" to "くじ",
                "いちじてき" to "一時的",
                "いちじき" to "一時期",
                "にじげん" to "二次元",
                "よじじゅくご" to "四字熟語",
                "ごじだつじ" to "誤字脱字",
                "わたしのなまえはなかのです" to "私の名前は中野です",
            )
            var safePass = 0
            for ((reading, expected) in safetyCases) {
                val (top, aMs, cMs) = runPipeline("", reading, "standard")
                val ok = top.firstOrNull() == expected
                if (ok) safePass++
                Log.i(
                    "NUMERAL_BENCH",
                    String.format(
                        Locale.US,
                        "SAFE %s => %s expected=%s ok=%b (A=%.2fms C=%.1fms)",
                        reading,
                        top.take(3),
                        expected,
                        ok,
                        aMs,
                        cMs,
                    ),
                )
            }

            // Microbenchmark NumeralCounterOrthography.normalize() overhead (1000 iterations).
            val numeralSample = engine.getCandidates(
                input = "いっしゅうかん",
                n = 16,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userRepo,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = false,
                typoCorrectionOffsetScore = 2500,
                omissionSearchOffsetScore = 2000,
                predictionConfig = PredictionConfig(),
            )
            val nonNumeralSample = engine.getCandidates(
                input = "わたしのなまえはなかのです",
                n = 16,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userRepo,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = false,
                typoCorrectionOffsetScore = 2500,
                omissionSearchOffsetScore = 2000,
                predictionConfig = PredictionConfig(),
            )
            val ordinalSample = engine.getCandidates(
                input = "いちばんめ",
                n = 16,
                enabledDictionaryCategories = emptySet(),
                userDictionaryRepository = userRepo,
                learnRepository = null,
                isOmissionSearchEnable = true,
                enableTypoCorrectionJapaneseFlick = false,
                typoCorrectionOffsetScore = 2500,
                omissionSearchOffsetScore = 2000,
                predictionConfig = PredictionConfig(),
            )
            repeat(100) {
                NumeralCounterOrthography.normalize("いっしゅうかん", numeralSample)
                NumeralCounterOrthography.normalize("いちばんめ", ordinalSample)
                NumeralCounterOrthography.normalize("わたしのなまえはなかのです", nonNumeralSample)
            }
            val tNum0 = System.nanoTime()
            repeat(1000) { NumeralCounterOrthography.normalize("いっしゅうかん", numeralSample) }
            val normNumeralUs = (System.nanoTime() - tNum0) / 1_000_000.0
            val tOrd0 = System.nanoTime()
            repeat(1000) { NumeralCounterOrthography.normalize("いちばんめ", ordinalSample) }
            val normOrdinalUs = (System.nanoTime() - tOrd0) / 1_000_000.0
            val tNon0 = System.nanoTime()
            repeat(1000) { NumeralCounterOrthography.normalize("わたしのなまえはなかのです", nonNumeralSample) }
            val normNonNumeralUs = (System.nanoTime() - tNon0) / 1_000_000.0

            // Measure process memory (Java heap, Native heap, PSS) after full benchmark.
            Runtime.getRuntime().gc()
            val runtime = Runtime.getRuntime()
            val javaHeapUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024.0 * 1024.0)
            val nativeHeapAllocMb = Debug.getNativeHeapAllocatedSize() / (1024.0 * 1024.0)
            val memInfo = Debug.MemoryInfo()
            Debug.getMemoryInfo(memInfo)
            val totalPssMb = memInfo.totalPss / 1024.0
            val dalvikPssMb = memInfo.dalvikPss / 1024.0
            val nativePssMb = memInfo.nativePss / 1024.0

            layerALatencies.sort()
            layerCLatencies.sort()
            val aP50 = layerALatencies[layerALatencies.size / 2]
            val aP95 = layerALatencies[(layerALatencies.size * 95) / 100]
            val aAvg = layerALatencies.average()
            val cP50 = layerCLatencies[layerCLatencies.size / 2]
            val cP95 = layerCLatencies[(layerCLatencies.size * 95) / 100]
            val cAvg = layerCLatencies.average()

            Log.i(
                "NUMERAL_BENCH",
                String.format(
                    Locale.US,
                    "SUMMARY std=%d/%d kana=%d/%d formal=%d/%d safe=%d/%d | LayerA p50=%.2fms p95=%.2fms avg=%.2fms | LayerC p50=%.1fms p95=%.1fms avg=%.1fms | norm_week=%.1fus norm_ordinal=%.1fus norm_non_numeral=%.2fus | mem javaHeap=%.1fMiB nativeHeap=%.1fMiB totalPss=%.1fMiB(dalvik=%.1fMiB,native=%.1fMiB)",
                    stdPass,
                    numeralCases.size,
                    kanaPass,
                    numeralCases.size,
                    formalPass,
                    numeralCases.size,
                    safePass,
                    safetyCases.size,
                    aP50,
                    aP95,
                    aAvg,
                    cP50,
                    cP95,
                    cAvg,
                    normNumeralUs,
                    normOrdinalUs,
                    normNonNumeralUs,
                    javaHeapUsedMb,
                    nativeHeapAllocMb,
                    totalPssMb,
                    dalvikPssMb,
                    nativePssMb,
                ),
            )

            assertEquals("Standard style consistency must be 100%", numeralCases.size, stdPass)
            assertEquals("Kana style consistency must be 100%", numeralCases.size, kanaPass)
            assertEquals("Formal style consistency must be 100%", numeralCases.size, formalPass)
            assertEquals("Safety homophones & proper noun guard must be 100%", safetyCases.size, safePass)
        } finally {
            scorer.unload()
        }
    }
}
