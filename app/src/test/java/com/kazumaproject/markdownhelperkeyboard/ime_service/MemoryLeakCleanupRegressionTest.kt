package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.PopupWindow
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.tabs.TabLayout
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.ShortcutAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.CinematicWaveEffectView
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.InkTouchDispatchFrameLayout
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.LiquidRippleEffectView
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.LuminousBlobEffectView
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.SprayPaintEffectView
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.SuminagashiInkView
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_geometry.GeometryCandidateHost
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.VoiceKeyboardView
import com.kazumaproject.markdownhelperkeyboard.setting_activity.DisposablePreferenceListener
import com.kazumaproject.morse_keyboard.MorseKeyboardView
import com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView
import com.kazumaproject.symbol_keyboard.CustomSymbolKeyboardView
import com.kazumaproject.tenkey.TenKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.ByteArrayInputStream
import java.io.File
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.IdentityHashMap
import java.util.WeakHashMap
import java.util.concurrent.CancellationException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MemoryLeakCleanupRegressionTest {

    private val themedContext: Context
        get() = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
        )

    @Test
    fun cupertinoClassicTabStateDoesNotPinTabLayoutWithStrongViewCycle() {
        val statesMap = ReflectionHelpers.getField<WeakHashMap<TabLayout, Any>>(
            CupertinoClassicCandidateChrome,
            "tabLayoutStates",
        )
        statesMap.clear()

        var tabLayout: TabLayout? = TabLayout(themedContext).apply {
            addTab(newTab().setText("予測"))
            addTab(newTab().setText("変換"))
        }
        val ref = WeakReference(tabLayout)

        CupertinoClassicCandidateChrome.applyTabs(tabLayout!!)
        assertTrue(statesMap.containsKey(tabLayout))

        // Verify TabViewState holds no strong View field that would create a Value -> Key cycle.
        val tabViewStateClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome\$TabViewState"
        )
        assertFalse(
            "TabViewState must not hold a View reference (causes WeakHashMap Value->Key cycle)",
            tabViewStateClass.declaredFields.any { android.view.View::class.java.isAssignableFrom(it.type) },
        )

        // Verify restoreTabs still restores tab padding/background cleanly and removes the entry.
        CupertinoClassicCandidateChrome.restoreTabs(tabLayout!!)
        assertFalse(statesMap.containsKey(tabLayout))

        // Re-apply without restoreTabs and confirm TabLayout can be GC'd cleanly.
        CupertinoClassicCandidateChrome.applyTabs(tabLayout!!)
        assertTrue(statesMap.containsKey(tabLayout))
        tabLayout = null
        repeat(10) {
            System.gc()
            System.runFinalization()
            if (ref.get() == null) return@repeat
            Thread.sleep(20)
        }
        assertNull("TabLayout must be garbage-collectable while cached in CupertinoClassicCandidateChrome", ref.get())
    }

    @Test
    fun destroyDetachesKeyboardFromHostRetainedByInputMethodService() {
        val ctx = themedContext
        val service = IMEService()
        ReflectionHelpers.callInstanceMethod<Unit>(
            service, "attachBaseContext", ClassParameter.from(Context::class.java, ctx),
        )
        val keyboard = View(ctx)
        val container = FrameLayout(ctx).apply { addView(keyboard) }
        val host = FrameLayout(ctx).apply { addView(container) }
        val inputFrame = FrameLayout(ctx)
        ReflectionHelpers.setField(service, "mInputFrame", inputFrame)
        service.setInputView(host)
        val atMost = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST)
        inputFrame.measure(atMost, atMost)
        val measuredChildren = ReflectionHelpers.getField<List<View>>(inputFrame, "mMatchParentChildren")
        assertTrue(host in measuredChildren)
        ReflectionHelpers.setField(service, "keyboardContainer", container)
        ReflectionHelpers.setField(service, "feverWindowHost", host)

        // Keep both the service and its input host alive, like a pending system back callback.
        ReflectionHelpers.callInstanceMethod<Unit>(service, "actionInDestroy")

        assertNull(keyboard.parent)
        assertNull(container.parent)
        assertNull(host.parent)
        assertFalse(host in measuredChildren)
        assertFalse(ReflectionHelpers.getField<View>(service, "mInputView") === host)
        assertNull(ReflectionHelpers.getField<View?>(service, "keyboardContainer"))
        assertNull(ReflectionHelpers.getField<View?>(service, "feverWindowHost"))
    }

    @Test
    fun inFlightPreferenceSnapshotCannotNotifyDisposedOwner() {
        val preferences = mock(SharedPreferences::class.java)
        val changes = mutableListOf<String?>()
        val listener = DisposablePreferenceListener { _, key -> changes += key }
        val snapshot: SharedPreferences.OnSharedPreferenceChangeListener = listener
        snapshot.onSharedPreferenceChanged(preferences, "keyboard_skin_preference")
        snapshot.onSharedPreferenceChanged(preferences, null)

        listener.dispose(preferences)
        verify(preferences).unregisterOnSharedPreferenceChangeListener(listener)
        snapshot.onSharedPreferenceChanged(preferences, "late")
        snapshot.onSharedPreferenceChanged(preferences, null)

        assertEquals(listOf("keyboard_skin_preference", null), changes)
        assertNull(ReflectionHelpers.getField<Any?>(snapshot, "callback"))
    }

    @Test
    fun teardownKeyboardViewsDetachesAllSharedAdaptersAndReleasesEffectsAndScopes() {
        val ctx = themedContext
        val service = IMEService()
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "attachBaseContext",
            ClassParameter.from(Context::class.java, ctx),
        )

        val suggestionAdapter = SuggestionAdapter()
        val suggestionAdapterFull = SuggestionAdapter()
        val shortcutAdapter = ShortcutAdapter()
        ReflectionHelpers.setField(service, "suggestionAdapter", suggestionAdapter)
        ReflectionHelpers.setField(service, "suggestionAdapterFull", suggestionAdapterFull)
        ReflectionHelpers.setField(service, "shortcutAdapter", shortcutAdapter)

        val mainSuggestionRv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = suggestionAdapter
        }
        val mainFullRv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = suggestionAdapterFull
        }
        val mainShortcutRv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = shortcutAdapter
        }
        val floatingSuggestionRv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = suggestionAdapter
        }
        val floatingFullRv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = suggestionAdapterFull
        }

        val mainInk = mock(SuminagashiInkView::class.java)
        val mainRipple = mock(LiquidRippleEffectView::class.java)
        val mainSpray = mock(SprayPaintEffectView::class.java)
        val mainBlob = mock(LuminousBlobEffectView::class.java)
        val mainWave = mock(CinematicWaveEffectView::class.java)
        val mainTenKey = mock(TenKey::class.java)
        val mainSymbol = mock(CustomSymbolKeyboardView::class.java)
        val mainTabLayout = TabLayout(ctx).apply { addTab(newTab().setText("予測")) }
        CupertinoClassicCandidateChrome.applyTabs(mainTabLayout)
        val mainRoot = InkTouchDispatchFrameLayout(ctx)
        mainRoot.fallbackTouchTargetProvider = { mainSuggestionRv }

        val floatInk = mock(SuminagashiInkView::class.java)
        val floatRipple = mock(LiquidRippleEffectView::class.java)
        val floatSpray = mock(SprayPaintEffectView::class.java)
        val floatBlob = mock(LuminousBlobEffectView::class.java)
        val floatWave = mock(CinematicWaveEffectView::class.java)
        val floatTenKey = mock(TenKey::class.java)
        val floatSymbol = mock(CustomSymbolKeyboardView::class.java)
        val floatVoice = mock(VoiceKeyboardView::class.java)
        val floatMorse = mock(MorseKeyboardView::class.java)
        val floatAdaptiveTenKey = mock(AdaptiveTenKeyView::class.java)
        val floatAdaptiveQwerty = mock(AdaptiveQwertyView::class.java)
        val floatRoot = InkTouchDispatchFrameLayout(ctx)

        val mainBinding = mock(MainLayoutBinding::class.java)
        doReturn(mainRoot).`when`(mainBinding).root
        ReflectionHelpers.setField(mainBinding, "rootView", mainRoot)
        ReflectionHelpers.setField(mainBinding, "suggestionRecyclerView", mainSuggestionRv)
        ReflectionHelpers.setField(mainBinding, "candidatesRowView", mainFullRv)
        ReflectionHelpers.setField(mainBinding, "shortcutToolbarRecyclerview", mainShortcutRv)
        ReflectionHelpers.setField(mainBinding, "candidateTabLayout", mainTabLayout)
        mainRoot.setTag(
            com.kazumaproject.markdownhelperkeyboard.R.id.main_layout_lazy_holder,
            MainLayoutLazyHolder().apply {
                keyboardView = mainTenKey
                keyboardSymbolView = mainSymbol
                suminagashiInkView = mainInk
                liquidRippleEffectView = mainRipple
                sprayPaintEffectView = mainSpray
                luminousBlobEffectView = mainBlob
                cinematicWaveEffectView = mainWave
            },
        )

        val floatingBinding = mock(FloatingKeyboardLayoutBinding::class.java)
        doReturn(floatRoot).`when`(floatingBinding).root
        ReflectionHelpers.setField(floatingBinding, "rootView", floatRoot)
        ReflectionHelpers.setField(floatingBinding, "suggestionRecyclerView", floatingSuggestionRv)
        ReflectionHelpers.setField(floatingBinding, "candidatesRowView", floatingFullRv)
        ReflectionHelpers.setField(floatingBinding, "keyboardViewFloating", floatTenKey)
        ReflectionHelpers.setField(floatingBinding, "floatingSymbolKeyboard", floatSymbol)
        ReflectionHelpers.setField(floatingBinding, "voiceViewFloating", floatVoice)
        ReflectionHelpers.setField(floatingBinding, "morseViewFloating", floatMorse)
        ReflectionHelpers.setField(floatingBinding, "adaptiveTenkeyViewFloating", floatAdaptiveTenKey)
        ReflectionHelpers.setField(floatingBinding, "adaptiveQwertyViewFloating", floatAdaptiveQwerty)
        ReflectionHelpers.setField(floatingBinding, "qwertyViewFloating", mock(QWERTYKeyboardView::class.java))
        ReflectionHelpers.setField(floatingBinding, "floatingSuminagashiInkView", floatInk)
        ReflectionHelpers.setField(floatingBinding, "floatingLiquidRippleEffectView", floatRipple)
        ReflectionHelpers.setField(floatingBinding, "floatingSprayPaintEffectView", floatSpray)
        ReflectionHelpers.setField(floatingBinding, "floatingLuminousBlobEffectView", floatBlob)
        ReflectionHelpers.setField(floatingBinding, "floatingCinematicWaveEffectView", floatWave)

        val dockedGeometryHost = mock(GeometryCandidateHost::class.java)
        val floatingGeometryHost = mock(GeometryCandidateHost::class.java)
        val floatingDockPopup = mock(PopupWindow::class.java)
        val floatingModeSwitchPopup = mock(PopupWindow::class.java)
        ReflectionHelpers.setField(service, "dockedGeometryCandidateHost", dockedGeometryHost)
        ReflectionHelpers.setField(service, "floatingGeometryCandidateHost", floatingGeometryHost)
        ReflectionHelpers.setField(service, "dockedGeometryCandidateRoot", mainRoot)
        ReflectionHelpers.setField(service, "floatingGeometryCandidateRoot", floatRoot)
        ReflectionHelpers.setField(service, "floatingDockWindow", floatingDockPopup)
        ReflectionHelpers.setField(service, "floatingModeSwitchWindow", floatingModeSwitchPopup)

        ReflectionHelpers.setField(service, "mainLayoutBinding", mainBinding)
        ReflectionHelpers.setField(service, "floatingKeyboardBinding", floatingBinding)

        val attachedMain = ReflectionHelpers.getField<IdentityHashMap<RecyclerView, *>>(
            suggestionAdapter,
            "attachedRecyclerViews",
        )
        val attachedFull = ReflectionHelpers.getField<IdentityHashMap<RecyclerView, *>>(
            suggestionAdapterFull,
            "attachedRecyclerViews",
        )
        assertEquals(2, attachedMain.size)
        assertEquals(2, attachedFull.size)

        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "teardownKeyboardViews",
            ClassParameter.from(MainLayoutBinding::class.java, mainBinding),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floatingBinding),
        )

        // All 5 RecyclerViews detached from shared adapters and layoutManagers.
        listOf(mainSuggestionRv, mainFullRv, mainShortcutRv, floatingSuggestionRv, floatingFullRv).forEach { rv ->
            assertNull("RecyclerView adapter must be detached", rv.adapter)
            assertNull("RecyclerView layoutManager must be cleared", rv.layoutManager)
        }
        assertTrue("SuggestionAdapter must have 0 retained RecyclerViews", attachedMain.isEmpty())
        assertTrue("SuggestionAdapterFull must have 0 retained RecyclerViews", attachedFull.isEmpty())

        // All 5 touch effects released on both main and floating surfaces.
        verify(mainInk).releaseInk()
        verify(mainRipple).releaseRipple()
        verify(mainSpray).releaseSpray()
        verify(mainBlob).releaseBlob()
        verify(mainWave).releaseWave()
        verify(floatInk).releaseInk()
        verify(floatRipple).releaseRipple()
        verify(floatSpray).releaseSpray()
        verify(floatBlob).releaseBlob()
        verify(floatWave).releaseWave()

        // TenKey scopes cancelled and CustomSymbolKeyboardView paging jobs released.
        verify(mainTenKey).cancelTenKeyScope()
        verify(mainSymbol).release()
        verify(floatTenKey).cancelTenKeyScope()
        verify(floatSymbol).release()
        verify(floatVoice).listener = null
        verify(floatMorse).clearCallbacks()
        verify(floatAdaptiveTenKey).releaseResources()
        verify(floatAdaptiveQwerty).releaseResources()

        // Root touch fallback cleared, geometry hosts / popups cleared, and CupertinoClassicCandidateChrome entry removed.
        assertNull(mainRoot.fallbackTouchTargetProvider)
        verify(dockedGeometryHost).detach()
        verify(floatingGeometryHost).detach()
        assertNull(ReflectionHelpers.getField<Any?>(service, "dockedGeometryCandidateHost"))
        assertNull(ReflectionHelpers.getField<Any?>(service, "floatingGeometryCandidateHost"))
        assertNull(ReflectionHelpers.getField<View?>(service, "dockedGeometryCandidateRoot"))
        assertNull(ReflectionHelpers.getField<View?>(service, "floatingGeometryCandidateRoot"))
        verify(floatingDockPopup).dismiss()
        verify(floatingModeSwitchPopup).dismiss()
        assertNull(ReflectionHelpers.getField<Any?>(service, "floatingDockWindow"))
        assertNull(ReflectionHelpers.getField<Any?>(service, "floatingModeSwitchWindow"))
        val statesMap = ReflectionHelpers.getField<WeakHashMap<TabLayout, Any>>(
            CupertinoClassicCandidateChrome,
            "tabLayoutStates",
        )
        assertFalse(statesMap.containsKey(mainTabLayout))

        suggestionAdapter.release()
        suggestionAdapterFull.release()
    }

    @Test
    fun connectionMatrixReleaseNativeHandleIsIdempotentAndCompactThrowsCancellationWhenJavaCleared() {
        val costs = shortArrayOf(10, 20, 30, 40)
        val table = ConnectionMatrix.fromShortArray(costs, matrixSize = 2)
        assertEquals(10, table.cost(0, 0))
        assertEquals(40, table.cost(1, 1))
        assertFalse(table.isNativeHandleReleased)

        val dummyYomi = LOUDSWithTermId()
        ConverterNativeBridge.releaseDictionaryResources(
            yomiTrie = dummyYomi,
            connectionMatrix = table,
        )
        assertTrue(table.isNativeHandleReleased)
        // Second call must remain safe/idempotent and nativeHandle must stay 0L.
        table.releaseNativeHandle()
        assertEquals(0L, table.nativeHandle)
        // Dense table Java fallback remains safe to query.
        assertEquals(20, table.cost(0, 1))

        // Verify retired yomiTrie is recorded so concurrent calls cannot re-materialize it.
        val retiredSet = ReflectionHelpers.getField<MutableSet<LOUDSWithTermId>>(
            ConverterNativeBridge,
            "retiredSystemDicts",
        )
        assertTrue("Released yomiTrie must be marked retired", dummyYomi in retiredSet)

        // Build a minimal valid 2x2 CompactCostTable (all default costs: row 0 = 11, row 1 = 22).
        val buf = ByteBuffer.allocate(8 + 4 + 2 * (4 + 4)).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0xCDAB.toShort()) // MAGIC
        buf.putShort(1) // resolution = 1
        buf.putShort(2) // rSize = 2
        buf.putShort(2) // lSize = 2
        buf.putShort(11) // defaultCosts[0]
        buf.putShort(22) // defaultCosts[1]
        repeat(2) {
            buf.putShort(0) // compactBitsSize = 0
            buf.putShort(0) // valuesSize = 0
            buf.putInt(0)   // chunkBits (1 word = 4 bytes, all 0 -> use defaultCosts)
        }
        val compact = ConnectionMatrix.fromCompactInputStream(ByteArrayInputStream(buf.array()))
        assertEquals(11, compact.cost(0, 1))
        assertEquals(22, compact.cost(1, 0))

        // Simulate production post-native-materialization state where javaData was cleared and then released.
        ReflectionHelpers.setField(compact, "javaData", null)
        compact.releaseNativeHandle()
        assertTrue(compact.isNativeHandleReleased)
        assertEquals(0L, compact.nativeHandle)
        try {
            compact.cost(0, 0)
            fail("Released CompactCostTable with cleared javaData must throw CancellationException instead of returning 0")
        } catch (_: CancellationException) {
            // Expected: prevents silent all-zero Kotlin DP fallback during dictionary reload.
        }
    }

    @Test
    fun imeServiceLifecycleCleanupContractsHold() {
        val imeSource = listOf(
            File("app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
            File("src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
        ).first { it.isFile }.readText()

        val onDestroyStart = imeSource.indexOf("override fun onDestroy()")
        val onDestroyEnd = imeSource.indexOf("private fun beginHenkan()", onDestroyStart)
        val onDestroyBody = imeSource.substring(onDestroyStart, onDestroyEnd)
        assertTrue(onDestroyBody.contains("suggestionAdapterFull?.release()"))
        assertTrue(onDestroyBody.contains("mainHandler.removeCallbacksAndMessages(null)"))
        assertTrue(onDestroyBody.contains("clearCustomKeyboardInputModePersistenceState()"))
        assertTrue(onDestroyBody.contains("floatingCandidateWindow?.dismiss()"))
        assertTrue(onDestroyBody.contains("floatingKeyboardView?.dismiss()"))
        assertTrue(
            "dismissFloatingDock() must run before floatingDockWindow = null",
            onDestroyBody.indexOf("dismissFloatingDock()") < onDestroyBody.indexOf("floatingDockWindow = null"),
        )

        val onConfigStart = imeSource.indexOf("override fun onConfigurationChanged(")
        val onConfigEnd = imeSource.indexOf("override fun onEvaluateInputViewShown()", onConfigStart)
        val onConfigBody = imeSource.substring(onConfigStart, onConfigEnd)
        assertTrue(
            "dictionaryFloats must attach AFTER setupKeyboardView() on night-mode rebuild",
            onConfigBody.indexOf("setupKeyboardView()") < onConfigBody.indexOf("dictionaryFloats?.attach"),
        )
        assertTrue(
            "onConfigurationChanged must destroy gemmaFloatingCoordinator before cancelling scope children",
            onConfigBody.indexOf("gemmaFloatingCoordinator?.destroy()") in 0 until onConfigBody.indexOf("scope.coroutineContext.cancelChildren()"),
        )
        assertTrue(
            "onConfigurationChanged must restart startScope after setupKeyboardView()",
            onConfigBody.contains("startScope(newMainView)"),
        )
        assertTrue(
            "onConfigurationChanged must restart composingGuide and fever when input view is active",
            onConfigBody.contains("startComposingGuide()") && onConfigBody.contains("refreshFever()"),
        )

        val kanaTypoSource = listOf(
            File("app/src/main/java/com/kazumaproject/markdownhelperkeyboard/kana_typo/KanaTypoCorrector.kt"),
            File("src/main/java/com/kazumaproject/markdownhelperkeyboard/kana_typo/KanaTypoCorrector.kt"),
        ).first { it.isFile }.readText()
        assertTrue(
            "KanaTypoCorrector must use Dekker post-unlock re-check helper",
            kanaTypoSource.contains("private fun unlockAndCloseIfClosed()"),
        )
        val prewarmStart = kanaTypoSource.indexOf("suspend fun prewarm()")
        val prewarmEnd = kanaTypoSource.indexOf("fun setCancelRevision(", prewarmStart)
        assertTrue(
            "prewarm() must call unlockAndCloseIfClosed() in finally",
            kanaTypoSource.substring(prewarmStart, prewarmEnd).contains("unlockAndCloseIfClosed()"),
        )

        val qwertyTypoSource = listOf(
            File("app/src/main/java/com/kazumaproject/markdownhelperkeyboard/kana_typo/QwertyTypoCorrector.kt"),
            File("src/main/java/com/kazumaproject/markdownhelperkeyboard/kana_typo/QwertyTypoCorrector.kt"),
        ).first { it.isFile }.readText()
        assertTrue(
            "QwertyTypoCorrector must use Dekker post-unlock re-check helper",
            qwertyTypoSource.contains("private fun unlockAndCloseIfClosed()"),
        )
        val qwertyPrewarmStart = qwertyTypoSource.indexOf("suspend fun prewarm()")
        val qwertyPrewarmEnd = qwertyTypoSource.indexOf("fun setCancelRevision(", qwertyPrewarmStart)
        assertTrue(
            "QwertyTypoCorrector.prewarm() must call unlockAndCloseIfClosed() in finally",
            qwertyTypoSource.substring(qwertyPrewarmStart, qwertyPrewarmEnd).contains("unlockAndCloseIfClosed()"),
        )
        assertTrue(onDestroyBody.contains("qwertyEnTypoPrewarmJob?.cancel()"))
        assertTrue(onDestroyBody.contains("qwertyRoTypoPrewarmJob?.cancel()"))
        assertTrue(onDestroyBody.contains("qwertyEnTypoCorrectorInstance?.close()"))
        assertTrue(onDestroyBody.contains("qwertyEnTypoCorrectorInstance = null"))
        assertTrue(onDestroyBody.contains("qwertyRoTypoCorrectorInstance?.close()"))
        assertTrue(onDestroyBody.contains("qwertyRoTypoCorrectorInstance = null"))
        assertTrue(onDestroyBody.contains("qwertyEnTypoCache.clear()"))
        val idleStart = imeSource.indexOf("private suspend fun releaseIdleMemoryNow(")
        val idleEnd = imeSource.indexOf("override fun onDestroy()", idleStart)
        val idleBody = imeSource.substring(idleStart, idleEnd)
        assertTrue(idleBody.contains("qwertyEnTypoPrewarmJob?.let"))
        assertTrue(idleBody.contains("qwertyRoTypoPrewarmJob?.let"))
        assertTrue(idleBody.contains("qwertyEnTypoCorrectorInstance?.close()"))
        assertTrue(idleBody.contains("qwertyRoTypoCorrectorInstance?.close()"))
        assertTrue(idleBody.contains("qwertyEnTypoCache.clear()"))
        assertTrue(
            "QWERTY English typo correction must skip unedited Glide output",
            imeSource.contains("canCorrectQwertyEnglish(insertString)") &&
                imeSource.substringAfter("private fun canCorrectQwertyEnglish(").substringBefore("private fun ")
                    .contains("currentQwertyGlideCompositionText != input"),
        )
        assertTrue(
            "QWERTY Romaji typo correction must skip active Romaji Glide segments",
            imeSource.contains("rawRomajiForTypoCorrection(insertString)") &&
                imeSource.substringAfter("private fun rawRomajiForTypoCorrection(").substringBefore("private fun ")
                    .contains("if (romajiGlideSegmentTracker.hasActiveSegmentFor(input)) return null"),
        )
    }
}
