package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Activity
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.kazumaproject.core.data.clicked_symbol.SymbolMode
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.gojuon_keyboard.GojuonKeyboardView
import com.kazumaproject.symbol_keyboard.CustomSymbolKeyboardView
import com.kazumaproject.tenkey.TenKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyboardModuleLifecycleLeakRegressionTest {

    private fun createThemedHost(): Pair<ContextThemeWrapper, FrameLayout> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val themed = ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
        )
        val host = FrameLayout(themed).also { activity.setContentView(it) }
        return themed to host
    }

    @Test
    fun tenKeyCancelsScopeOnDetachAndResumesInputModeCollectionOnReattach() {
        val (themed, host) = createThemedHost()
        @Suppress("DEPRECATION")
        val tenKey = TenKey(themed, Robolectric.buildAttributeSet().build())
        host.addView(tenKey)

        val activeJobBeforeDetach = ReflectionHelpers.getField<Job?>(tenKey, "inputModeCollectJob")
        assertTrue("TenKey must collect currentInputMode while attached", activeJobBeforeDetach?.isActive == true)

        host.removeView(tenKey)
        assertNull(
            "TenKey.onDetachedFromWindow() must cancel and clear inputModeCollectJob",
            ReflectionHelpers.getField<Job?>(tenKey, "inputModeCollectJob"),
        )
        assertTrue(activeJobBeforeDetach?.isCancelled == true)

        // Mutate input mode while detached, then reattach and confirm collection resumes cleanly.
        ReflectionHelpers.getField<MutableStateFlow<InputMode>>(tenKey, "_currentInputMode").value =
            InputMode.ModeEnglish
        host.addView(tenKey)
        val resumedJob = ReflectionHelpers.getField<Job?>(tenKey, "inputModeCollectJob")
        assertTrue("TenKey must restart input mode collection on reattach", resumedJob?.isActive == true)
        assertEquals(InputMode.ModeEnglish, ReflectionHelpers.getField<Any>(tenKey, "lastAppliedInputMode"))
    }

    @Test
    fun gojuonKeyboardViewDoesNotLazilyInitializeIndependentTouchesOnDetach() {
        val (themed, host) = createThemedHost()
        val gojuon = GojuonKeyboardView(themed)
        host.addView(gojuon)
        host.removeView(gojuon)

        val lazyHolder = ReflectionHelpers.getField<Lazy<*>>(gojuon, "independentTouchesLazy")
        assertTrue("Unused independentTouches must remain uninitialized on detach", !lazyHolder.isInitialized())
    }

    @Test
    fun customSymbolKeyboardCancelsPagingJobOnDetach() {
        val (themed, host) = createThemedHost()
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val lifecycle: Lifecycle get() = registry
        }
        val view = CustomSymbolKeyboardView(themed)
        view.setLifecycleOwner(owner)
        host.addView(view)
        view.setSymbolLists(
            emojiList = emptyList(),
            emoticons = emptyList(),
            symbols = emptyList(),
            clipBoardItems = emptyList(),
            symbolsHistory = emptyList(),
            symbolMode = SymbolMode.EMOJI,
        )

        val jobBeforeDetach = ReflectionHelpers.getField<Job?>(view, "pagingJob")
        host.removeView(view)

        assertNull(
            "CustomSymbolKeyboardView.onDetachedFromWindow() must cancel and clear pagingJob",
            ReflectionHelpers.getField<Job?>(view, "pagingJob"),
        )
        if (jobBeforeDetach != null) {
            assertTrue(jobBeforeDetach.isCancelled || jobBeforeDetach.isCompleted)
        }
        owner.registry.currentState = Lifecycle.State.DESTROYED
    }
}
