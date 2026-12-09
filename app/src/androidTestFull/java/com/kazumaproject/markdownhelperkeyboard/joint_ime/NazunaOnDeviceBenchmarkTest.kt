package com.kazumaproject.markdownhelperkeyboard.joint_ime

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.ai.ImeRerankerEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Real-device Pixel 6 latency (load, P50/P95/mean/max for K=8) and memory (VmRSS & PSS delta)
 * benchmark across Nazuna XSmall / Small (Q4_K_M and Q8_0) GGUF artifacts.
 */
@RunWith(AndroidJUnit4::class)
class NazunaOnDeviceBenchmarkTest {

    private fun readVmRssKb(): Long {
        val status = File("/proc/self/status").readText()
        val line = status.lineSequence().firstOrNull { it.startsWith("VmRSS:") } ?: return -1L
        return line.replace("VmRSS:", "").replace("kB", "").trim().toLongOrNull() ?: -1L
    }

    private fun readTotalPssKb(): Long {
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        return mi.totalPss.toLong()
    }

    @Test
    fun measureNazunaLatencyAndMemoryOnDevice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val benchDir = File(context.filesDir, "nazuna_bench")
        val models = listOf(
            "nazuna-xsmall-q4_k_m.gguf",
            "nazuna-xsmall-q8_0.gguf",
            "nazuna-small-q4_k_m.gguf",
            "nazuna-small-q8_0.gguf",
        ).map { File(benchDir, it) }.filter { it.isFile && it.length() > 0L }

        assertTrue("No benchmark GGUFs found in ${benchDir.absolutePath}", models.isNotEmpty())

        data class Query(
            val left: String,
            val right: String,
            val reading: String,
            val cands: List<String>,
        )

        val queries = listOf(
            Query("服を", "", "きる", listOf("切る", "着る", "きる", "斬る", "吉", "伐る", "ギル", "くる")),
            Query("", "金額", "こうけい", listOf("光景", "後継", "口径", "合計", "後傾", "工芸", "後景", "公開")),
            Query("展望台からの", "", "こうけい", listOf("光景", "後継", "口径", "合計", "後傾", "工芸", "後景", "公開")),
            Query("布でフルートを", "", "ふく", listOf("服", "副", "福", "ふく", "吹く", "複", "拭く", "復")),
            Query("昨日デパートで新しいコートを買ったので今日さっそく", "", "きる", listOf("切る", "着る", "きる", "斬る", "吉", "伐る", "ギル", "くる")),
        )

        for (modelFile in models) {
            System.gc()
            Thread.sleep(250)
            val rssBeforeKb = readVmRssKb()
            val pssBeforeKb = readTotalPssKb()

            val scorer = AiRuntimeProseLmScorer(
                defaultThreads = 2,
                preferredMode = ImeRerankerEngine.MODE_AUTO,
                defaultStyle = "standard",
            )
            val tLoad0 = System.nanoTime()
            val loaded = scorer.load(modelFile.absolutePath, threads = 2)
            val loadMs = (System.nanoTime() - tLoad0) / 1e6
            assertTrue("Failed to load ${modelFile.name}", loaded)

            // Warmup (3 calls)
            for (i in 0 until 3) {
                val q = queries[i % queries.size]
                scorer.scoreCandidates(q.left, q.right, q.reading, q.cands, style = "standard", timeoutMs = 2000L)
            }

            // Measured (20 calls = 4 full rounds across all 5 K=8 queries)
            val latencies = ArrayList<Double>(20)
            for (round in 0 until 4) {
                for (q in queries) {
                    val t0 = System.nanoTime()
                    val result = scorer.scoreCandidates(
                        q.left,
                        q.right,
                        q.reading,
                        q.cands,
                        style = "standard",
                        timeoutMs = 2000L,
                    )
                    val dt = (System.nanoTime() - t0) / 1e6
                    assertTrue(
                        "Null scores for ${modelFile.name}",
                        result != null && result.scores.size == q.cands.size && !result.timedOut,
                    )
                    latencies.add(dt)
                }
            }

            val rssAfterKb = readVmRssKb()
            val pssAfterKb = readTotalPssKb()
            scorer.close()
            System.gc()
            Thread.sleep(250)
            val rssUnloadKb = readVmRssKb()
            val pssUnloadKb = readTotalPssKb()

            val sorted = latencies.sorted()
            val p50 = sorted[sorted.size / 2]
            val p95 = sorted[((sorted.size - 1) * 0.95).toInt()]
            val mean = sorted.average()
            val max = sorted.last()

            Log.i(
                "NAZUNA_BENCH",
                String.format(
                    Locale.US,
                    "model=%s file=%.1fMB load=%.1fms K=8 p50=%.1fms mean=%.1fms p95=%.1fms max=%.1fms | " +
                        "rssDelta=+%.1fMB (%.1f->%.1f->%.1fMB) pssDelta=+%.1fMB (%.1f->%.1f->%.1fMB)",
                    modelFile.name,
                    modelFile.length() / (1024.0 * 1024.0),
                    loadMs,
                    p50,
                    mean,
                    p95,
                    max,
                    (rssAfterKb - rssBeforeKb) / 1024.0,
                    rssBeforeKb / 1024.0,
                    rssAfterKb / 1024.0,
                    rssUnloadKb / 1024.0,
                    (pssAfterKb - pssBeforeKb) / 1024.0,
                    pssBeforeKb / 1024.0,
                    pssAfterKb / 1024.0,
                    pssUnloadKb / 1024.0,
                ),
            )
        }
    }
}
