package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers as Reflect
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DictionaryPrewarmCoordinatorTest {

    @Test
    fun prewarmAllRunsCoreEnglishAndNazunaInPriorityOrder() = runBlocking {
        val events = mutableListOf<String>()
        val coordinator = DictionaryPrewarmCoordinator(
            prepareCoreCache = {
                events += "core"
                true
            },
            shouldPrewarmEnglish = { true },
            prepareEnglishCache = {
                events += "english"
                true
            },
            shouldPrewarmNazuna = { true },
            prepareNazunaModel = {
                events += "nazuna"
                true
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val outcome = coordinator.prewarmAll()

        assertEquals(listOf("core", "english", "nazuna"), events)
        assertTrue(outcome.corePrepared)
        assertTrue(outcome.englishPrepared)
        assertTrue(outcome.nazunaPrepared)
    }

    @Test
    fun prewarmAllSkipsDisabledEnglishAndNazunaSteps() = runBlocking {
        val events = mutableListOf<String>()
        val coordinator = DictionaryPrewarmCoordinator(
            prepareCoreCache = {
                events += "core"
                true
            },
            shouldPrewarmEnglish = { false },
            prepareEnglishCache = {
                events += "english"
                true
            },
            shouldPrewarmNazuna = { false },
            prepareNazunaModel = {
                events += "nazuna"
                true
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val outcome = coordinator.prewarmAll()

        assertEquals(listOf("core"), events)
        assertTrue(outcome.corePrepared)
        assertFalse(outcome.englishPrepared)
        assertFalse(outcome.nazunaPrepared)
    }

    @Test
    fun prewarmAllIsolatesStepFailuresSoRemainingCachesStillPrepare() = runBlocking {
        val events = mutableListOf<String>()
        val coordinator = DictionaryPrewarmCoordinator(
            prepareCoreCache = {
                events += "core"
                error("simulated core I/O error")
            },
            shouldPrewarmEnglish = { true },
            prepareEnglishCache = {
                events += "english"
                true
            },
            shouldPrewarmNazuna = { true },
            prepareNazunaModel = {
                events += "nazuna"
                true
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val outcome = coordinator.prewarmAll()

        assertEquals(listOf("core", "english", "nazuna"), events)
        assertFalse(outcome.corePrepared)
        assertTrue(outcome.englishPrepared)
        assertTrue(outcome.nazunaPrepared)
    }

    @Test
    fun prewarmAllReportsNazunaPreparedFalseWhenModelPreparationReturnsFalse() = runBlocking {
        val coordinator = DictionaryPrewarmCoordinator(
            prepareCoreCache = { true },
            shouldPrewarmEnglish = { false },
            prepareEnglishCache = { false },
            shouldPrewarmNazuna = { true },
            prepareNazunaModel = { false },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val outcome = coordinator.prewarmAll()

        assertTrue(outcome.corePrepared)
        assertFalse(outcome.nazunaPrepared)
    }

    @Test
    fun shouldPrewarmNazunaRequiresSupportedEditionCpuAndPreference() {
        assertTrue(
            DictionaryPrewarmJobService.shouldPrewarmNazuna(
                isSupported = true,
                isCpuSupported = true,
                preferenceEnabled = true,
            ),
        )
        assertFalse(
            DictionaryPrewarmJobService.shouldPrewarmNazuna(
                isSupported = true,
                isCpuSupported = false,
                preferenceEnabled = true,
            ),
        )
        assertFalse(
            DictionaryPrewarmJobService.shouldPrewarmNazuna(
                isSupported = false,
                isCpuSupported = true,
                preferenceEnabled = true,
            ),
        )
        assertFalse(
            DictionaryPrewarmJobService.shouldPrewarmNazuna(
                isSupported = true,
                isCpuSupported = true,
                preferenceEnabled = false,
            ),
        )
    }

    @Test
    fun prewarmAllStopsBetweenStepsWhenCancelled() = runBlocking {
        val coreStarted = CountDownLatch(1)
        val englishRan = AtomicBoolean(false)
        val coordinator = DictionaryPrewarmCoordinator(
            prepareCoreCache = {
                coreStarted.countDown()
                delay(5_000L)
                true
            },
            shouldPrewarmEnglish = { true },
            prepareEnglishCache = {
                englishRan.set(true)
                true
            },
            shouldPrewarmNazuna = { false },
            prepareNazunaModel = { false },
            ioDispatcher = Dispatchers.Default,
        )

        var cancelled = false
        val job = launch(Dispatchers.Default) {
            try {
                coordinator.prewarmAll()
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        assertTrue(coreStarted.await(5, TimeUnit.SECONDS))
        job.cancelAndJoin()

        assertTrue(cancelled)
        assertFalse(englishRan.get())
    }

    @Test
    fun receiverSchedulesPrewarmJobImmediatelyOnMyPackageReplaced() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scheduler = context.getSystemService(JobScheduler::class.java)!!
        scheduler.cancelAll()

        DictionaryPrewarmReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        val scheduled = scheduler.allPendingJobs.find { it.id == DictionaryPrewarmJobService.JOB_ID }
        assertNotNull("Expected DictionaryPrewarmJobService to be scheduled", scheduled)
        assertEquals(DictionaryPrewarmJobService::class.java.name, scheduled?.service?.className)
        assertEquals(0L, scheduled?.maxExecutionDelayMillis)
    }

    @Test
    fun receiverIgnoresUnrelatedBroadcastActions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scheduler = context.getSystemService(JobScheduler::class.java)!!
        scheduler.cancelAll()

        DictionaryPrewarmReceiver().onReceive(context, Intent(Intent.ACTION_LOCALE_CHANGED))

        assertTrue(scheduler.allPendingJobs.isEmpty())
    }

    @Test
    fun jobServiceRunsCoordinatorAndFinishesJob() {
        val finishedLatch = CountDownLatch(1)
        val finishCount = AtomicInteger()
        val ranCore = AtomicBoolean(false)
        val service = Robolectric.buildService(DictionaryPrewarmJobService::class.java).create().get()
        service.finishJobCallback = { _, _ ->
            finishCount.incrementAndGet()
            finishedLatch.countDown()
        }
        service.coordinatorFactory = {
            DictionaryPrewarmCoordinator(
                prepareCoreCache = {
                    ranCore.set(true)
                    true
                },
                shouldPrewarmEnglish = { false },
                prepareEnglishCache = { false },
                shouldPrewarmNazuna = { false },
                prepareNazunaModel = { false },
            )
        }

        val params = mock<JobParameters>()
        assertTrue(service.onStartJob(params))
        assertTrue("Expected jobFinished to be called", finishedLatch.await(5, TimeUnit.SECONDS))
        assertTrue(ranCore.get())
        assertEquals(1, finishCount.get())
    }

    @Test
    fun jobServiceCancelsWorkAndDoesNotCallJobFinishedAfterOnStopJob() {
        val startedLatch = CountDownLatch(1)
        val allowStepReturn = CountDownLatch(1)
        val englishRan = AtomicBoolean(false)
        val finishCount = AtomicInteger()
        val service = Robolectric.buildService(DictionaryPrewarmJobService::class.java).create().get()
        service.finishJobCallback = { _, _ -> finishCount.incrementAndGet() }
        service.coordinatorFactory = {
            DictionaryPrewarmCoordinator(
                prepareCoreCache = {
                    startedLatch.countDown()
                    allowStepReturn.await(5, TimeUnit.SECONDS)
                    true
                },
                shouldPrewarmEnglish = { true },
                prepareEnglishCache = {
                    englishRan.set(true)
                    true
                },
                shouldPrewarmNazuna = { false },
                prepareNazunaModel = { false },
            )
        }

        val params = mock<JobParameters>()
        assertTrue(service.onStartJob(params))
        assertTrue(startedLatch.await(5, TimeUnit.SECONDS))

        assertFalse(service.onStopJob(params))
        allowStepReturn.countDown()
        Thread.sleep(100)

        assertFalse("Subsequent prewarm step must not run after onStopJob", englishRan.get())
        assertEquals("jobFinished must not be called after onStopJob", 0, finishCount.get())
    }

    @Test
    fun jobServiceAbortsInFlightAssetExtractionAndCleansUpTempFileOnStopJob() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheDir = Files.createTempDirectory("prewarm-cancel-test").toFile()
        try {
            // Generate ~512 KiB of incompressible random bytes so XZ output spans multiple chunks.
            val rawBytes = ByteArray(512 * 1024).also { Random(42).nextBytes(it) }
            val sha256 = MessageDigest.getInstance("SHA-256")
                .digest(rawBytes)
                .joinToString("") { "%02x".format(it) }
            val xzBytes = ByteArrayOutputStream().use { out ->
                XZOutputStream(out, LZMA2Options(1)).use { xz -> xz.write(rawBytes) }
                out.toByteArray()
            }
            val manifestJson = JsonObject().apply {
                addProperty("version", 1)
                add(
                    "assets",
                    JsonObject().apply {
                        add(
                            "system/system.compact.kdict",
                            JsonObject().apply {
                                addProperty("size", rawBytes.size.toLong())
                                addProperty("sha256", sha256)
                                addProperty("compression", "xz")
                            },
                        )
                    },
                )
            }.toString()

            val readStarted = CountDownLatch(1)
            val allowReadContinue = CountDownLatch(1)
            val compressedBytesRead = AtomicLong(0L)
            val streamClosed = CountDownLatch(1)
            val cache = MappedDictionaryAssetCache(cacheDir, manifestJson) {
                object : FilterInputStream(ByteArrayInputStream(xzBytes)) {
                    private var blockedFirstRead = false

                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (!blockedFirstRead) {
                            blockedFirstRead = true
                            readStarted.countDown()
                            allowReadContinue.await(5, TimeUnit.SECONDS)
                        }
                        val n = super.read(b, off, len)
                        if (n > 0) compressedBytesRead.addAndGet(n.toLong())
                        return n
                    }

                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            streamClosed.countDown()
                        }
                    }
                }
            }

            val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
            val resolver = DictionarySourceResolver(context, store).also {
                Reflect.setField(it, "mappedDictionaryCache\$delegate", lazyOf(cache))
            }
            val reader = DictionaryBinaryReader(resolver, store)

            val finishCount = AtomicInteger()
            val service = Robolectric.buildService(DictionaryPrewarmJobService::class.java).create().get()
            service.finishJobCallback = { _, _ -> finishCount.incrementAndGet() }
            service.coordinatorFactory = {
                DictionaryPrewarmCoordinator(
                    prepareCoreCache = { reader.prepareBundledCoreCache() },
                    shouldPrewarmEnglish = { false },
                    prepareEnglishCache = { false },
                    shouldPrewarmNazuna = { false },
                    prepareNazunaModel = { false },
                )
            }

            val params = mock<JobParameters>()
            assertTrue(service.onStartJob(params))
            assertTrue("Extraction did not start reading", readStarted.await(5, TimeUnit.SECONDS))

            assertFalse(service.onStopJob(params))
            allowReadContinue.countDown()
            assertTrue("Stream should close promptly after cancellation", streamClosed.await(5, TimeUnit.SECONDS))

            // Give finally block a brief moment to remove temporary files.
            val deadline = System.nanoTime() + 2_000_000_000L
            while ((cacheDir.listFiles()?.any { it.name.endsWith(".tmp") } == true) &&
                System.nanoTime() < deadline
            ) {
                Thread.sleep(10)
            }

            assertTrue(
                "Expected extraction to abort before reading full compressed asset (${compressedBytesRead.get()} / ${xzBytes.size})",
                compressedBytesRead.get() < xzBytes.size / 2,
            )
            assertFalse(
                "Cancelled extraction must not publish destination cache file",
                File(cacheDir, sha256).exists(),
            )
            assertTrue(
                "Cancelled extraction must clean up temporary files",
                cacheDir.listFiles()?.none { it.name.endsWith(".tmp") } == true,
            )
            assertEquals("jobFinished must not be called after onStopJob", 0, finishCount.get())
        } finally {
            cacheDir.deleteRecursively()
        }
    }
}
