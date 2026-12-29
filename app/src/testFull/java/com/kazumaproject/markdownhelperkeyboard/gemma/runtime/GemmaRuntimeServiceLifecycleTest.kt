package com.kazumaproject.markdownhelperkeyboard.gemma.runtime

import com.kazumaproject.markdownhelperkeyboard.ai.AiRuntimeBackend
import java.lang.reflect.Modifier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GemmaRuntimeServiceLifecycleTest {
    @Test
    fun retainedBinderReleasesServiceAndIgnoresLateRequestsAndResults() {
        val controller = Robolectric.buildService(GemmaRuntimeService::class.java).create()
        val service = controller.get()
        val binder = service.onBind(null) as IGemmaRuntime
        val executor = ReflectionHelpers.getField<ExecutorService>(service, "executor")
        val backend = mock<AiRuntimeBackend>()
        val callback = mock<IGemmaRuntimeCallback>()
        val stale = mock<IGemmaRuntimeCallback>()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        whenever(backend.generate(any(), any(), any(), any(), any())).thenAnswer {
            started.countDown()
            check(finish.await(10, TimeUnit.SECONDS))
            "late result"
        }
        ReflectionHelpers.setField(service, "runtimeBackend", backend)

        // Keep a strong reference to the local Stub, just as native Binder does after unbind.
        try {
            try {
                assertTrue(Modifier.isStatic(binder.javaClass.modifiers))
                assertSame(service, ReflectionHelpers.getField<Any>(binder, "delegate"))
                binder.generateText(7L, "first", "", callback)
                assertTrue(started.await(5, TimeUnit.SECONDS))
                binder.generateText(8L, "queued", "", stale)
            } finally {
                controller.destroy()
            }

            // Destruction must sever the link even while native generation is still running.
            assertNull(ReflectionHelpers.getField<Any?>(binder, "delegate"))
            binder.cancel(7L)
            binder.generateText(9L, "after destroy", "", stale)
            binder.closeEngine()
        } finally {
            finish.countDown()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        }

        verify(backend).cancel()
        verify(backend).close()
        verify(backend).resetCancellation()
        verify(backend).generate("first", "", GemmaRuntimeService.MEDIA_TEXT, "", "")
        verifyNoMoreInteractions(backend)
        verify(callback).onStateChanged("RUNNING", "7")
        verifyNoMoreInteractions(callback)
        verifyNoInteractions(stale)
    }
}
