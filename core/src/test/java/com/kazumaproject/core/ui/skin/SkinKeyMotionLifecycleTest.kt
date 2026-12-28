package com.kazumaproject.core.ui.skin

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkinKeyMotionLifecycleTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()

    @After
    fun tearDown() = controller.close()

    private inline fun withSystemAnimatorsDisabled(block: () -> Unit) {
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
        setter.isAccessible = true
        val previous = ValueAnimator.getDurationScale()
        setter.invoke(null, 0f)
        try {
            assertFalse(ValueAnimator.areAnimatorsEnabled())
            block()
        } finally {
            setter.invoke(null, previous)
        }
    }

    private fun render(view: View): Bitmap =
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
            view.draw(Canvas(it))
        }

    private fun attachKey(skinId: KeyboardSkinId): Pair<TrackingKeyView, Drawable> {
        ShadowChoreographer.setPaused(false)
        val skin = requireNotNull(KeyboardSkinRegistry.find(skinId))
        val drawable = skin.keyDrawable(activity.resources)
        val key = TrackingKeyView(activity).apply {
            background = drawable
        }
        activity.setContentView(FrameLayout(activity).apply {
            addView(key, FrameLayout.LayoutParams(96, 72))
        })
        shadowOf(Looper.getMainLooper()).idle()
        ShadowChoreographer.setPaused(true)
        return key to drawable
    }

    @Test
    fun gummyInkAndCandyKeyMotionsAnimateWithSystemAnimatorsDisabled() = withSystemAnimatorsDisabled {
        for (skinId in listOf(KeyboardSkinId.RAMUNE_GUMMY, KeyboardSkinId.NIGHT_SAKURA, KeyboardSkinId.HIKIAME)) {
            val (key, drawable) = attachKey(skinId)
            val idle = render(key)
            key.isPressed = true
            drawable.setHotspot(48f, 36f)
            drawable.setHotspot(16f, 36f)
            ShadowSystemClock.advanceBy(Duration.ofMillis(32))
            val pressed = render(key)
            assertFalse("$skinId should visibly react on press with animators disabled", idle.sameAs(pressed))

            key.isPressed = false
            ShadowSystemClock.advanceBy(Duration.ofMillis(90))
            val rebounding = render(key)
            assertFalse("$skinId should animate rebound with animators disabled", idle.sameAs(rebounding))
            assertTrue("$skinId should schedule follow-up frames while rebounding", key.scheduledRunnables.isNotEmpty())

            ShadowSystemClock.advanceBy(Duration.ofMillis(700))
            val settled = render(key)
            assertTrue("$skinId should settle back to idle", idle.sameAs(settled))
            assertEquals("$skinId must unschedule frame callbacks once settled", 0, key.scheduledRunnables.size)

            idle.recycle()
            pressed.recycle()
            rebounding.recycle()
            settled.recycle()
        }
    }

    @Test
    fun hidingOrDetachingKeyCancelsScheduledSpringAndCandyFrames() = withSystemAnimatorsDisabled {
        for (skinId in listOf(KeyboardSkinId.RAMUNE_GUMMY, KeyboardSkinId.NIGHT_SAKURA, KeyboardSkinId.HIKIAME)) {
            val (key, drawable) = attachKey(skinId)
            val idle = render(key)

            key.isPressed = true
            key.isPressed = false
            ShadowSystemClock.advanceBy(Duration.ofMillis(48))
            render(key).recycle()
            assertTrue("$skinId should have an active scheduled frame mid-rebound", key.scheduledRunnables.isNotEmpty())

            drawable.setVisible(false, false)
            assertEquals("$skinId must cancel scheduled callbacks when hidden", 0, key.scheduledRunnables.size)
            drawable.setVisible(true, false)
            val afterHide = render(key)
            assertTrue("$skinId should be at rest after hide", idle.sameAs(afterHide))
            afterHide.recycle()

            // Verify detach also terminates active frame rescheduling.
            key.isPressed = true
            key.isPressed = false
            ShadowSystemClock.advanceBy(Duration.ofMillis(48))
            render(key).recycle()
            assertTrue(key.scheduledRunnables.isNotEmpty())

            ShadowChoreographer.setPaused(false)
            activity.setContentView(View(activity))
            shadowOf(Looper.getMainLooper()).idle()
            ShadowChoreographer.setPaused(true)
            ShadowSystemClock.advanceBy(Duration.ofMillis(48))
            val afterDetach = render(key)
            assertEquals("$skinId must stop rescheduling after detach", 0, key.scheduledRunnables.size)
            afterDetach.recycle()
            idle.recycle()
        }
    }

    private class TrackingKeyView(context: android.content.Context) : View(context) {
        val scheduledRunnables = mutableSetOf<Runnable>()

        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
            scheduledRunnables.add(what)
            super.scheduleDrawable(who, what, `when`)
        }

        override fun unscheduleDrawable(who: Drawable, what: Runnable) {
            scheduledRunnables.remove(what)
            super.unscheduleDrawable(who, what)
        }

        override fun unscheduleDrawable(who: Drawable?) {
            scheduledRunnables.clear()
            super.unscheduleDrawable(who)
        }
    }
}
