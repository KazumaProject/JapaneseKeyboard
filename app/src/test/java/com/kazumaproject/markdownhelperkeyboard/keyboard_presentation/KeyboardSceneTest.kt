package com.kazumaproject.markdownhelperkeyboard.keyboard_presentation

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.widget.LinearLayout
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidateSurfaceHost
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import org.junit.Assert.assertArrayEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyboardSceneTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().apply()
        AppPreference.init(context)
        AppPreference.candidate_view_empty_height_dp = 60
        AppPreference.candidate_view_height_dp = 80
    }

    private fun keyboard(id: KeyboardSkinId): MainLayoutBinding {
        val themed = KeyboardPresentationContext.create(context, id)
        val binding = MainLayoutBinding.inflate(LayoutInflater.from(themed))
        binding.keyboardTouchEffectContainer.layoutParams.height = 220
        binding.root.setPadding(0, 0, 0, 24)
        KeyboardContainerPresentation(themed, id).apply(binding)
        return binding
    }

    // Compare screen pixels from the common top of the strip to the bottom inset.
    // Exclude the rounded corners but keep the moon, bubbles and gradient in the sample.
    private fun MainLayoutBinding.render(strip: Int, backdrop: Drawable = root.background): IntArray {
        val bitmap = Bitmap.createBitmap(400, 60 + 220 + 24, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.clipOutRect(0, 0, 18, 18)
        canvas.clipOutRect(bitmap.width - 18, 0, bitmap.width, 18)
        canvas.translate(0f, (60 - strip).toFloat())
        backdrop.setBounds(0, 0, bitmap.width, strip + 220 + 24)
        backdrop.draw(canvas)
        return IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }
    }

    @Test fun changingCandidateStripHeightKeepsTheSceneAlignedWithTheKeys() {
        for (id in listOf(KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY)) {
            val host = keyboard(id)
            val idle = host.render(strip = 60)
            assertArrayEquals("$id growing", idle, host.render(strip = 80))
            assertArrayEquals("$id shrinking", idle, host.render(strip = 60))
            assertArrayEquals("$id reopening while composing", idle, keyboard(id).render(strip = 80))
        }
    }

    @Test fun detachingTheStripKeepsTheCompleteArtworkAndReattachingRestoresAlignment() {
        for (id in listOf(KeyboardSkinId.FIREFLY_NIGHT, KeyboardSkinId.RAMUNE_GUMMY)) {
            val binding = keyboard(id)
            val idle = binding.render(strip = 60)
            val candidates = with(binding) {
                CandidateSurfaceHost(shortcutToolbarRecyclerview, candidateTabLayout,
                    suggestionViewParent, suggestionRecyclerView, candidatesRowView)
            }
            candidates.attach(LinearLayout(binding.root.context))
            // With no docked strip, the artwork should fit the available height exactly.
            val reference = requireNotNull(KeyboardSkinRegistry.find(id)).keyboardDrawable(context.resources)
            assertArrayEquals("$id detached", binding.render(0, reference), binding.render(0))
            candidates.detach()
            assertArrayEquals("$id redocked", idle, binding.render(strip = 80))
        }
    }
}
