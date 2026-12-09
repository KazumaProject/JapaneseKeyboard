package com.kazumaproject.markdownhelperkeyboard.kana_typo

import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.GsonBuilder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Real-device ARM64 NEON resource & latency profiler for `kana_typo_flick_v4.4`.
 * Measures cold-init latency, native/RSS/PSS memory delta, 100-sentence continuous inference
 * latency percentiles, and leak-freedom across sustained usage.
 */
@RunWith(AndroidJUnit4::class)
class KanaTypoDeviceProfileTest {

    private fun readVmRssKb(): Long {
        val status = runCatching { File("/proc/self/status").readText() }.getOrDefault("")
        val line = status.lineSequence().firstOrNull { it.startsWith("VmRSS:") } ?: return -1L
        return line.replace(Regex("[^0-9]"), "").toLongOrNull() ?: -1L
    }

    private fun captureMemory(): Map<String, Long> {
        System.gc()
        Thread.sleep(80)
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        return linkedMapOf(
            "vm_rss_kb" to readVmRssKb(),
            "total_pss_kb" to mi.totalPss.toLong(),
            "native_pss_kb" to mi.nativePss.toLong(),
            "dalvik_pss_kb" to mi.dalvikPss.toLong(),
            "native_heap_alloc_kb" to (Debug.getNativeHeapAllocatedSize() / 1024L),
        )
    }

    @Test
    fun profileNeonMemoryInitAndContinuousLatency() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val memBefore = captureMemory()

        val corrector = KanaTypoCorrector.fromContext(context)
        val tInit0 = System.nanoTime()
        val warmupRes = corrector.correctTopK("よろしくおねがいしみす", KanaTypoMode.FLICK)
        val coldInitMs = (System.nanoTime() - tInit0) / 1_000_000.0
        assertTrue("Cold init should produce correction for よろしくおねがいしみす", warmupRes.hasCorrections)

        val memAfterLoad = captureMemory()

        val corpus = listOf(
            "おはよう",
            "こんにちは",
            "ありがとうございます",
            "よろしくおねがいしす",
            "じかんをへんこうしみす",
            "しゃしんをとったのであくら",
            "にもつをうけとりしたま",
            "かいぎのじかんをへんこうしすま",
            "しりょうをおくりみす",
            "きょうはあめがふってろ",
            "えびでたいをつる",
            "わたしのなまえはなかのです",
            "わたしのなまえはながのです",
            "かれがくるまでまつ",
            "しゅうまつはうちでのんびりします",
            "おなかがすいたからなにかたべたい",
            "あしたのあさ9じにしぶやえきでまちあわせ",
            "でんしゃがおくれていてまにあわない",
            "かぜをひかないようにあたたかくしてくだい",
            "くうこうまでばすでいきす",
            "すくりーんしょっとをおくっだ",
            "ありりがとうございます",
            "こんんにちは",
            "およはうございます",
            "うちちまがいをなおす",
        )

        val latenciesMs = ArrayList<Double>(100)
        val tLoop0 = System.nanoTime()
        for (i in 0 until 100) {
            val inp = corpus[i % corpus.size]
            val t0 = System.nanoTime()
            corrector.correctTopK(inp, KanaTypoMode.FLICK)
            latenciesMs.add((System.nanoTime() - t0) / 1_000_000.0)
        }
        val total100Ms = (System.nanoTime() - tLoop0) / 1_000_000.0

        val memAfter100 = captureMemory()
        corrector.close()
        val memAfterClose = captureMemory()

        val sorted = latenciesMs.sorted()
        fun pct(p: Double): Double {
            val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
            return sorted[idx]
        }
        val within8ms = sorted.count { it <= 8.33 }
        val within16ms = sorted.count { it <= 16.67 }

        val report = linkedMapOf<String, Any>(
            "device_model" to android.os.Build.MODEL,
            "abi" to (android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"),
            "cold_init_plus_first_infer_ms" to coldInitMs,
            "total_100_runs_ms" to total100Ms,
            "latency_ms" to linkedMapOf(
                "avg" to latenciesMs.average(),
                "p50" to pct(0.50),
                "p90" to pct(0.90),
                "p95" to pct(0.95),
                "p99" to pct(0.99),
                "max" to sorted.last(),
                "within_8_33ms_120hz" to within8ms,
                "within_16_67ms_60hz" to within16ms,
            ),
            "memory_before_kb" to memBefore,
            "memory_after_load_kb" to memAfterLoad,
            "memory_after_100_runs_kb" to memAfter100,
            "memory_after_close_kb" to memAfterClose,
            "load_delta_kb" to linkedMapOf(
                "vm_rss_kb" to (memAfterLoad["vm_rss_kb"]!! - memBefore["vm_rss_kb"]!!),
                "total_pss_kb" to (memAfterLoad["total_pss_kb"]!! - memBefore["total_pss_kb"]!!),
                "native_pss_kb" to (memAfterLoad["native_pss_kb"]!! - memBefore["native_pss_kb"]!!),
            ),
            "leak_100_runs_delta_kb" to linkedMapOf(
                "vm_rss_kb" to (memAfter100["vm_rss_kb"]!! - memAfterLoad["vm_rss_kb"]!!),
                "native_pss_kb" to (memAfter100["native_pss_kb"]!! - memAfterLoad["native_pss_kb"]!!),
            ),
        )

        val outDir = context.getExternalFilesDir(null) ?: context.filesDir
        val outFile = File(outDir, "pixel6_profile_v4_4.json")
        outFile.writeText(GsonBuilder().setPrettyPrinting().create().toJson(report))

        assertTrue("ARM64 NEON p50 must be <= 20.0ms, got ${pct(0.50)}", pct(0.50) <= 20.0)
        assertTrue("ARM64 NEON p95 must be <= 40.0ms, got ${pct(0.95)}", pct(0.95) <= 40.0)
        val nativeLoadDeltaKb = memAfterLoad["native_pss_kb"]!! - memBefore["native_pss_kb"]!!
        assertTrue("Native PSS load delta must be <= 8192 KB, got $nativeLoadDeltaKb KB", nativeLoadDeltaKb <= 8192L)
        val nativeHeapLeakKb = memAfter100["native_heap_alloc_kb"]!! - memAfterLoad["native_heap_alloc_kb"]!!
        assertTrue("Native heap growth over 100 runs must be <= 512 KB, got $nativeHeapLeakKb KB", nativeHeapLeakKb <= 512L)
    }
}
