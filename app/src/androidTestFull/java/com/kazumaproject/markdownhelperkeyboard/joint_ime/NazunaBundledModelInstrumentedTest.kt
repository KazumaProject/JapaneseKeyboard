package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.ai.ImeRerankerEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Deterministic end-to-end Android instrumentation test for bundled **Nazuna** (`nazuna-xsmall-q4_k_m.gguf`)
 * + real native `libkeyboard_ai.so` (`ime::FimReranker` / `RerankMode::PROSE`).
 *
 * Intentionally runs pure Kotlin + JNI without IME UI/animation dependencies so CI verification
 * on Android emulators is fast (< 10s test execution) and 100% flake-free.
 */
@RunWith(AndroidJUnit4::class)
class NazunaBundledModelInstrumentedTest {

    @Test
    fun bundledNazunaExtractsLoadsAndScoresContextAndHomophones() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        assertTrue(
            "Bundled Nazuna asset ${CandidateRerankerProvider.BUNDLED_ASSET_PATH} must exist in Full APK",
            CandidateRerankerProvider.hasBundledModelAsset(context),
        )
        val modelFile = CandidateRerankerProvider.ensureModelReady(context)
        assertNotNull("Failed to extract bundled Nazuna GGUF", modelFile)
        assertTrue(
            "Extracted Nazuna GGUF is missing or too small: ${modelFile?.absolutePath} (${modelFile?.length()})",
            modelFile!!.isFile && modelFile.length() > 10_000_000L,
        )

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val scorer = AiRuntimeProseLmScorer(
            defaultThreads = threads,
            preferredMode = ImeRerankerEngine.MODE_AUTO,
            defaultStyle = "standard",
        )
        try {
            val tLoad0 = System.nanoTime()
            val loaded = scorer.load(modelFile.absolutePath, threads = threads)
            val loadMs = (System.nanoTime() - tLoad0) / 1e6
            assertTrue("Failed to load ${modelFile.absolutePath}", loaded)
            assertEquals(
                "Bundled Nazuna must initialize in PROSE mode",
                ImeRerankerEngine.MODE_PROSE,
                scorer.effectiveMode(),
            )
            Log.i(
                "NAZUNA_CI",
                String.format(
                    Locale.US,
                    "loaded=%s size=%.1fMiB threads=%d loadMs=%.1f mode=%d",
                    modelFile.name,
                    modelFile.length() / (1024.0 * 1024.0),
                    threads,
                    loadMs,
                    scorer.effectiveMode(),
                ),
            )

            data class ScorePair(
                val label: String,
                val left: String,
                val right: String,
                val reading: String,
                val expectedWinner: String,
                val trap: String,
            )

            val cases = listOf(
                ScorePair("left_wear", "服を", "", "きる", "着る", "切る"),
                ScorePair("left_cut", "紙を", "", "きる", "切る", "着る"),
                ScorePair("left_photo", "写真を", "", "とる", "撮る", "取る"),
                ScorePair("left_seat", "席を", "", "とる", "取る", "撮る"),
                ScorePair("left_guitar", "ギターを", "", "ひく", "弾く", "引く"),
                ScorePair("left_cold", "風邪を", "", "ひく", "引く", "弾く"),
                ScorePair("right_total", "", "金額", "こうけい", "合計", "光景"),
                ScorePair("right_bridge", "", "を渡る", "はし", "橋", "箸"),
                ScorePair("right_chopsticks", "", "で食べる", "はし", "箸", "橋"),
                ScorePair("homophone_medicine", "", "", "かぜぐすりがよくききます", "風邪薬がよく効きます", "風邪薬がよく聞きます"),
                ScorePair("homophone_quake", "", "", "だいきぼなじしんがおきた", "大規模な地震が起きた", "大規模な自信が起きた"),
                ScorePair("homophone_photo", "", "", "かめらでしゃしんをとります", "カメラで写真を撮ります", "カメラで写真を取ります"),
            )

            for (c in cases) {
                val res = scorer.scoreCandidates(
                    leftContext = c.left,
                    rightContext = c.right,
                    rawInput = c.reading,
                    candidates = listOf(c.expectedWinner, c.trap),
                    style = "standard",
                    timeoutMs = 5_000L,
                )
                assertNotNull("Null score result for ${c.label}", res)
                assertTrue("Timed out scoring ${c.label}", !res!!.timedOut)
                assertEquals(2, res.scores.size)
                Log.i(
                    "NAZUNA_CI",
                    String.format(
                        Locale.US,
                        "case=%s %.1fms winner=%s(%.2f) trap=%s(%.2f) margin=%+.2f",
                        c.label,
                        res.elapsedMs,
                        c.expectedWinner,
                        res.scores[0],
                        c.trap,
                        res.scores[1],
                        res.scores[0] - res.scores[1],
                    ),
                )
                assertTrue(
                    "Nazuna failed ${c.label}: expected '${c.expectedWinner}' (${res.scores[0]}) > '${c.trap}' (${res.scores[1]})",
                    res.scores[0] > res.scores[1],
                )
            }
        } finally {
            scorer.close()
        }
    }
}
