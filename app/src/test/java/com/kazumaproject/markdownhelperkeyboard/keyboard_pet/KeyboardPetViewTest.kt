package com.kazumaproject.markdownhelperkeyboard.keyboard_pet

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidateSurfaceHost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h700dp-mdpi")
class KeyboardPetViewTest {
    private val owner = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = owner.get()
    private val context = ContextThemeWrapper(activity, R.style.Theme_MarkdownKeyboard)
    private val binding = MainLayoutBinding.inflate(LayoutInflater.from(context))
    private val host = binding.root
    private val pet = binding.keyboardPet
    private val parent = FrameLayout(activity)
    private val enabled = PetSettings(enabled = true)

    @After fun tearDown() = owner.close()

    private fun attach() {
        binding.candidateTabLayout.visibility = View.GONE
        binding.shortcutToolbarRecyclerview.visibility = View.GONE
        binding.suggestionRecyclerView.layoutParams.height = 60
        binding.suggestionVisibility.visibility = View.VISIBLE
        activity.setContentView(parent)
        parent.addView(host)
        layout()
    }

    private fun layout(width: Int = 360) {
        val height = 60 + binding.keyboardTouchEffectContainer.layoutParams.height
        host.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        host.layout(0, 0, width, height)
    }

    @Test fun enablingReservesOnlyTheEndOfTheStripAndDisablingRestoresIt() {
        attach()
        val row = binding.suggestionRecyclerView
        val expand = binding.suggestionVisibility
        val originalWidth = row.width
        assertEquals(View.GONE, pet.visibility)
        assertNull(host.keyboardPet)
        assertEquals(host.width, expand.right)

        enabled.save(context)
        layout()
        assertSame(pet, host.keyboardPet)
        assertEquals(View.VISIBLE, pet.visibility)
        assertTrue(pet.width > 0)
        assertEquals(row.height, pet.height)
        assertEquals(originalWidth - pet.width, row.width)
        assertEquals(row.right, expand.left)
        assertEquals(expand.right, pet.left)
        assertEquals(host.width, pet.right)

        enabled.copy(selected = PetKind.DOG).save(context)
        assertEquals(context.getString(R.string.keyboard_pet_dog), pet.contentDescription)
        enabled.copy(enabled = false).save(context)
        layout()
        assertNull(host.keyboardPet)
        assertEquals(View.GONE, pet.visibility)
        assertEquals(originalWidth, row.width)
    }

    @Test fun resizingKeepsSpaceForCandidatesAndRestoresTheSamePet() {
        enabled.save(context)
        attach()
        val fullWidth = pet.width
        val row = binding.suggestionRecyclerView
        val expand = binding.suggestionVisibility

        layout(128) // Minimum keyboard width (32%) on a 400dp display.
        assertEquals(View.GONE, pet.visibility)
        assertEquals(host.width - expand.width, row.width)
        assertEquals(host.width, expand.right)

        layout(240)
        assertEquals(View.VISIBLE, pet.visibility)
        assertTrue(pet.width in 48 until fullWidth)
        assertTrue(row.width >= 3 * 48)
        assertEquals(expand.right, pet.left)

        layout()
        assertEquals(fullWidth, pet.width)
        assertSame(pet, host.keyboardPet)
    }

    @Test fun expandingCandidatesReleasesThePetSlotUntilTheListCloses() {
        enabled.save(context)
        attach()
        val row = binding.suggestionRecyclerView
        val normalWidth = row.width
        val petWidth = pet.width
        binding.candidatesRowView.visibility = View.VISIBLE
        layout()
        assertEquals(View.GONE, pet.visibility)
        assertEquals(normalWidth + petWidth, row.width)
        assertEquals(host.width, binding.suggestionVisibility.right)

        binding.candidatesRowView.visibility = View.GONE
        layout()
        assertEquals(View.VISIBLE, pet.visibility)
        assertEquals(normalWidth, row.width)
    }

    @Test fun floatingCandidatePanelReleasesThePetSlotAndDockingRestoresIt() {
        enabled.save(context)
        attach()
        val row = binding.suggestionRecyclerView
        val dockedWidth = row.width
        val panel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        parent.addView(panel)
        val surface = CandidateSurfaceHost(
            binding.shortcutToolbarRecyclerview, binding.candidateTabLayout,
            binding.suggestionViewParent, row, binding.candidatesRowView,
        )
        surface.attach(panel)
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(host.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, host.width, 240)
        assertNull(host.keyboardPet)
        assertEquals(host.width - binding.suggestionVisibility.width, row.width)
        assertEquals(View.GONE, pet.visibility)

        surface.detach()
        layout()
        assertSame(pet, host.keyboardPet)
        assertEquals(View.VISIBLE, pet.visibility)
        assertEquals(dockedWidth, row.width)
    }

    @Test fun themeGalleryPreviewWithoutKeyAreaDoesNotReserveSpaceOrDraw() {
        enabled.save(context)
        host.removeView(binding.keyboardTouchEffectContainer)
        attach()
        assertNull(host.keyboardPet)
        assertEquals(View.GONE, pet.visibility)
        host.draw(Canvas(Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)))
    }

    @Test fun detachingClearsTheHostAndReattachingReadsCurrentPreferences() {
        enabled.save(context)
        attach()
        assertSame(pet, host.keyboardPet)
        parent.removeView(host)
        assertNull(host.keyboardPet)

        enabled.copy(enabled = false).save(context)
        parent.addView(host)
        layout()
        assertNull(host.keyboardPet)
        assertEquals(View.GONE, pet.visibility)
        assertEquals(host.width, binding.suggestionVisibility.right)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun acceptedKeyPressDrawsAPawWithoutTakingTheTouchSequence() {
        enabled.save(context)
        val actions = mutableListOf<Int>()
        val key = object : View(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                actions.add(event.actionMasked)
                return true
            }
        }
        host.addView(key, FrameLayout.LayoutParams(64, 64, Gravity.BOTTOM or Gravity.START))
        attach()

        val x = key.left + key.width / 2
        val y = key.top + key.height / 2
        val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fun keyPixels(): IntArray {
            bitmap.eraseColor(0)
            host.draw(canvas)
            return IntArray(144).also { bitmap.getPixels(it, 0, 12, x - 6, y - 6, 12, 12) }
        }

        val untouched = keyPixels()
        val now = SystemClock.uptimeMillis()
        val sequence = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)
        for (action in sequence) {
            val event = MotionEvent.obtain(now, now, action, x.toFloat(), y.toFloat(), 0)
            try {
                assertTrue(host.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        assertEquals(sequence, actions)
        ShadowSystemClock.advanceBy(Duration.ofMillis(120))
        assertFalse(untouched.contentEquals(keyPixels()))
        ShadowSystemClock.advanceBy(Duration.ofMillis(600))
        assertTrue(untouched.contentEquals(keyPixels()))
    }
}
