package com.kazumaproject.markdownhelperkeyboard.keyboard_pet

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidateSurfaceHost
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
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
import org.robolectric.Shadows.shadowOf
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
        AppPreference.init(context)
        binding.candidateTabLayout.visibility = View.GONE
        binding.shortcutToolbarRecyclerview.visibility = View.GONE
        binding.suggestionRecyclerView.layoutParams.height = 60
        binding.suggestionVisibility.visibility = View.VISIBLE
        activity.setContentView(parent)
        parent.addView(host)
        layout()
    }

    private fun layout(width: Int = 360, stripHeight: Int = 60) {
        val height = stripHeight + binding.keyboardTouchEffectContainer.layoutParams.height
        host.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        host.layout(0, 0, width, height)
    }

    @Test fun enablingReservesOnlyTheEndOfTheStripAndDisablingRestoresIt() {
        attach()
        val row = binding.suggestionRecyclerView
        val expand = binding.suggestionVisibilitySlot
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
        assertEquals(View.GONE, expand.visibility)
        assertEquals(host.width - pet.width, row.width)
        assertEquals(row.right, pet.left)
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
        val expand = binding.suggestionVisibilitySlot

        layout(128) // Minimum keyboard width (32%) on a 400dp display.
        assertEquals(View.GONE, pet.visibility)
        assertEquals(host.width - expand.width, row.width)
        assertEquals(host.width, expand.right)

        layout(204)
        assertEquals(View.VISIBLE, pet.visibility)
        assertTrue(pet.width in 48 until fullWidth)
        assertTrue(row.width >= 3 * 48)
        assertEquals(View.GONE, expand.visibility)
        assertEquals(row.right, pet.left)

        layout()
        assertEquals(fullWidth, pet.width)
        assertSame(pet, host.keyboardPet)
    }

    @Test fun expandingCandidatesKeepsThePetInPlaceToCloseTheList() {
        enabled.save(context)
        attach()
        val row = binding.suggestionRecyclerView
        val normalWidth = row.width
        binding.candidatesRowView.visibility = View.VISIBLE
        layout()
        assertEquals(View.VISIBLE, pet.visibility)
        assertEquals(normalWidth, row.width)
        assertFalse(binding.suggestionVisibility.isShown)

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
        val arrowWidth = binding.suggestionVisibility.layoutParams.width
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
        assertEquals(host.width - arrowWidth, row.width)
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
        assertEquals(host.width, binding.suggestionVisibilitySlot.right)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun changingCandidateHeightKeepsTheSamePetAtTheKeyEdge() {
        enabled.save(context)
        attach()
        fun silhouette(stripHeight: Int): Pair<Int, Int> {
            val row = binding.suggestionRecyclerView
            row.layoutParams = row.layoutParams.apply { height = stripHeight }
            layout(stripHeight = stripHeight)
            assertEquals(stripHeight, row.height)
            assertEquals(40, pet.height)
            val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
            pet.drawOnKeyboard(Canvas(bitmap))
            val rim = binding.keyboardTouchEffectContainer.top
            val pixels = IntArray(pet.width * 48)
            bitmap.getPixels(pixels, 0, pet.width, pet.left, rim - 40, pet.width, 48)
            val opaque = pixels.indices.filter { pixels[it] ushr 24 > 127 }
            assertTrue(opaque.isNotEmpty())
            return opaque.first() / pet.width to opaque.last() / pet.width
        }
        for ((idle, typing) in listOf(40 to 80, 80 to 40)) {
            AppPreference.candidate_view_empty_height_dp = idle
            AppPreference.candidate_view_height_dp = typing
            for (kind in PetKind.entries) {
                enabled.copy(selected = kind).save(context)
                assertEquals(kind.name, silhouette(idle), silhouette(typing))
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun emptyRowAtStartOfPreeditKeepsThePetVisibleAndTappable() {
        enabled.save(context)
        attach()
        binding.suggestionVisibility.visibility = View.GONE
        val row = binding.suggestionRecyclerView
        row.layoutParams = row.layoutParams.apply { height = FrameLayout.LayoutParams.WRAP_CONTENT }
        layout()
        assertEquals(0, binding.suggestionRecyclerView.height)
        assertEquals(60, pet.height)
        assertTrue(pet.isShown)
        assertTrue(pet.performClick())
        val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        pet.drawOnKeyboard(Canvas(bitmap))
        val pixels = IntArray(pet.width * pet.height)
        val top = binding.keyboardTouchEffectContainer.top - pet.height
        bitmap.getPixels(pixels, 0, pet.width, pet.left, top, pet.width, pet.height)
        assertTrue(pixels.any { it != 0 })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pawsAndTongueCrossTheWindowEdgeWithoutTakingInputOrMovingThePet() {
        val actions = mutableListOf<Int>()
        val key = object : View(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                actions.add(event.actionMasked)
                return true
            }
        }
        host.addView(key, FrameLayout.LayoutParams(240, 64, Gravity.BOTTOM or Gravity.START))
        attach()
        for (kind in PetKind.entries) {
            enabled.copy(selected = kind).save(context)
            layout()
            host.offsetTopAndBottom(240)
            val screen = IntArray(2).also(host::getLocationOnScreen)
            val keyboard = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
            fun draw() {
                keyboard.eraseColor(0)
                pet.drawOnKeyboard(Canvas(keyboard))
            }
            fun layer() = WindowInspector.getGlobalWindowViews().filterIsInstance<PetReachLayer>().singleOrNull()
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, x: Int, y: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
                try {
                    assertTrue(host.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
                draw()
            }
            draw()
            actions.clear()
            send(MotionEvent.ACTION_DOWN, 40, key.top + 32)
            ShadowSystemClock.advanceBy(Duration.ofMillis(600))
            draw()
            assertNull(layer())
            val perch = IntArray(2).also(pet::getLocationOnScreen)
            send(MotionEvent.ACTION_MOVE, 60, -120)
            val outside = checkNotNull(layer())
            val params = outside.layoutParams as WindowManager.LayoutParams
            assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
            assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
            assertSame(host.applicationWindowToken, params.token)
            val image = Bitmap.createBitmap(400, 700, Bitmap.Config.ARGB_8888)
            fun render() {
                image.eraseColor(0)
                outside.draw(Canvas(image))
            }
            val origin = IntArray(2).also(outside::getLocationOnScreen)
            val left = screen[0] - origin[0]
            val top = screen[1] - origin[1]
            render()
            assertTrue("$kind tip", image.getPixel(left + 60, top - 120) != 0)
            val inside = IntArray(host.width * 60)
            image.getPixels(inside, 0, host.width, left, top, host.width, 60)
            assertTrue(inside.any { it != 0 })
            draw()
            keyboard.getPixels(inside, 0, host.width, 0, 0, host.width, 60)
            assertTrue(inside.all { it == 0 })
            send(MotionEvent.ACTION_MOVE, 180, -160)
            assertSame(outside, layer())
            render()
            assertEquals(0, image.getPixel(left + 60, top - 120))
            assertTrue(image.getPixel(left + 180, top - 160) != 0)
            assertTrue(perch.contentEquals(IntArray(2).also(pet::getLocationOnScreen)))
            val end = if (kind == PetKind.CAT) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
            send(end, 180, -160)
            ShadowSystemClock.advanceBy(Duration.ofMillis(600))
            draw()
            keyboard.getPixels(inside, 0, host.width, 0, 0, host.width, 60)
            assertTrue(inside.any { it != 0 })
            assertSame(outside, layer())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            assertNull(layer())
            assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE, end), actions)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun clampedMovesUseTheWindowPositionOnlyDuringDispatchAndResetOnReentryOrDetach() {
        enabled.save(context)
        attach()
        host.offsetTopAndBottom(200)
        val screen = IntArray(2).also(host::getLocationOnScreen)
        val canvas = Canvas(Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888))
        pet.drawOnKeyboard(canvas)
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, y: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 120f, y.toFloat(), 0)
            try {
                pet.observeKeys(event)
            } finally {
                event.recycle()
            }
            pet.drawOnKeyboard(canvas)
        }
        fun layer() = WindowInspector.getGlobalWindowViews().filterIsInstance<PetReachLayer>().singleOrNull()
        send(MotionEvent.ACTION_DOWN, host.height - 40)
        ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        val original = MotionEvent.obtain(
            down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, screen[0] + 120f, screen[1] - 100f, 0
        )
        try {
            assertTrue(pet.withWindowTouch(original) {
                send(MotionEvent.ACTION_MOVE, 0)
                true
            })
        } finally {
            original.recycle()
        }
        val first = checkNotNull(layer())
        val layerOrigin = IntArray(2).also(first::getLocationOnScreen)
        val image = Bitmap.createBitmap(400, 700, Bitmap.Config.ARGB_8888)
        first.draw(Canvas(image))
        assertTrue(image.getPixel(screen[0] + 120 - layerOrigin[0], screen[1] - 100 - layerOrigin[1]) != 0)
        send(MotionEvent.ACTION_MOVE, host.height - 40)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
        assertNull(layer())
        send(MotionEvent.ACTION_MOVE, -100)
        val second = checkNotNull(layer())
        parent.removeView(host)
        assertNull(second.parent)
        assertNull(layer())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun holdingAndSlidingMovesTheSamePawUntilReleaseOrCancel() {
        enabled.save(context)
        val actions = mutableListOf<Int>()
        val key = object : View(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                actions.add(event.actionMasked)
                return true
            }
        }
        host.addView(key, FrameLayout.LayoutParams(240, 64, Gravity.BOTTOM or Gravity.START))
        attach()
        val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        val y = key.top + 32
        fun pawAt(x: Int): Boolean {
            bitmap.eraseColor(0)
            pet.drawOnKeyboard(Canvas(bitmap))
            return bitmap.getPixel(x, y) != 0
        }
        assertFalse(pawAt(30))
        for (end in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, x: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
                try {
                    assertTrue(host.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
            actions.clear()
            send(MotionEvent.ACTION_DOWN, 30)
            ShadowSystemClock.advanceBy(Duration.ofMillis(1500))
            assertTrue(pawAt(30))
            send(MotionEvent.ACTION_MOVE, 196)
            assertFalse(pawAt(30))
            assertTrue(pawAt(196))
            send(end, 196)
            ShadowSystemClock.advanceBy(Duration.ofMillis(600))
            assertFalse(pawAt(196))
            assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, end), actions)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun chameleonFollowsSlidesWithoutLeavingPawPrintsAndResetsWhenSwitched() {
        enabled.copy(selected = PetKind.CHAMELEON).save(context)
        attach()
        assertEquals(context.getString(PetKind.CHAMELEON.titleRes), pet.contentDescription)
        val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        val y = host.height - 32
        fun pixelsAt(x: Int): IntArray {
            bitmap.eraseColor(0)
            pet.drawOnKeyboard(Canvas(bitmap))
            return IntArray(24 * 24).also { bitmap.getPixels(it, 0, 24, x - 12, y - 12, 24, 24) }
        }
        fun send(action: Int, x: Int) {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, action, x.toFloat(), y.toFloat(), 0)
            try {
                pet.observeKeys(event)
            } finally {
                event.recycle()
            }
        }

        assertTrue(pixelsAt(40).all { it == 0 })
        for (end in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            send(MotionEvent.ACTION_DOWN, 40)
            ShadowSystemClock.advanceBy(Duration.ofMillis(800))
            assertTrue(pixelsAt(40).any { it != 0 })
            send(MotionEvent.ACTION_MOVE, 180)
            assertTrue(pixelsAt(40).all { it == 0 })
            assertTrue(pixelsAt(180).any { it != 0 })
            send(end, 180)
            // A paw print would still be visible here after the tongue has retracted.
            ShadowSystemClock.advanceBy(Duration.ofMillis(240))
            assertTrue(pixelsAt(180).all { it == 0 })
        }
        send(MotionEvent.ACTION_DOWN, 40)
        ShadowSystemClock.advanceBy(Duration.ofMillis(180))
        assertTrue(pixelsAt(40).any { it != 0 })
        enabled.copy(selected = PetKind.DOG).save(context)
        assertTrue(pixelsAt(40).all { it == 0 })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun secondPointerDownAlsoMovesTheHeldPawWithoutAnInterveningMove() {
        enabled.save(context)
        val keyboard = binding.keyboardViewStub.inflate().apply { visibility = View.VISIBLE }
        attach()
        val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        pet.drawOnKeyboard(Canvas(bitmap))
        val down = SystemClock.uptimeMillis()
        val row = keyboard.top + keyboard.height * 3 / 8
        fun send(action: Int, vararg positions: Float) {
            val event = MotionEvent.obtain(
                down, SystemClock.uptimeMillis(), action, positions.size,
                Array(positions.size) { i -> MotionEvent.PointerProperties().apply { id = if (i == 0) 7 else 3 } },
                Array(positions.size) { i -> MotionEvent.PointerCoords().apply { x = positions[i]; y = row.toFloat() } },
                0, 0, 1f, 1f, 0, 0, 0, 0
            )
            try {
                assertTrue(host.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, 108f)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 175f, 263f)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        bitmap.eraseColor(0)
        pet.drawOnKeyboard(Canvas(bitmap))
        assertTrue(bitmap.getPixel(263, row) != 0)
        assertTrue(bitmap.getPixel(175, row) != 0)
        assertEquals(0, bitmap.getPixel(108, row))
        send(MotionEvent.ACTION_MOVE, 175f, 260f)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 175f, 260f)
        send(MotionEvent.ACTION_UP, 175f)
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
