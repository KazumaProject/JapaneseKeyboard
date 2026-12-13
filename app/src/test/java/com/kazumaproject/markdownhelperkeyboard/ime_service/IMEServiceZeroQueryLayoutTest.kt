package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.FrameLayout
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IMEServiceZeroQueryLayoutTest {
    @Test
    fun independentToolbarIsExcludedFromNextWordMeasurementAndOffsetIsReset() {
        val service = Robolectric.buildService(IMEService::class.java).get()
        val context = ContextThemeWrapper(service, R.style.Theme_MarkdownKeyboard)
        val binding = MainLayoutBinding.inflate(LayoutInflater.from(context))
        fun set(name: String, value: Any) {
            IMEService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(service, value)
        }
        set("mainLayoutBinding", binding)
        set("shortcutTollbarVisibility", true)
        set("shortcutToolbarHeightDp", 36)
        val update = IMEService::class.java.getDeclaredMethod(
            "updateCandidateStripPresentation", MainLayoutBinding::class.java,
            Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        fun topOffset(content: CandidateStripContent, integrated: Boolean): Int {
            set("currentCandidateStripContent", content)
            set("shortcutToolbarIntegratedInSuggestion", integrated)
            update.invoke(service, binding, false, false)
            return (binding.suggestionViewParent.layoutParams as FrameLayout.LayoutParams).topMargin
        }

        val words = CandidateStripContent.ZeroQuerySuggestions(
            candidates = listOf(Candidate("は", 1, 1u, 0)), useNormalCandidateStyle = true
        )
        assertEquals(context.dpToPx(36), topOffset(words, integrated = false))
        assertEquals(0, topOffset(words, integrated = true))
        set("shortcutToolbarHeightDp", 48)
        assertEquals(context.dpToPx(48), topOffset(words, integrated = false))
        assertEquals(0, topOffset(CandidateStripContent.Empty, integrated = false))
    }
}
