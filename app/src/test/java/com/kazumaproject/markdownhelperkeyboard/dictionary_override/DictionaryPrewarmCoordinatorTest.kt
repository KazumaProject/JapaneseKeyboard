package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
            prepareNazunaModel = {},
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
                prepareNazunaModel = {},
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
                prepareNazunaModel = {},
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
}
