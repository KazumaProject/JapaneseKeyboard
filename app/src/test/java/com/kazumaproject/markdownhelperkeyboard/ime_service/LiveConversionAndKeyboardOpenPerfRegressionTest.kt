package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.CompositeSystemNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.EmptySystemNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramAssetLoader
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveConversionAndKeyboardOpenPerfRegressionTest {

    @After
    fun tearDown() {
        SystemNgramRuntime.resetForTesting()
    }

    @Test
    fun compositeSystemNgramExposesRawTablesOnlyWhenAllChildrenArePacked() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val packed = SystemNgramAssetLoader.load(context)
        assertTrue("Expected packed SystemNgram assets to expose raw tables", packed.rawPackedTables().isNotEmpty())

        val customMock = object : SystemNgramDictionary {
            override val ruleCount: Int = 1
            override val storageBytes: Int = 8
            override fun matches(node0: Node, node1: Node, node2: Node?, node3: Node?, node4: Node?): Boolean = false
        }
        val mixed = CompositeSystemNgramDictionary(listOf(packed, customMock))
        assertTrue(
            "Composite dictionary containing a non-packed dictionary must return empty rawPackedTables() so Kotlin fallback runs",
            mixed.rawPackedTables().isEmpty(),
        )
        assertTrue(EmptySystemNgramDictionary.rawPackedTables().isEmpty())
    }

    @Test
    fun systemNgramSetEnabledAsyncLoadsWithoutBlockingCaller() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        SystemNgramRuntime.resetForTesting()
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            SystemNgramRuntime.setEnabledAsync(context, true, ioScope)
            assertTrue(SystemNgramRuntime.isEnabled())
            val deadline = System.currentTimeMillis() + 5_000L
            while (SystemNgramRuntime.current().ruleCount == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            assertTrue("Expected SystemNgramRuntime to finish async loading", SystemNgramRuntime.current().ruleCount > 0)

            SystemNgramRuntime.setEnabledAsync(context, false, ioScope)
            assertFalse(SystemNgramRuntime.isEnabled())
            assertEquals(0, SystemNgramRuntime.current().ruleCount)
        } finally {
            ioScope.cancel()
        }
    }

    @Test
    fun imeServiceContractsKeepPrelaunchCancellationAndPreferenceCaching() {
        val imeSource = resolveProjectFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"
        ).readText()

        assertTrue(
            "runtimeInputPreferenceListener must bump imePreferenceChangeVersion",
            imeSource.contains("imePreferenceChangeVersion.incrementAndGet()"),
        )
        assertTrue(
            "IMEService must use non-blocking SystemNgramRuntime.setEnabledAsync on lifecycle callbacks",
            imeSource.contains("SystemNgramRuntime.setEnabledAsync("),
        )
        assertFalse(
            "IMEService should not call blocking SystemNgramRuntime.setEnabled directly on the main thread",
            imeSource.contains("SystemNgramRuntime.setEnabled("),
        )
        assertTrue(
            "IMEService must pre-launch conversion on requestCandidateRefresh and cancel on lifecycle teardown",
            imeSource.contains("maybePrelaunchCoreQuery(") &&
                imeSource.contains("awaitPrelaunchedOrQueryKanaKanjiCore(") &&
                imeSource.contains("cancelPrelaunchedCoreQuery()"),
        )
        assertTrue(
            "IMEService must avoid double setComposingText IPC in handleTenKeyQwertyInput when Live Conversion is OFF",
            imeSource.contains("if (isLiveConversionEnable != true) {\n            deferredLiveComposingInput = null"),
        )
        assertTrue(
            "AppliedMainListenersKey must include prefVersion and nightMode so skin/theme changes rebind",
            imeSource.contains("private data class AppliedMainListenersKey(") &&
                imeSource.contains("lastBoundMainListenersKey != listenersKey"),
        )
        assertTrue(
            "AppliedInputViewSetupKey must track qwertyMode, switch-number key, and glide mode",
            imeSource.contains("val qwertyMode: TenKeyQWERTYMode,") &&
                imeSource.contains("val showQwertySwitchNumberKey: Boolean,") &&
                imeSource.contains("val qwertyGlideEnabled: Boolean,"),
        )
        assertTrue(
            "awaitPrelaunchedOrQueryKanaKanjiCore must cancel pre.deferred on CancellationException",
            imeSource.contains("pre.deferred.cancel(e)"),
        )
        val bridgeSource = resolveProjectFile(
            "app/src/main/java/com/kazumaproject/markdownhelperkeyboard/converter/native_engine/ConverterNativeBridge.kt"
        ).readText()
        assertFalse(
            "ConverterNativeBridge must not store SystemNgram native handles in a WeakHashMap",
            bridgeSource.contains("systemNgramCache = WeakHashMap"),
        )
        assertTrue(
            "ConverterNativeBridge must explicitly release old SystemNgram handle and bump generation on replacement",
            bridgeSource.contains("cachedSystemNgramHandle") &&
                bridgeSource.contains("nativeReleaseSystemNgramDictionary(oldHandle)"),
        )
    }

    @Test
    fun qwertyKeyboardViewOverlayPreviewCleansUpOnDismissAndPoolInvalidation() {
        val qwertySource = resolveProjectFile(
            "qwerty_keyboard/src/main/java/com/kazumaproject/qwerty_keyboard/ui/QWERTYKeyboardView.kt"
        ).readText()

        assertTrue(
            "QWERTYKeyboardView must use in-window ViewGroupOverlay fast path for key previews",
            qwertySource.contains("tryShowKeyPreviewInWindowOverlay(") &&
                qwertySource.contains("host.overlay.add(content)") &&
                qwertySource.contains("overlay.host.overlay.remove(overlay.view)"),
        )
        assertTrue(
            "QWERTYKeyboardView must reject non-default geometry or overhanging bounds instead of clamping",
            qwertySource.contains("!geometry.isDefault") &&
                qwertySource.contains("rawLeft < 0 || rawLeft + width > host.width"),
        )
        assertTrue(
            "QWERTYKeyboardView must dismiss overlay previews on ancestor hide and window hide",
            qwertySource.contains("override fun onWindowVisibilityChanged(visibility: Int)") &&
                qwertySource.contains("if (visibility != View.VISIBLE || !isShown)"),
        )
        assertTrue(
            "QWERTYKeyboardView must clear overlay previews on invalidateKeyPreviewPool and clearDeferredPopups",
            qwertySource.contains("keyPreviewOverlays.values.toList().forEach { dismissOverlayPreview(it, defer = false) }") &&
                qwertySource.contains("deferredOverlayDismissals.entries.toList().forEach"),
        )
    }

    private fun resolveProjectFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.isFile) return direct
        val fromModule = File("..", relativePath)
        if (fromModule.isFile) return fromModule
        error("Could not resolve project file: $relativePath")
    }
}
