package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.KeyboardLayoutUsageMode
import com.kazumaproject.custom_keyboard.view.AutoSizeButton
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IMEServiceNumberInputFlickerRegressionTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val themedContext get() = ContextThemeWrapper(context, R.style.Theme_MarkdownKeyboard)
    private val preferences get() = PreferenceManager.getDefaultSharedPreferences(context)
    private val testDispatcher = StandardTestDispatcher()

    private lateinit var service: IMEService
    private lateinit var main: MainLayoutBinding
    private lateinit var floating: FloatingKeyboardLayoutBinding
    private lateinit var repo: KeyboardRepository

    private val numberLayoutMeta = CustomKeyboardLayout(
        layoutId = 2001L,
        stableId = "custom-number-5col",
        name = "Custom Number 5-Col",
        columnCount = 5,
        rowCount = 4,
        usageMode = KeyboardLayoutUsageMode.Number
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        preferences.edit().clear().commit()
        AppPreference.init(context)
        service = IMEService().apply { appPreference = AppPreference }
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "attachBaseContext",
            ClassParameter.from(Context::class.java, themedContext)
        )
        ReflectionHelpers.getField<MutableStateFlow<TenKeyQWERTYMode>>(
            service,
            "_tenKeyQWERTYMode"
        ).value = TenKeyQWERTYMode.Number
        ReflectionHelpers.setField(service, "currentInputType", InputTypeForIME.Number)
        ReflectionHelpers.setField(service, "customLayouts", listOf(numberLayoutMeta))
        ReflectionHelpers.setField(service, "keyboardOrder", listOf(KeyboardType.SUMIRE))
        ReflectionHelpers.setField(service, "runtimeInputSharedPreferences", preferences)
        repo = spy(KeyboardRepository(mock()))
        service.keyboardRepository = repo

        val inflater = LayoutInflater.from(themedContext)
        main = MainLayoutBinding.inflate(inflater)
        floating = FloatingKeyboardLayoutBinding.inflate(inflater)
        ReflectionHelpers.setField(service, "mainLayoutBinding", main)
        ReflectionHelpers.setField(service, "floatingKeyboardBinding", floating)
    }

    @After
    fun tearDown() {
        listOf("scope", "ioScope").forEach { field ->
            runCatching { ReflectionHelpers.getField<CoroutineScope>(service, field).cancel() }
        }
        listOf("kanaKanjiConversionDispatcher", "kanaTypoDispatcher").forEach { field ->
            runCatching { ReflectionHelpers.getField<ExecutorCoroutineDispatcher>(service, field).close() }
        }
        runCatching {
            ReflectionHelpers.getField<ExecutorService>(service, "keyFeedbackExecutor").shutdownNow()
        }
        preferences.edit().clear().commit()
        Dispatchers.resetMain()
    }

    @Test
    fun customNumberLayoutRestartDoesNotFlashBuiltInFourColumnLayout() = runTest(testDispatcher) {
        val dbLoadCount = AtomicInteger(0)
        val fiveColLayout = createFiveColumnNumberLayout(leftLabel = "L")
        doAnswer {
            dbLoadCount.incrementAndGet()
            flowOf(fiveColLayout)
        }.whenever(repo).getFullLayout(numberLayoutMeta.layoutId)

        val customView = main.inflateCustomLayoutDefault()

        // Cold load populates cache and renders 5-column custom layout (10 half-unit columns, 5 keys).
        callSetNumberLayoutTo(customView, refreshFromDbWhenCached = true)
        joinLatestNumberJob()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(10, customView.columnCount)
        assertEquals(5, customView.childCount)
        assertEquals(1, dbLoadCount.get())
        val firstChildBefore = customView.getChildAt(0)
        assertNotNull(firstChildBefore)

        // Restarting keystroke path (refreshFromDbWhenCached = false):
        // must keep 5-column custom layout synchronously, reuse existing child views, and skip DB I/O.
        callSetNumberLayoutTo(customView, refreshFromDbWhenCached = false)
        assertEquals("Must not revert to 4-column built-in layout", 10, customView.columnCount)
        assertEquals(5, customView.childCount)
        assertSame("Must reuse existing key views without Full Rebuild", firstChildBefore, customView.getChildAt(0))
        assertEquals("Restarting cache hit must not trigger DB load", 1, dbLoadCount.get())

        // Non-restarting path (refreshFromDbWhenCached = true):
        // must STILL stay 5-column synchronously BEFORE IO completes, and keep same child views after unchanged DB refresh.
        callSetNumberLayoutTo(customView, refreshFromDbWhenCached = true)
        assertEquals("Must stay 5-column layout synchronously before async DB check completes", 10, customView.columnCount)
        assertEquals(5, customView.childCount)
        assertSame(firstChildBefore, customView.getChildAt(0))
        joinLatestNumberJob()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(10, customView.columnCount)
        assertSame("Unchanged DB refresh must not trigger rebuild", firstChildBefore, customView.getChildAt(0))
        assertEquals(2, dbLoadCount.get())
    }

    @Test
    fun restartRefreshesEditedNumberKeyOnceWithoutFlashingBuiltInLayout() = runTest(testDispatcher) {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            repo = spy(KeyboardRepository(db.keyboardLayoutDao()))
            service.keyboardRepository = repo
            val name = numberLayoutMeta.name
            val id = repo.saveLayout(createFiveColumnNumberLayout("7"), name, null)
            val layouts = repo.getLayouts().first()
            ReflectionHelpers.setField(service, "customLayouts", layouts)
            val view = main.inflateCustomLayoutDefault()

            callSetNumberLayoutTo(view, refreshFromDbWhenCached = true)
            joinLatestNumberJob()
            assertEquals("7", (view.getChildAt(0) as AutoSizeButton).text.toString())

            repo.saveLayout(createFiveColumnNumberLayout("9"), name, id)
            // The IME's distinctUntilChanged metadata observer cannot detect this edit.
            assertEquals(layouts, repo.getLayouts().first())
            callSetNumberLayoutTo(view, refreshFromDbWhenCached = false)
            assertEquals(10, view.columnCount)
            joinLatestNumberJob()
            val edited = view.getChildAt(0) as AutoSizeButton
            assertEquals("9", edited.text.toString())
            val rendered = ReflectionHelpers.getField<KeyboardLayout>(view, "currentLayout")
            assertEquals(FlickAction.Input("9"), rendered.flickKeyMaps["9"]?.first()?.get(FlickDirection.TAP))

            callSetNumberLayoutTo(view, refreshFromDbWhenCached = false)
            joinLatestNumberJob()
            assertSame(edited, view.getChildAt(0))
            verify(repo, times(2)).getFullLayout(id)
        } finally {
            db.close()
        }
    }

    @Test
    fun restartDuringNumberKeyRefreshKeepsTheReadAndSkipsSupersededKeys() = runTest(testDispatcher) {
        val revision = AtomicInteger()
        val releaseOldRead = CompletableDeferred<Unit>()
        val releaseNewRead = CompletableDeferred<Unit>()
        val loading = CompletableDeferred<Unit>()
        doAnswer { revision.get().toLong() }.whenever(repo).numberLayoutRevision
        doAnswer {
            val snapshot = revision.get()
            flow {
                when (snapshot) {
                    1 -> {
                        loading.complete(Unit)
                        releaseOldRead.await()
                    }
                    2 -> releaseNewRead.await()
                }
                emit(createFiveColumnNumberLayout((7 + snapshot).toString()))
            }
        }.whenever(repo).getFullLayout(numberLayoutMeta.layoutId)
        val view = main.inflateCustomLayoutDefault()
        callSetNumberLayoutTo(view, refreshFromDbWhenCached = true)
        joinLatestNumberJob()
        revision.incrementAndGet()
        callSetNumberLayoutTo(view, refreshFromDbWhenCached = false)
        loading.await()
        val inFlight = ReflectionHelpers.getField<Job>(service, "numberKeyboardRenderJob")
        revision.incrementAndGet()
        callSetNumberLayoutTo(view, refreshFromDbWhenCached = false)
        assertSame(inFlight, ReflectionHelpers.getField<Job>(service, "numberKeyboardRenderJob"))
        releaseOldRead.complete(Unit)
        inFlight.join()
        assertEquals("7", (view.getChildAt(0) as AutoSizeButton).text.toString())
        releaseNewRead.complete(Unit)
        joinLatestNumberJob()
        assertEquals("9", (view.getChildAt(0) as AutoSizeButton).text.toString())
        verify(repo, times(3)).getFullLayout(numberLayoutMeta.layoutId)
    }

    @Test
    fun customNumberLayoutEditsInDatabaseRefreshCleanlyWithoutFourColumnFlash() = runTest(testDispatcher) {
        var currentDbLayout = createFiveColumnNumberLayout(leftLabel = "OLD")
        val gate = CompletableDeferred<Unit>()
        var useGate = false
        doAnswer {
            val snapshot = currentDbLayout
            flow {
                if (useGate) gate.await()
                emit(snapshot)
            }
        }.whenever(repo).getFullLayout(numberLayoutMeta.layoutId)

        val customView = main.inflateCustomLayoutDefault()
        callSetNumberLayoutTo(customView, refreshFromDbWhenCached = true)
        joinLatestNumberJob()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(10, customView.columnCount)
        assertEquals("OLD", (customView.getChildAt(0) as AutoSizeButton).text.toString())

        // Simulate user editing key label in Settings while layoutId/stableId stay unchanged.
        currentDbLayout = createFiveColumnNumberLayout(leftLabel = "NEW")
        useGate = true
        callSetNumberLayoutTo(customView, refreshFromDbWhenCached = true)

        // While DB refresh is still in-flight, cached 5-column layout stays on screen (no 4-col flash!).
        assertEquals(10, customView.columnCount)
        assertEquals("OLD", (customView.getChildAt(0) as AutoSizeButton).text.toString())

        gate.complete(Unit)
        joinLatestNumberJob()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(10, customView.columnCount)
        assertEquals("NEW", (customView.getChildAt(0) as AutoSizeButton).text.toString())
    }

    @Test
    fun onCustomKeyboardLayoutsChangedInvalidatesNumberLayoutCache() = runTest(testDispatcher) {
        val fiveColLayout = createFiveColumnNumberLayout(leftLabel = "L")
        doReturn(flowOf(fiveColLayout)).whenever(repo).getFullLayout(numberLayoutMeta.layoutId)

        val customView = main.inflateCustomLayoutDefault()
        callSetNumberLayoutTo(customView, refreshFromDbWhenCached = true)
        joinLatestNumberJob()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(ReflectionHelpers.getField<Any?>(service, "cachedNumberCustomLayout"))
        assertEquals(10, customView.columnCount)

        // Removing custom layouts clears cache and falls back to built-in 4-column layout (8 half-unit columns).
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "onCustomKeyboardLayoutsChanged",
            ClassParameter.from(List::class.java, emptyList<CustomKeyboardLayout>())
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(ReflectionHelpers.getField<Any?>(service, "cachedNumberCustomLayout"))
        assertEquals(8, customView.columnCount)
    }

    @Test
    fun missingLayoutDuringCachedRefreshClearsCacheAndFallsBackToBuiltInNumberLayout() = runTest(testDispatcher) {
        ReflectionHelpers.setField(service, "customKeymapGuidePreference", true)
        val fiveColLayout = createFiveColumnNumberLayout(leftLabel = "L")
        var failLoad = false
        doAnswer {
            if (failLoad) {
                flow { throw NoSuchElementException("Layout deleted") }
            } else {
                flowOf(fiveColLayout)
            }
        }.whenever(repo).getFullLayout(numberLayoutMeta.layoutId)

        val customView = main.inflateCustomLayoutDefault()
        callSetNumberLayoutTo(customView, refreshFromDbWhenCached = true)
        joinLatestNumberJob()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(10, customView.columnCount)
        assertNotNull(ReflectionHelpers.getField<Any?>(service, "cachedNumberCustomLayout"))

        // Simulate DB row missing during background refresh while cache is still warm.
        failLoad = true
        callSetNumberLayoutTo(customView, refreshFromDbWhenCached = true)
        joinLatestNumberJob()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(
            "Failed refresh must clear stale cachedNumberCustomLayout",
            ReflectionHelpers.getField<Any?>(service, "cachedNumberCustomLayout")
        )
        assertEquals(
            "Failed refresh after cached render must fall back to built-in 4-col (8 half-unit) layout",
            8,
            customView.columnCount
        )
        assertFalse(
            "Built-in fallback must disable custom keymap guides",
            ReflectionHelpers.getField(customView, "flickGuideEnabled")
        )
    }

    @Test
    fun onCustomKeyboardLayoutsChangedCancelsPendingNumberJobsForOtherViews() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        doReturn(
            flow<KeyboardLayout> {
                gate.await()
            }
        ).whenever(repo).getFullLayout(numberLayoutMeta.layoutId)

        val floatingView = floating.customLayoutFloating
        callSetNumberLayoutTo(floatingView, refreshFromDbWhenCached = true)
        val floatingJob = ReflectionHelpers.getField<WeakHashMap<FlickKeyboardView, Job>>(
            service,
            "numberKeyboardRenderJobs"
        )[floatingView]
        assertNotNull(floatingJob)
        assertFalse(floatingJob!!.isCancelled)

        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "onCustomKeyboardLayoutsChanged",
            ClassParameter.from(List::class.java, emptyList<CustomKeyboardLayout>())
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(
            "onCustomKeyboardLayoutsChanged must cancel pending number jobs across all views",
            floatingJob.isCancelled
        )
        assertNull(ReflectionHelpers.getField<Any?>(service, "cachedNumberCustomLayout"))
        gate.cancel()
    }

    @Test
    fun resetAllFlagsAndHideAllKeyboardsPreserveNumberModeAndVisibility() = runTest(testDispatcher) {
        val pendingGate = CompletableDeferred<Unit>()
        doReturn(
            flow<KeyboardLayout> {
                pendingGate.await()
            }
        ).whenever(repo).getFullLayout(numberLayoutMeta.layoutId)

        val customView = main.inflateCustomLayoutDefault()
        val tenKey = main.inflateKeyboardView()
        customView.isVisible = true
        tenKey.isVisible = true

        // Launch a pending number job to verify preserveNumberMode keeps it alive while false cancels it.
        callSetNumberLayoutTo(customView, refreshFromDbWhenCached = true)
        val pendingJob = ReflectionHelpers.getField<Job?>(service, "numberKeyboardRenderJob")
        assertNotNull(pendingJob)
        assertFalse(pendingJob!!.isCancelled)

        // preserveNumberMode = true keeps Number mode and active number render job.
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "resetAllFlags",
            ClassParameter.from(Boolean::class.javaPrimitiveType, true)
        )
        assertEquals(
            TenKeyQWERTYMode.Number,
            ReflectionHelpers.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value
        )
        assertFalse(pendingJob.isCancelled)

        // hideAllKeyboards(except = customView) hides sibling keyboards without hiding customView.
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "hideAllKeyboards",
            ClassParameter.from(View::class.java, customView)
        )
        assertTrue("customView must remain visible without false->true toggle", customView.isVisible)
        assertFalse("Other keyboards must be hidden", tenKey.isVisible)

        // preserveNumberMode = false resets mode to Default and cancels pending number render job.
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "resetAllFlags",
            ClassParameter.from(Boolean::class.javaPrimitiveType, false)
        )
        assertEquals(
            TenKeyQWERTYMode.Default,
            ReflectionHelpers.getField<MutableStateFlow<TenKeyQWERTYMode>>(service, "_tenKeyQWERTYMode").value
        )
        assertTrue("Leaving number mode must cancel pending number layout job", pendingJob.isCancelled)
        pendingGate.cancel()
    }

    @Test
    fun floatingConfigureAndSetNumberLayoutAgreeOnSpecialKeyTextSizeWithoutRebuild() = runTest(testDispatcher) {
        val fiveColLayout = createFiveColumnNumberLayout(leftLabel = "L")
        doReturn(flowOf(fiveColLayout)).whenever(repo).getFullLayout(numberLayoutMeta.layoutId)

        val floatingCustom = floating.customLayoutFloating
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "configureFlickKeyboardView",
            ClassParameter.from(FlickKeyboardView::class.java, floatingCustom),
            ClassParameter.from(MainLayoutBinding::class.java, main),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true)
        )
        callSetNumberLayoutTo(floatingCustom, refreshFromDbWhenCached = true)
        joinLatestNumberJob()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(10, floatingCustom.columnCount)

        val firstChildBefore = floatingCustom.getChildAt(0)
        assertNotNull(firstChildBefore)

        // Re-running floating configure + setNumberLayoutTo must NOT mismatch specialKeyTextSizeSp or rebuild.
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "configureFlickKeyboardView",
            ClassParameter.from(FlickKeyboardView::class.java, floatingCustom),
            ClassParameter.from(MainLayoutBinding::class.java, main),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true)
        )
        callSetNumberLayoutTo(floatingCustom, refreshFromDbWhenCached = false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(10, floatingCustom.columnCount)
        assertSame(
            "Floating reconfigure + setNumberLayoutTo must reuse existing key views",
            firstChildBefore,
            floatingCustom.getChildAt(0)
        )
    }

    @Test
    fun concurrentMainAndFloatingLoadsDoNotCancelEachOtherWhileSameViewCancelsStaleJob() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val fiveColLayout = createFiveColumnNumberLayout(leftLabel = "L")
        doAnswer {
            flow {
                gate.await()
                emit(fiveColLayout)
            }
        }.whenever(repo).getFullLayout(numberLayoutMeta.layoutId)

        val mainView = main.inflateCustomLayoutDefault()
        val floatingView = floating.customLayoutFloating
        val jobsMap = ReflectionHelpers.getField<WeakHashMap<FlickKeyboardView, Job>>(
            service,
            "numberKeyboardRenderJobs"
        )

        callSetNumberLayoutTo(mainView, refreshFromDbWhenCached = true)
        val firstMainJob = jobsMap[mainView]
        assertNotNull(firstMainJob)

        callSetNumberLayoutTo(floatingView, refreshFromDbWhenCached = true)
        val floatingJob = jobsMap[floatingView]
        assertNotNull(floatingJob)
        assertFalse("Loading floating must not cancel main view's job", firstMainJob!!.isCancelled)
        assertFalse(floatingJob!!.isCancelled)

        // Starting a second load on mainView cancels the first mainView job, leaving floatingJob intact.
        callSetNumberLayoutTo(mainView, refreshFromDbWhenCached = true)
        val secondMainJob = jobsMap[mainView]
        assertNotNull(secondMainJob)
        assertTrue("Second load on same view must cancel stale job", firstMainJob.isCancelled)
        assertFalse(secondMainJob!!.isCancelled)
        assertFalse("Floating job must remain unaffected", floatingJob.isCancelled)

        gate.complete(Unit)
        secondMainJob.join()
        floatingJob.join()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(10, mainView.columnCount)
        assertEquals(10, floatingView.columnCount)
        assertTrue("Completed jobs must be removed from tracking map", jobsMap.isEmpty())
    }

    @Test
    fun teardownAndDestroyCancelPendingNumberJobsClearCacheAndDoNotLeakFlickKeyboardView() = runTest(testDispatcher) {
        val neverCompletingGate = CompletableDeferred<Unit>()
        doReturn(
            flow<KeyboardLayout> {
                neverCompletingGate.await()
            }
        ).whenever(repo).getFullLayout(numberLayoutMeta.layoutId)

        // 1. Verify suspended IO coroutine + WeakHashMap do NOT strongly retain a detached FlickKeyboardView.
        val detachedViewRef = launchPendingNumberLoadOnDetachedView()
        val pendingDetachedJob = ReflectionHelpers.getField<Job?>(service, "numberKeyboardRenderJob")
        assertNotNull(pendingDetachedJob)
        assertFalse(pendingDetachedJob!!.isCancelled)
        shadowOf(Looper.getMainLooper()).idle()

        var collected = false
        for (attempt in 0 until 20) {
            System.gc()
            System.runFinalization()
            if (detachedViewRef.get() == null) {
                collected = true
                break
            }
            Thread.sleep(20)
        }
        assertTrue(
            "Suspended setNumberCustomLayoutTo coroutine must not strongly retain detached FlickKeyboardView",
            collected
        )

        // 2. Verify teardownKeyboardViews cancels all pending number jobs and clears the layout cache.
        val mainView = main.inflateCustomLayoutDefault()
        callSetNumberLayoutTo(mainView, refreshFromDbWhenCached = true)
        val teardownJob = ReflectionHelpers.getField<Job?>(service, "numberKeyboardRenderJob")
        assertNotNull(teardownJob)
        assertFalse(teardownJob!!.isCancelled)

        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "teardownKeyboardViews",
            ClassParameter.from(MainLayoutBinding::class.java, main),
            ClassParameter.from(FloatingKeyboardLayoutBinding::class.java, floating)
        )
        assertTrue("teardownKeyboardViews must cancel pending detached job", pendingDetachedJob.isCancelled)
        assertTrue("teardownKeyboardViews must cancel pending main job", teardownJob.isCancelled)
        assertTrue(
            "numberKeyboardRenderJobs must be empty after teardown",
            ReflectionHelpers.getField<WeakHashMap<FlickKeyboardView, Job>>(service, "numberKeyboardRenderJobs").isEmpty()
        )
        assertTrue(
            "activeNumberKeyboardRenderJobs must be empty after teardown",
            ReflectionHelpers.getField<Set<Job>>(service, "activeNumberKeyboardRenderJobs").isEmpty()
        )
        assertNull(ReflectionHelpers.getField<Job?>(service, "numberKeyboardRenderJob"))
        assertNull(ReflectionHelpers.getField<Any?>(service, "cachedNumberCustomLayout"))

        // 3. Verify actionInDestroy also cancels pending number jobs and clears the layout cache.
        callSetNumberLayoutTo(mainView, refreshFromDbWhenCached = true)
        val destroyJob = ReflectionHelpers.getField<Job?>(service, "numberKeyboardRenderJob")
        assertNotNull(destroyJob)
        ReflectionHelpers.callInstanceMethod<Unit>(service, "actionInDestroy")
        assertTrue("actionInDestroy must cancel pending number job", destroyJob!!.isCancelled)
        assertTrue(
            ReflectionHelpers.getField<WeakHashMap<FlickKeyboardView, Job>>(service, "numberKeyboardRenderJobs").isEmpty()
        )
        assertTrue(
            ReflectionHelpers.getField<Set<Job>>(service, "activeNumberKeyboardRenderJobs").isEmpty()
        )
        assertNull(ReflectionHelpers.getField<Job?>(service, "numberKeyboardRenderJob"))
        assertNull(ReflectionHelpers.getField<Any?>(service, "cachedNumberCustomLayout"))
        shadowOf(Looper.getMainLooper()).idle()

        neverCompletingGate.cancel()
    }

    @Test
    fun onStartInputPreservesNumberModeInsteadOfResettingNormalKeyboard() {
        val candidates = listOf(
            File("app/src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
            File("src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"),
        )
        val sourceFile = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate IMEService.kt from ${File(".").absolutePath}")
        val source = sourceFile.readText()
        val sig = "override fun onStartInput("
        val start = source.indexOf(sig)
        assertTrue("onStartInput not found", start >= 0)
        val braceStart = source.indexOf('{', start)
        var depth = 0
        var end = braceStart
        while (end < source.length) {
            when (source[end]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) break
                }
            }
            end++
        }
        val body = source.substring(braceStart, end + 1)
        assertTrue(
            "onStartInput must check incomingIsNumberInputType before resetting flags",
            body.contains("incomingIsNumberInputType") && body.contains("preserveNumberMode =")
        )
        assertTrue(
            "onStartInput must refresh baseline input behavior when keeping number mode",
            body.contains("refreshBaselineInputBehaviorForCurrentKeyboard(\"start input number mode\")")
        )
    }

    private fun launchPendingNumberLoadOnDetachedView(): WeakReference<FlickKeyboardView> {
        val detached = FlickKeyboardView(themedContext)
        callSetNumberLayoutTo(detached, refreshFromDbWhenCached = true)
        return WeakReference(detached)
    }

    private fun callSetNumberLayoutTo(view: FlickKeyboardView, refreshFromDbWhenCached: Boolean) {
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "setNumberLayoutTo",
            ClassParameter.from(FlickKeyboardView::class.java, view),
            ClassParameter.from(Boolean::class.javaPrimitiveType, refreshFromDbWhenCached)
        )
    }

    private suspend fun joinLatestNumberJob() {
        ReflectionHelpers.getField<Job?>(service, "numberKeyboardRenderJob")?.join()
    }

    private fun createFiveColumnNumberLayout(leftLabel: String): KeyboardLayout {
        val keys = listOf(
            KeyData(
                label = leftLabel,
                row = 0,
                column = 0,
                isFlickable = true,
                keyId = "left_col",
                keyType = KeyType.STANDARD_FLICK
            ),
            KeyData(
                label = "1",
                row = 0,
                column = 1,
                isFlickable = true,
                keyId = "1",
                keyType = KeyType.STANDARD_FLICK
            ),
            KeyData(
                label = "2",
                row = 0,
                column = 2,
                isFlickable = true,
                keyId = "2",
                keyType = KeyType.STANDARD_FLICK
            ),
            KeyData(
                label = "3",
                row = 0,
                column = 3,
                isFlickable = true,
                keyId = "3",
                keyType = KeyType.STANDARD_FLICK
            ),
            KeyData(
                label = "4",
                row = 0,
                column = 4,
                isFlickable = true,
                keyId = "4",
                keyType = KeyType.STANDARD_FLICK
            ),
        )
        val flickKeyMaps = mapOf(
            "left_col" to listOf(mapOf(FlickDirection.TAP to FlickAction.Input(leftLabel))),
            "1" to listOf(mapOf(FlickDirection.TAP to FlickAction.Input("1"))),
            "2" to listOf(mapOf(FlickDirection.TAP to FlickAction.Input("2"))),
            "3" to listOf(mapOf(FlickDirection.TAP to FlickAction.Input("3"))),
            "4" to listOf(mapOf(FlickDirection.TAP to FlickAction.Input("4"))),
        )
        return KeyboardLayout(
            keys = keys,
            flickKeyMaps = flickKeyMaps,
            columnCount = 5,
            rowCount = 4,
            usageMode = KeyboardLayoutUsageMode.Number
        )
    }
}
