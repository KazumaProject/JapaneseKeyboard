package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.BitmapFactory
import android.view.View
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardFileStore
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.gemma.runtime.GemmaRuntimeClient
import com.kazumaproject.symbol_keyboard.CustomSymbolKeyboardView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComprehensiveMemoryLeakRegressionTest {

    private fun resolveFile(relativeFromRepoRoot: String): File {
        val candidates = listOf(
            File(relativeFromRepoRoot),
            File("../$relativeFromRepoRoot"),
            File(relativeFromRepoRoot.removePrefix("app/")),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativeFromRepoRoot from ${File(".").absolutePath}")
    }

    @Test
    fun clipboardThumbnailSampleSizeBoundsTallScreenshots() {
        val options = BitmapFactory.Options().apply {
            outWidth = 1080
            outHeight = 2400
        }
        val sampleSize = ClipboardFileStore.calculateInSampleSize(options, 300, 300)
        // 2400 / 8 = 300, 1080 / 8 = 135 (previously returned 2 -> 540x1200 = 2.6 MiB per screenshot)
        assertEquals(8, sampleSize)
        assertTrue(options.outHeight / sampleSize <= 300)
        assertTrue(options.outWidth / sampleSize <= 300)
    }

    @Test
    fun gemmaRuntimeClientUnbindsAfterServiceDisconnectAndPreservesConfigOnIdleRelease() = runBlocking {
        val unbindCount = AtomicInteger(0)
        val fakeContext = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean = true
            override fun unbindService(conn: ServiceConnection) {
                unbindCount.incrementAndGet()
            }
        }
        val client = GemmaRuntimeClient(fakeContext)

        // Simulate bound state followed by remote crash (onServiceDisconnected clears runtime/binding).
        val serviceBoundField = GemmaRuntimeClient::class.java.getDeclaredField("serviceBound").apply {
            isAccessible = true
        }
        val serviceConnField = GemmaRuntimeClient::class.java.getDeclaredField("serviceConnection").apply {
            isAccessible = true
        }
        val initConfigField = GemmaRuntimeClient::class.java.getDeclaredField("initializationConfig").apply {
            isAccessible = true
        }
        val modalityField = GemmaRuntimeClient::class.java.getDeclaredField("modalityFlags").apply {
            isAccessible = true
        }

        val config = GemmaRuntimeClient.ModelConfig("/tmp/model.task", "cpu", "")
        initConfigField.set(client, config)
        modalityField.setInt(client, 3)
        serviceBoundField.setBoolean(client, true)

        val conn = serviceConnField.get(client) as ServiceConnection
        conn.onServiceDisconnected(null)

        // Idle release must STILL unbind despite runtime/binding being null, while preserving config & capability flags.
        assertTrue(client.releaseResidentIfIdle())
        assertEquals(1, unbindCount.get())
        assertFalse(serviceBoundField.getBoolean(client))
        assertEquals(config, initConfigField.get(client))
        assertEquals(3, client.modalityFlags)

        // Non-blocking release also unbinds when bound and preserves config.
        serviceBoundField.setBoolean(client, true)
        assertTrue(client.releaseResidentIfIdleNonBlocking())
        assertEquals(2, unbindCount.get())
        assertFalse(serviceBoundField.getBoolean(client))
        assertEquals(config, initConfigField.get(client))
    }

    @Test
    fun customSymbolKeyboardOriginalAppearanceUsesWeakHashMapWithoutValueToKeyCycle() {
        val originalAppearanceField = CustomSymbolKeyboardView::class.java
            .getDeclaredField("originalAppearance")
            .apply { isAccessible = true }
        assertTrue(
            "originalAppearance must be a WeakHashMap to avoid leaking recycled TabViews",
            WeakHashMap::class.java.isAssignableFrom(originalAppearanceField.type),
        )

        val nestedClass = CustomSymbolKeyboardView::class.java.declaredClasses
            .firstOrNull { it.simpleName == "OriginalAppearance" }
            ?: error("OriginalAppearance inner class not found")
        val viewFields = nestedClass.declaredFields.filter { View::class.java.isAssignableFrom(it.type) }
        assertTrue(
            "OriginalAppearance must NOT store a strong View reference (causes WeakHashMap value->key GC cycle): $viewFields",
            viewFields.isEmpty(),
        )
    }

    @Test
    fun converterNativeBridgeTrackOwnedHandleDoesNotDeadlockInsideNativeReadLock() {
        val releasedCount = AtomicInteger(0)
        val owner = Any()
        val ref = ConverterNativeBridge.withNativeReadLock {
            ConverterNativeBridge.trackOwnedNativeHandle(owner, 0x1234L) {
                releasedCount.incrementAndGet()
            }
        }
        assertTrue(ref != null)
        // Explicit release outside read lock marks ref released (does not invoke native callback when .so not loaded).
        ConverterNativeBridge.releaseTrackedNativeHandle(ref)
        assertTrue(ref!!.released)
    }

    @Test
    fun zenzRuntimeServiceChecksDestroyedGuardAroundInitModel() {
        val src = resolveFile(
            "app/src/full/java/com/kazumaproject/markdownhelperkeyboard/zenz/runtime/ZenzRuntimeService.kt",
        ).readText()
        assertTrue(src.contains("private var destroyed = false"))
        assertTrue(src.contains("serviceEpoch"))
        assertTrue(src.contains("if (destroyed || serviceEpoch.get() != instanceEpoch)"))
    }

    @Test
    fun imeServiceReleasesGemmaAndHandwritingViewOnTeardownAndIdle() {
        val src = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt",
        ).readText()
        assertTrue(src.contains("gemmaTranslationManager.releaseIdleRuntime()"))
        assertTrue(src.contains("gemmaTranslationManager.releaseIdleRuntimeNonBlocking()"))
        assertTrue(src.contains("gemmaHandwritingController?.unbindView()"))
        assertTrue(src.contains("clipboardHistoryRepository.clearThumbnailCache()"))
    }

    @Test
    fun zenzAndGemmaClientsUseNonCancellableForUnbindService() {
        val zenzSrc = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/zenz/runtime/ZenzRuntimeClient.kt",
        ).readText()
        assertTrue(zenzSrc.contains("withContext(NonCancellable + Dispatchers.Main.immediate)"))
        assertTrue(zenzSrc.contains("if (!serviceBound)"))
        assertTrue(zenzSrc.contains("binding?.cancel()"))

        val gemmaSrc = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/gemma/runtime/GemmaRuntimeClient.kt",
        ).readText()
        assertTrue(gemmaSrc.contains("withContext(NonCancellable + Dispatchers.Main.immediate)"))
        assertTrue(gemmaSrc.contains("if (!serviceBound)"))
        assertTrue(gemmaSrc.contains("unbindImmediately"))
    }

    @Test
    fun gemmaMediaPanelClearsImagePreviewAndCleansWavOnCancel() {
        val src = resolveFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/gemma/media/GemmaImeMediaPanelController.kt",
        ).readText()
        assertTrue(src.contains("binding.imagePreview.setImageDrawable(null)"))
        assertTrue(src.contains("catch (e: CancellationException)"))
    }
}
