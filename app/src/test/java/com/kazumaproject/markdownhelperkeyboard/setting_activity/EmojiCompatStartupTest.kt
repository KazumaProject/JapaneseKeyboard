package com.kazumaproject.markdownhelperkeyboard.setting_activity

import android.annotation.SuppressLint
import android.content.Context
import android.view.ContextThemeWrapper
import androidx.emoji2.text.EmojiCompat
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.textview.MaterialTextView
import com.kazumaproject.markdownhelperkeyboard.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EmojiCompatStartupTest {

    private var previousInstance: EmojiCompat? = null

    @Before
    fun savePreviousEmojiCompat() {
        previousInstance = if (EmojiCompat.isConfigured()) EmojiCompat.get() else null
    }

    @After
    @SuppressLint("RestrictedApi")
    fun restorePreviousEmojiCompat() {
        EmojiCompat.reset(previousInstance)
    }

    @Test
    fun applicationOnCreateStartsEmojiCompatLoadWithoutActivityResume() {
        val loader = RecordingMetadataLoader(completeImmediately = false)
        EmojiCompat.reset(ManualConfig(loader))
        assertTrue(EmojiCompat.isConfigured())
        assertEquals(EmojiCompat.LOAD_STATE_DEFAULT, EmojiCompat.get().loadState)
        assertEquals(0, loader.loadCalls)

        val app = ApplicationProvider.getApplicationContext<Application>()
        app.onCreate()

        assertEquals(1, loader.loadCalls)
        assertEquals(EmojiCompat.LOAD_STATE_LOADING, EmojiCompat.get().loadState)
    }

    @Test
    @SuppressLint("RestrictedApi")
    fun startLoadIfNeededReturnsFalseWhenNotConfigured() {
        EmojiCompat.reset(null as EmojiCompat?)
        assertFalse(EmojiCompat.isConfigured())
        assertFalse(EmojiCompatStartup.startLoadIfNeeded())
    }

    @Test
    fun startLoadIfNeededTriggersManualLoaderOnce() {
        val loader = RecordingMetadataLoader(completeImmediately = false)
        EmojiCompat.reset(ManualConfig(loader))

        assertEquals(EmojiCompat.LOAD_STATE_DEFAULT, EmojiCompat.get().loadState)
        assertEquals(0, loader.loadCalls)

        assertTrue(EmojiCompatStartup.startLoadIfNeeded())
        assertEquals(1, loader.loadCalls)
        assertEquals(EmojiCompat.LOAD_STATE_LOADING, EmojiCompat.get().loadState)

        // Idempotent while already loading.
        assertFalse(EmojiCompatStartup.startLoadIfNeeded())
        assertEquals(1, loader.loadCalls)
    }

    @Test
    fun startLoadIfNeededSkipsWhenDefaultStrategyAlreadyStarted() {
        val loader = RecordingMetadataLoader(completeImmediately = false)
        EmojiCompat.reset(DefaultStrategyConfig(loader))

        assertEquals(1, loader.loadCalls)
        assertEquals(EmojiCompat.LOAD_STATE_LOADING, EmojiCompat.get().loadState)
        assertFalse(EmojiCompatStartup.startLoadIfNeeded())
        assertEquals(1, loader.loadCalls)
    }

    @Test
    fun repeatedSetTextAccumulatesOnlyWhileUnloadedAndStopsOnceStartupLoadRuns() {
        val themedContext = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Context>(),
            R.style.Theme_MarkdownKeyboard,
        )

        // Without startup load, manual EmojiCompat stays LOAD_STATE_DEFAULT and every
        // MaterialTextView.setText() call registers another InitCallback entry.
        val unloadedLoader = RecordingMetadataLoader(completeImmediately = false)
        val unloadedEmojiCompat = EmojiCompat.reset(ManualConfig(unloadedLoader))
        val textViewBeforeFix = MaterialTextView(themedContext)
        repeat(20) { index ->
            textViewBeforeFix.text = "候補$index"
        }
        assertTrue(
            "Expected callbacks to accumulate while LOAD_STATE_DEFAULT",
            pendingInitCallbackCount(unloadedEmojiCompat) >= 20,
        )

        // With startup load triggered, EmojiCompat transitions out of LOAD_STATE_DEFAULT
        // and repeated MaterialTextView.setText() calls accumulate zero callbacks.
        val loadedLoader = RecordingMetadataLoader(completeImmediately = true)
        val loadedEmojiCompat = EmojiCompat.reset(ManualConfig(loadedLoader))
        assertTrue(EmojiCompatStartup.startLoadIfNeeded())
        assertEquals(1, loadedLoader.loadCalls)
        assertNotEquals(EmojiCompat.LOAD_STATE_DEFAULT, loadedEmojiCompat.loadState)

        val textViewAfterFix = MaterialTextView(themedContext)
        repeat(20) { index ->
            textViewAfterFix.text = "候補$index"
        }
        assertEquals(0, pendingInitCallbackCount(loadedEmojiCompat))
    }

    private fun pendingInitCallbackCount(emojiCompat: EmojiCompat): Int {
        val field = EmojiCompat::class.java.getDeclaredField("mInitCallbacks")
        field.isAccessible = true
        val callbacks = field.get(emojiCompat) as Collection<*>
        return callbacks.size
    }

    private class RecordingMetadataLoader(
        private val completeImmediately: Boolean,
    ) : EmojiCompat.MetadataRepoLoader {
        var loadCalls = 0
            private set

        override fun load(loaderCallback: EmojiCompat.MetadataRepoLoaderCallback) {
            loadCalls += 1
            if (completeImmediately) {
                loaderCallback.onFailed(RuntimeException("no font provider in unit test"))
            }
        }
    }

    private class ManualConfig(
        loader: EmojiCompat.MetadataRepoLoader,
    ) : EmojiCompat.Config(loader) {
        init {
            setMetadataLoadStrategy(EmojiCompat.LOAD_STRATEGY_MANUAL)
        }
    }

    private class DefaultStrategyConfig(
        loader: EmojiCompat.MetadataRepoLoader,
    ) : EmojiCompat.Config(loader) {
        init {
            setMetadataLoadStrategy(EmojiCompat.LOAD_STRATEGY_DEFAULT)
        }
    }
}
