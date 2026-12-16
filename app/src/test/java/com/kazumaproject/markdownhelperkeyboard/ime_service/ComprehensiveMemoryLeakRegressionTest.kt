package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.os.PersistableBundle
import android.view.ContextThemeWrapper
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.tabs.TabLayout
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.core.data.clicked_symbol.SymbolMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardFileStore
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ItemType
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.converter.session.ConversionBackend
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.gemma.runtime.GemmaRuntimeClient
import com.kazumaproject.markdownhelperkeyboard.gemma.runtime.IGemmaRuntime
import com.kazumaproject.markdownhelperkeyboard.gemma.runtime.IGemmaRuntimeCallback
import com.kazumaproject.markdownhelperkeyboard.ime_service.clipboard.ClipboardUtil
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.SymbolKeyboardState
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig
import com.kazumaproject.markdownhelperkeyboard.zenz.runtime.IZenzRuntime
import com.kazumaproject.markdownhelperkeyboard.zenz.runtime.IZenzRuntimeCallback
import com.kazumaproject.markdownhelperkeyboard.zenz.runtime.ZenzRuntimeClient
import com.kazumaproject.markdownhelperkeyboard.zenz.runtime.ZenzRuntimeConfig
import com.kazumaproject.symbol_keyboard.CustomSymbolKeyboardView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.io.FileOutputStream
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComprehensiveMemoryLeakRegressionTest {

    private fun fakeGemmaBinder(readyBackend: String = "cpu"): IGemmaRuntime.Stub =
        object : IGemmaRuntime.Stub() {
            override fun initialize(
                modelPath: String?,
                backend: String?,
                modalityFlags: Int,
                callback: IGemmaRuntimeCallback?,
            ) {
                callback?.onStateChanged("READY", readyBackend)
            }

            override fun initializeModel(
                modelPath: String?,
                backend: String?,
                projectorPath: String?,
                callback: IGemmaRuntimeCallback?,
            ) {
                callback?.onStateChanged("READY", readyBackend)
            }

            override fun inspect(
                requestId: Long,
                modelPath: String?,
                format: String?,
                callback: IGemmaRuntimeCallback?,
            ) {
                callback?.onResult(requestId, "{}")
            }

            override fun generate(
                requestId: Long,
                prompt: String?,
                mediaPath: String?,
                mediaType: Int,
                callback: IGemmaRuntimeCallback?,
            ) {
                callback?.onResult(requestId, "ok")
            }

            override fun cancel(requestId: Long) = Unit
            override fun closeEngine() = Unit
            override fun generatePreview(
                requestId: Long,
                prompt: String?,
                instruction: String?,
                callback: IGemmaRuntimeCallback?,
            ) {
                callback?.onResult(requestId, "preview")
            }

            override fun generateText(
                requestId: Long,
                text: String?,
                instruction: String?,
                callback: IGemmaRuntimeCallback?,
            ) {
                callback?.onResult(requestId, "text")
            }

            override fun generateTranslation(
                requestId: Long,
                text: String?,
                instruction: String?,
                targetLanguage: String?,
                callback: IGemmaRuntimeCallback?,
            ) {
                callback?.onResult(requestId, "translated")
            }
        }

    private fun fakeZenzBinder(generatedText: String = "変換結果"): IZenzRuntime.Stub =
        object : IZenzRuntime.Stub() {
            override fun initialize(
                requestId: Long,
                modelPath: String?,
                nCtx: Int,
                nThreads: Int,
                callback: IZenzRuntimeCallback?,
            ) {
                callback?.onReady(requestId, 1234)
            }

            override fun generate(
                requestId: Long,
                profile: String?,
                topic: String?,
                style: String?,
                preference: String?,
                leftContext: String?,
                rightContext: String?,
                input: String?,
                maxTokens: Int,
                callback: IZenzRuntimeCallback?,
            ) {
                callback?.onStringResult(requestId, generatedText)
            }

            override fun evaluate(
                requestId: Long,
                profile: String?,
                topic: String?,
                style: String?,
                preference: String?,
                leftContext: String?,
                rightContext: String?,
                input: String?,
                candidate: String?,
                draftReviewId: String?,
                callback: IZenzRuntimeCallback?,
            ) {
                callback?.onStringResult(requestId, "")
            }

            override fun score(
                requestId: Long,
                profile: String?,
                topic: String?,
                style: String?,
                preference: String?,
                leftContext: String?,
                rightContext: String?,
                input: String?,
                candidates: Array<out String>?,
                callback: IZenzRuntimeCallback?,
            ) {
                callback?.onScoresResult(requestId, FloatArray(candidates?.size ?: 0))
            }

            override fun cancel(requestId: Long) = Unit
            override fun finishDraftReview(draftReviewId: String?) = Unit
            override fun closeEngine() = Unit
        }

    private fun newMinimalImeService(): IMEService {
        return IMEService().also { service ->
            ReflectionHelpers.callInstanceMethod<Unit>(
                service,
                "attachBaseContext",
                ClassParameter.from(
                    Context::class.java,
                    ApplicationProvider.getApplicationContext<Context>(),
                ),
            )
            service.appPreference = mock<AppPreference>()
            service.zenzRuntimeClient = mock()
            service.clipboardUtil = ClipboardUtil(ApplicationProvider.getApplicationContext())
            ReflectionHelpers.setField(service, "runtimeInputSharedPreferences", mock<SharedPreferences>())
        }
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
    fun clipboardSnapshotPairsContentAndSensitivityAtomicallyAndPreviewNeverRereadsSensitiveClip() {
        val context = RuntimeEnvironment.getApplication()
        val clipboardUtil = ClipboardUtil(context)
        val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        // 1. Atomic extraction from ClipData preserves sensitivity from the SAME ClipData instance.
        val normalClip = ClipData.newPlainText("normal", "public-text")
        val sensitiveClip = ClipData.newPlainText("secret", "password-123").apply {
            description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        val normalSnapshot = clipboardUtil.extractPrimaryClipSnapshot(normalClip)
        val sensitiveSnapshot = clipboardUtil.extractPrimaryClipSnapshot(sensitiveClip)
        assertFalse(normalSnapshot.isSensitive)
        assertEquals("public-text", (normalSnapshot.item as ClipboardItem.Text).text)
        assertTrue(sensitiveSnapshot.isSensitive)
        assertEquals("password-123", (sensitiveSnapshot.item as ClipboardItem.Text).text)

        // 2. Simulate P1 race: normal image A was captured, then system clipboard changes to sensitive
        //    clip B before preview creation runs. createPreviewItem() must derive the thumbnail from
        //    image A directly without ever re-reading the live system clipboard.
        val imageA = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
        }
        val itemA = ClipboardItem.Image(id = 0, bitmap = imageA)

        // Overwrite live system clipboard with sensitive clip B while item A is being saved.
        clipboardManager.setPrimaryClip(sensitiveClip)
        assertTrue(clipboardUtil.isPrimaryClipSensitive())

        val previewA = clipboardUtil.createPreviewItem(itemA, maxImageDimension = 256) as ClipboardItem.Image
        assertTrue(previewA.bitmap.width <= 256)
        assertTrue(previewA.bitmap.height <= 256)
        assertEquals(Color.BLUE, previewA.bitmap.getPixel(0, 0))
    }

    @Test
    fun clipboardUtilGetPrimaryClipContentPreservesFullResolutionForSensitiveImage() {
        val context = RuntimeEnvironment.getApplication()
        val clipboardUtil = ClipboardUtil(context)
        val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val imageFile = File(context.cacheDir, "sensitive_1024x512_${System.nanoTime()}.png")
        try {
            val source = Bitmap.createBitmap(1024, 512, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.GREEN)
            }
            FileOutputStream(imageFile).use { out ->
                assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
            val uri = Uri.fromFile(imageFile)
            val sensitiveImageClip = ClipData.newUri(context.contentResolver, "SensitiveImage", uri).apply {
                description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            clipboardManager.setPrimaryClip(sensitiveImageClip)
            assertTrue(clipboardUtil.isPrimaryClipSensitive())

            // Pasting path calls getPrimaryClipContent() and MUST preserve full 1024x512 resolution.
            val pastedItem = clipboardUtil.getPrimaryClipContent() as ClipboardItem.Image
            assertEquals(1024, pastedItem.bitmap.width)
            assertEquals(512, pastedItem.bitmap.height)

            // Preview snapshot path bounds sensitive image decoding while retaining isSensitive = true.
            val previewSnapshot = clipboardUtil.getPrimaryClipPreviewSnapshot()
            assertTrue(previewSnapshot.isSensitive)
            val previewImage = previewSnapshot.item as ClipboardItem.Image
            assertTrue(previewImage.bitmap.width <= 64)
            assertTrue(previewImage.bitmap.height <= 64)
        } finally {
            imageFile.delete()
        }
    }

    @Test
    fun floatingSymbolKeyboardEmojiToClipboardTabLoadsHistoryItems() {
        val service = newMinimalImeService()
        try {
            ReflectionHelpers.setField(
                service,
                "lifecycleRegistry",
                LifecycleRegistry(service).apply { currentState = Lifecycle.State.RESUMED },
            )
            val themedContext = ContextThemeWrapper(
                RuntimeEnvironment.getApplication(),
                com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
            )
            val floatingSymbolView = CustomSymbolKeyboardView(themedContext)
            val floatingBinding = mock<FloatingKeyboardLayoutBinding>()
            ReflectionHelpers.setField(floatingBinding, "floatingSymbolKeyboard", floatingSymbolView)
            val mainBinding = mock<MainLayoutBinding>()
            ReflectionHelpers.setField(service, "floatingKeyboardBinding", floatingBinding)

            // Configure floating symbol keyboard via IMEService.configureFloatingSymbolKeyboardView().
            val configureMethod = IMEService::class.java.getDeclaredMethod(
                "configureFloatingSymbolKeyboardView",
                FloatingKeyboardLayoutBinding::class.java,
                MainLayoutBinding::class.java,
            ).apply { isAccessible = true }
            configureMethod.invoke(service, floatingBinding, mainBinding)

            // Seed 1 clipboard history item while currentClipboardItems cache is empty (post-idle state).
            val historyItem = ClipboardHistoryItem(
                id = 1L,
                itemType = ItemType.TEXT,
                preview = "floating-history-item",
                contentPath = "",
            )
            ReflectionHelpers.setField(service, "latestVisibleClipboardEntities", listOf(historyItem))
            ReflectionHelpers.setField(service, "currentClipboardItems", emptyList<ClipboardItem>())
            ReflectionHelpers.setField(service, "loadedClipboardEntitiesSnapshot", emptyList<ClipboardHistoryItem>())

            // Open floating symbol keyboard on EMOJI tab with empty clipboard cache.
            val stateFlow = ReflectionHelpers.getField<MutableStateFlow<SymbolKeyboardState>>(
                service,
                "_keyboardSymbolViewState",
            )
            stateFlow.value = SymbolKeyboardState(isShown = true, mode = SymbolMode.EMOJI)

            floatingSymbolView.setSymbolLists(
                emojiList = emptyList(),
                emoticons = emptyList(),
                symbols = emptyList(),
                clipBoardItems = emptyList(),
                symbolsHistory = emptyList(),
                symbolMode = SymbolMode.EMOJI,
            )

            // Switch tab: EMOJI -> CLIPBOARD on the floating symbol keyboard.
            val modeTab = ReflectionHelpers.getField<TabLayout>(floatingSymbolView, "modeTab")
            modeTab.getTabAt(SymbolMode.CLIPBOARD.ordinal)?.select()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val loadedItems = ReflectionHelpers.getField<List<ClipboardItem>>(
                floatingSymbolView,
                "clipBoardItems",
            )
            assertEquals(1, loadedItems.size)
            assertEquals("floating-history-item", (loadedItems.single() as ClipboardItem.Text).text)

            val recycler = ReflectionHelpers.getField<RecyclerView>(floatingSymbolView, "recycler")
            assertTrue(
                "Switching from EMOJI to CLIPBOARD on floating symbol keyboard must populate RecyclerView (header + 1 item)",
                (recycler.adapter?.itemCount ?: 0) >= 1,
            )
        } finally {
            listOf("scope", "ioScope", "localFontScope").forEach {
                ReflectionHelpers.getField<CoroutineScope>(service, it).cancel()
            }
        }
    }

    @Test
    fun imeServiceResolveClipboardPreviewMasksSensitiveImage() {
        val service = newMinimalImeService()
        try {
            val secretBitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.RED)
            }
            ReflectionHelpers.setField(
                service,
                "cachedClipboardPreviewItem",
                ClipboardItem.Image(id = 0, bitmap = secretBitmap),
            )
            ReflectionHelpers.setField(service, "cachedClipboardPreviewSensitive", true)

            val snapshot = ReflectionHelpers.callInstanceMethod<Any>(
                service,
                "resolveClipboardPreviewSnapshot",
            )
            assertEquals("********", ReflectionHelpers.getField<String>(snapshot, "text"))
            assertNull(
                "Sensitive image bitmap must never be exposed in preview snapshot",
                ReflectionHelpers.getField<Bitmap?>(snapshot, "bitmap"),
            )

            // Same check for sensitive text even if live clipboard sensitivity flips later.
            ReflectionHelpers.setField(
                service,
                "cachedClipboardPreviewItem",
                ClipboardItem.Text(id = 0, text = "secret-token"),
            )
            ReflectionHelpers.setField(service, "cachedClipboardPreviewSensitive", true)
            val textSnapshot = ReflectionHelpers.callInstanceMethod<Any>(
                service,
                "resolveClipboardPreviewSnapshot",
            )
            assertEquals("********", ReflectionHelpers.getField<String>(textSnapshot, "text"))
        } finally {
            listOf("scope", "ioScope", "localFontScope").forEach {
                ReflectionHelpers.getField<CoroutineScope>(service, it).cancel()
            }
        }
    }

    @Test
    fun imeServiceIdleMemoryReleasePreservesActiveConversionSessionAndRetriesClosedSession() = runBlocking {
        val service = newMinimalImeService()
        try {
            val engine = mock<KanaKanjiEngine>()
            val activeSession = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
            ReflectionHelpers.setField(service, "kanaKanjiConversionSession", activeSession)

            // Case 1: Keyboard is actively shown (e.g., TRIM_MEMORY_RUNNING_LOW during typing).
            ReflectionHelpers.setField(service, "isInputViewActive", true)
            assertFalse(service.canReleaseConversionSessionForIdleMemory())

            // Invoke releaseIdleMemoryNow("trim_memory_10") via reflection (suspend fun).
            val releaseMethod = IMEService::class.java.getDeclaredMethod(
                "releaseIdleMemoryNow",
                String::class.java,
                kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                releaseMethod.invoke(service, "trim_memory_10", cont)
            }
            assertFalse(
                "Active conversion session must NOT be closed on TRIM_MEMORY while keyboard is active",
                activeSession.isClosed,
            )
            assertSame(
                activeSession,
                ReflectionHelpers.getField<KanaKanjiConversionSession?>(service, "kanaKanjiConversionSession"),
            )

            // Case 2: Keyboard hidden, but preedit is non-empty -> still must not close session.
            ReflectionHelpers.setField(service, "isInputViewActive", false)
            val inputFlow = ReflectionHelpers.getField<MutableStateFlow<String>>(service, "_inputString")
            inputFlow.value = "にほんご"
            assertFalse(service.canReleaseConversionSessionForIdleMemory())

            // Case 3: Keyboard hidden AND preedit empty -> idle memory release closes and clears session.
            inputFlow.value = ""
            assertTrue(service.canReleaseConversionSessionForIdleMemory())
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                releaseMethod.invoke(service, "idle_timeout", cont)
            }
            assertTrue("Idle memory release must close conversion session when truly idle", activeSession.isClosed)
            assertNull(ReflectionHelpers.getField<KanaKanjiConversionSession?>(service, "kanaKanjiConversionSession"))

            // Case 4: Concurrent close detection + retry via withActiveKanaKanjiConversionSession.
            val staleSession = KanaKanjiConversionSession(engine, ConversionBackend.LEGACY)
            ReflectionHelpers.setField(service, "kanaKanjiConversionSession", staleSession)
            val attempts = AtomicInteger(0)
            val withActiveMethod = IMEService::class.java.declaredMethods
                .single { it.name == "withActiveKanaKanjiConversionSession" }
                .apply { isAccessible = true }
            val resultPair = kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                val isClosedResult: (List<String>) -> Boolean = { it.isEmpty() }
                val block: suspend (KanaKanjiConversionSession) -> List<String> = { session ->
                    val call = attempts.incrementAndGet()
                    if (call == 1) {
                        // Simulate concurrent session teardown right before query completes.
                        session.close()
                        emptyList()
                    } else {
                        assertFalse("Retry must receive a fresh open session", session.isClosed)
                        listOf("変換候補")
                    }
                }
                withActiveMethod.invoke(service, engine, isClosedResult, block, cont)
            } as Pair<*, *>
            assertEquals(2, attempts.get())
            assertEquals(listOf("変換候補"), resultPair.second)
            val freshSession = resultPair.first as KanaKanjiConversionSession
            assertFalse(freshSession.isClosed)
            freshSession.close()
        } finally {
            listOf("scope", "ioScope", "localFontScope").forEach {
                ReflectionHelpers.getField<CoroutineScope>(service, it).cancel()
            }
        }
    }

    @Test
    fun customSymbolKeyboardSeparatesEmojiDisplayFromClipboardTabActivation() {
        val themedContext = ContextThemeWrapper(
            RuntimeEnvironment.getApplication(),
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
        )
        val view = CustomSymbolKeyboardView(themedContext)
        val selectedModes = mutableListOf<SymbolMode>()
        view.setOnModeSelectedListener { selectedModes.add(it) }

        view.setSymbolLists(
            emojiList = emptyList(),
            emoticons = emptyList(),
            symbols = emptyList(),
            clipBoardItems = emptyList(),
            symbolsHistory = emptyList(),
            symbolMode = SymbolMode.EMOJI,
        )
        assertFalse("Opening EMOJI must not mark clipboard mode active", view.isClipboardModeActive())
        assertFalse(
            "Opening EMOJI must not trigger CLIPBOARD mode selection",
            selectedModes.contains(SymbolMode.CLIPBOARD),
        )

        val modeTab = ReflectionHelpers.getField<TabLayout>(view, "modeTab")
        modeTab.getTabAt(SymbolMode.CLIPBOARD.ordinal)?.select()
        assertTrue("Selecting clipboard tab must mark clipboard mode active", view.isClipboardModeActive())
        assertTrue(
            "Selecting clipboard tab must notify modeSelectedListener so clipboard items load lazily",
            selectedModes.contains(SymbolMode.CLIPBOARD),
        )

        // Updating clipboard items asynchronously while on Clipboard tab must succeed cleanly.
        view.updateClipboardItems(listOf(ClipboardItem.Text(id = 1L, text = "copied")))
        view.release()
        assertNull(ReflectionHelpers.getField<Any?>(view, "modeSelectedListener"))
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

        // Disconnect must immediately unbind and clear serviceBound so :gemma does not leak or auto-respawn.
        assertEquals(1, unbindCount.get())
        assertFalse(serviceBoundField.getBoolean(client))
        assertEquals(config, initConfigField.get(client))
        assertEquals(3, client.modalityFlags)

        // Subsequent idle release is safely idempotent (no double unbind) and preserves config.
        assertFalse(client.releaseResidentIfIdle())
        assertEquals(1, unbindCount.get())
        assertFalse(serviceBoundField.getBoolean(client))
        assertEquals(config, initConfigField.get(client))
        assertEquals(3, client.modalityFlags)

        // Idle release still unbinds when bound and preserves config.
        serviceBoundField.setBoolean(client, true)
        assertTrue(client.releaseResidentIfIdle())
        assertEquals(2, unbindCount.get())
        assertFalse(serviceBoundField.getBoolean(client))
        assertEquals(config, initConfigField.get(client))

        // Non-blocking release also unbinds when bound and preserves config.
        serviceBoundField.setBoolean(client, true)
        assertTrue(client.releaseResidentIfIdleNonBlocking())
        assertEquals(3, unbindCount.get())
        assertFalse(serviceBoundField.getBoolean(client))
        assertEquals(config, initConfigField.get(client))
    }

    @Test
    fun gemmaRuntimeClientUnbindsNonCancellablyWhenConnectCancelledMidBindAndRecovers() = runBlocking {
        assumeTrue("Gemma service binding is only enabled in full flavor", AppVariantConfig.hasGemma)
        val bindStarted = CompletableDeferred<ServiceConnection>()
        val deliverConnected = AtomicBoolean(false)
        val unbindCount = AtomicInteger(0)
        val fakeBinder = fakeGemmaBinder("cpu")

        val fakeContext = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
                if (!bindStarted.isCompleted) {
                    bindStarted.complete(conn)
                }
                if (deliverConnected.get()) {
                    conn.onServiceConnected(null, fakeBinder)
                }
                return true
            }

            override fun unbindService(conn: ServiceConnection) {
                unbindCount.incrementAndGet()
            }
        }
        val client = GemmaRuntimeClient(fakeContext)

        // Launch on Main.immediate so bindService runs immediately on the Robolectric main thread
        // and suspends at pending.await() until cancelled.
        val job = launch(Dispatchers.Main.immediate) {
            client.initialize("/tmp/model.task", "cpu")
        }
        val capturedConn = withTimeout(5_000L) { bindStarted.await() }

        // Cancel coroutine while pending.await() is suspended -> NonCancellable unbind must run.
        job.cancelAndJoin()
        assertEquals("Cancelled connect() must unbind ServiceConnection non-cancellably", 1, unbindCount.get())

        val serviceBoundField = GemmaRuntimeClient::class.java.getDeclaredField("serviceBound").apply {
            isAccessible = true
        }
        val runtimeField = GemmaRuntimeClient::class.java.getDeclaredField("runtime").apply {
            isAccessible = true
        }
        assertFalse(serviceBoundField.getBoolean(client))
        assertNull(runtimeField.get(client))

        // A late/stale onServiceConnected callback arriving after cancellation must be ignored.
        capturedConn.onServiceConnected(null, fakeBinder)
        assertNull("Stale onServiceConnected must not retain runtime after unbind", runtimeField.get(client))

        // Subsequent initialize() with synchronous onServiceConnected inside bindService must succeed cleanly.
        deliverConnected.set(true)
        val backend = withTimeout(5_000L) {
            client.initialize("/tmp/model.task", "cpu")
        }
        assertEquals("cpu", backend)
        assertTrue(serviceBoundField.getBoolean(client))
        assertNotNull(runtimeField.get(client))
    }

    @Test
    fun zenzRuntimeClientUnbindsOnCancelAndCloseImmediatelyUnblocksPendingConnect() = runBlocking {
        assumeTrue("Zenz service binding is only enabled in full flavor", AppVariantConfig.hasZenz)
        val firstBindStarted = CompletableDeferred<ServiceConnection>()
        val secondBindStarted = CompletableDeferred<ServiceConnection>()
        val bindCallCount = AtomicInteger(0)
        val unbindCount = AtomicInteger(0)
        val fakeBinder = fakeZenzBinder("東京")
        val autoConnect = AtomicBoolean(false)

        val fakeContext = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
                val n = bindCallCount.incrementAndGet()
                if (n == 1 && !firstBindStarted.isCompleted) firstBindStarted.complete(conn)
                if (n == 2 && !secondBindStarted.isCompleted) secondBindStarted.complete(conn)
                if (autoConnect.get()) {
                    conn.onServiceConnected(null, fakeBinder)
                }
                return true
            }

            override fun unbindService(conn: ServiceConnection) {
                unbindCount.incrementAndGet()
            }
        }
        val client = ZenzRuntimeClient(fakeContext)
        val config = ZenzRuntimeConfig("/tmp/zenz.gguf", 512, 2)

        // 1. Cancel mid-connect -> must unbind non-cancellably and reject stale onServiceConnected.
        val job1 = launch(Dispatchers.Main.immediate) {
            client.generate(config, "", "", "", "", "", "", "とうきょう", 16)
        }
        val conn1 = withTimeout(5_000L) { firstBindStarted.await() }
        job1.cancelAndJoin()
        assertEquals(1, unbindCount.get())

        val runtimeField = ZenzRuntimeClient::class.java.getDeclaredField("runtime").apply {
            isAccessible = true
        }
        conn1.onServiceConnected(null, fakeBinder)
        assertNull("Stale onServiceConnected must be ignored after cancelled connect()", runtimeField.get(client))

        // 2. Calling close() while another connect() is awaiting pending.await() must cancel it immediately.
        val job2 = launch(Dispatchers.Main.immediate) {
            client.generate(config, "", "", "", "", "", "", "とうきょう", 16)
        }
        withTimeout(5_000L) { secondBindStarted.await() }
        client.close()
        withTimeout(2_000L) { job2.join() }
        assertTrue("close() must unblock awaiting connect() immediately via cancellation", job2.isCancelled)
        assertEquals(2, unbindCount.get())

        // 3. Reconnecting after cancel + close must succeed cleanly.
        autoConnect.set(true)
        val generated = withTimeout(5_000L) {
            client.generate(config, "", "", "", "", "", "", "とうきょう", 16)
        }
        assertEquals("東京", generated)
        client.close()
        assertEquals(3, unbindCount.get())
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
}
