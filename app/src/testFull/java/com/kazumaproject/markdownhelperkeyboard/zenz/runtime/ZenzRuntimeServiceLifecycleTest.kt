package com.kazumaproject.markdownhelperkeyboard.zenz.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ZenzRuntimeServiceLifecycleTest {

    @Test
    fun retainedBinderDropsDestroyedServiceAndIgnoresLateTransactions() {
        val controller = Robolectric.buildService(ZenzRuntimeService::class.java).create()
        val service = controller.get()
        val interrupts = AtomicInteger()
        val cancels = AtomicInteger()
        val closes = AtomicInteger()
        val callbacks = AtomicInteger()
        service.engineHooks = object : ZenzRuntimeService.EngineHooks {
            override fun initModel(modelPath: String): Boolean = true
            override fun setRuntimeConfig(nCtx: Int, nThreads: Int) = Unit
            override fun closeModel() { closes.incrementAndGet() }
            override fun cancelCurrent() { cancels.incrementAndGet() }
            override fun interruptCurrent() { interrupts.incrementAndGet() }
        }
        val callback = object : IZenzRuntimeCallback.Stub() {
            override fun onReady(requestId: Long, processId: Int) { callbacks.incrementAndGet() }
            override fun onStringResult(requestId: Long, result: String) { callbacks.incrementAndGet() }
            override fun onScoresResult(requestId: Long, scores: FloatArray) { callbacks.incrementAndGet() }
            override fun onError(requestId: Long, message: String) { callbacks.incrementAndGet() }
        }
        val retained = service.onBind(null)
        val runtime = IZenzRuntime.Stub.asInterface(retained)
        // Check the reference itself, including any synthetic outer instance field.
        fun retainsService() = retained.javaClass.declaredFields.any { field ->
            field.isAccessible = true
            field.get(retained) === service
        }
        assertTrue(retainsService())
        controller.destroy()
        assertFalse("A Binder held by JNI must not pin a destroyed service", retainsService())

        runtime.initialize(1L, "/tmp/old.gguf", 512, 2, callback)
        runtime.generate(2L, "", "", "", "", "", "", "あ", 4, callback)
        runtime.evaluate(3L, "", "", "", "", "", "", "あ", "亜", "old", callback)
        runtime.score(4L, "", "", "", "", "", "", "あ", arrayOf("亜"), callback)
        runtime.cancel(4L)
        runtime.finishDraftReview("old")
        runtime.closeEngine()
        assertEquals(0, interrupts.get())
        assertEquals(1, cancels.get())
        assertEquals(1, closes.get())
        assertEquals(0, callbacks.get())
    }

    @Test
    fun onDestroyDuringInFlightInitModelClosesLoadedModelAndNeverReportsReady() {
        val initEntered = CountDownLatch(1)
        val releaseInit = CountDownLatch(1)
        val closeAfterInit = CountDownLatch(1)
        val initCompleted = AtomicBoolean(false)
        val closeCount = AtomicInteger(0)
        val configCount = AtomicInteger(0)
        val readyCount = AtomicInteger(0)

        val controller = Robolectric.buildService(ZenzRuntimeService::class.java).create()
        val service = controller.get()
        service.engineHooks = object : ZenzRuntimeService.EngineHooks {
            override fun initModel(modelPath: String): Boolean {
                initEntered.countDown()
                // Native llama.cpp load does not abort on Thread.interrupt(); wait uninterruptibly.
                var done = false
                while (!done) {
                    try {
                        done = releaseInit.await(5, TimeUnit.SECONDS)
                        if (!done) break
                    } catch (_: InterruptedException) {
                        // Ignore interruption to simulate non-interruptible JNI model load.
                    }
                }
                initCompleted.set(true)
                return true
            }

            override fun setRuntimeConfig(nCtx: Int, nThreads: Int) {
                configCount.incrementAndGet()
            }

            override fun closeModel() {
                closeCount.incrementAndGet()
                if (initCompleted.get()) {
                    closeAfterInit.countDown()
                }
            }

            override fun cancelCurrent() = Unit
            override fun interruptCurrent() = Unit
        }

        val binder = IZenzRuntime.Stub.asInterface(service.onBind(null))
        val callback = object : IZenzRuntimeCallback.Stub() {
            override fun onReady(requestId: Long, processId: Int) {
                readyCount.incrementAndGet()
            }

            override fun onStringResult(requestId: Long, result: String) = Unit
            override fun onScoresResult(requestId: Long, scores: FloatArray) = Unit
            override fun onError(requestId: Long, message: String) = Unit
        }

        binder.initialize(1L, "/tmp/zenz.gguf", 512, 2, callback)
        assertTrue("initModel must start on actor thread", initEntered.await(5, TimeUnit.SECONDS))

        // Tear down the service while initModel() is still running inside native load.
        controller.destroy()
        releaseInit.countDown()

        assertTrue(
            "Model loaded after onDestroy() must be closed immediately",
            closeAfterInit.await(5, TimeUnit.SECONDS),
        )
        assertTrue("Expected closeModel() both in onDestroy() and after late initModel()", closeCount.get() >= 2)
        assertEquals("setRuntimeConfig must not run after onDestroy()", 0, configCount.get())
        assertEquals("onReady must not be delivered after onDestroy()", 0, readyCount.get())

        val initializedField = ZenzRuntimeService::class.java.getDeclaredField("initialized").apply {
            isAccessible = true
        }
        assertFalse("Service must not remain marked initialized after destroy", initializedField.getBoolean(service))
    }

    @Test
    fun staleInstanceDestructionAndLateInitCompletionDoNotCloseNewerEpochModel() {
        val initEntered = CountDownLatch(1)
        val releaseInit = CountDownLatch(1)
        val firstInitReturned = CountDownLatch(1)
        val firstCloseCount = AtomicInteger(0)
        val secondReadyCount = AtomicInteger(0)
        val secondReadyLatch = CountDownLatch(1)

        val controller1 = Robolectric.buildService(ZenzRuntimeService::class.java).create()
        val service1 = controller1.get()
        service1.engineHooks = object : ZenzRuntimeService.EngineHooks {
            override fun initModel(modelPath: String): Boolean {
                initEntered.countDown()
                var done = false
                while (!done) {
                    try {
                        done = releaseInit.await(5, TimeUnit.SECONDS)
                        if (!done) break
                    } catch (_: InterruptedException) {
                    }
                }
                firstInitReturned.countDown()
                return true
            }

            override fun setRuntimeConfig(nCtx: Int, nThreads: Int) = Unit
            override fun closeModel() {
                firstCloseCount.incrementAndGet()
            }

            override fun cancelCurrent() = Unit
            override fun interruptCurrent() = Unit
        }

        val binder1 = IZenzRuntime.Stub.asInterface(service1.onBind(null))
        val noopCallback = object : IZenzRuntimeCallback.Stub() {
            override fun onReady(requestId: Long, processId: Int) = Unit
            override fun onStringResult(requestId: Long, result: String) = Unit
            override fun onScoresResult(requestId: Long, scores: FloatArray) = Unit
            override fun onError(requestId: Long, message: String) = Unit
        }
        binder1.initialize(1L, "/tmp/old.gguf", 512, 2, noopCallback)
        assertTrue(initEntered.await(5, TimeUnit.SECONDS))

        // A newer service instance starts (advancing serviceEpoch) before service1 finishes teardown.
        val controller2 = Robolectric.buildService(ZenzRuntimeService::class.java).create()
        val service2 = controller2.get()
        service2.engineHooks = object : ZenzRuntimeService.EngineHooks {
            override fun initModel(modelPath: String): Boolean = true
            override fun setRuntimeConfig(nCtx: Int, nThreads: Int) = Unit
            override fun closeModel() = Unit
            override fun cancelCurrent() = Unit
            override fun interruptCurrent() = Unit
        }

        controller1.destroy()
        releaseInit.countDown()
        assertTrue(firstInitReturned.await(5, TimeUnit.SECONDS))
        // Give service1's actor thread a brief moment to pass its epoch check after returning.
        Thread.sleep(50)

        assertEquals(
            "Stale service epoch must NOT call closeModel() and clobber the newer service's model",
            0,
            firstCloseCount.get(),
        )

        val binder2 = IZenzRuntime.Stub.asInterface(service2.onBind(null))
        binder2.initialize(
            2L,
            "/tmp/new.gguf",
            512,
            2,
            object : IZenzRuntimeCallback.Stub() {
                override fun onReady(requestId: Long, processId: Int) {
                    secondReadyCount.incrementAndGet()
                    secondReadyLatch.countDown()
                }

                override fun onStringResult(requestId: Long, result: String) = Unit
                override fun onScoresResult(requestId: Long, scores: FloatArray) = Unit
                override fun onError(requestId: Long, message: String) = Unit
            },
        )
        assertTrue(secondReadyLatch.await(5, TimeUnit.SECONDS))
        assertEquals(1, secondReadyCount.get())
        controller2.destroy()
    }
}
