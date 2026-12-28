package com.kazumaproject.core.ui.delete_scrubber

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeleteScrubberOverlayControllerLeakTest {

    private fun createRowHost(attachToWindow: Boolean = false): Triple<FrameLayout, View, List<View>> {
        val context: Context = if (attachToWindow) {
            Robolectric.buildActivity(Activity::class.java).setup().get()
        } else {
            ApplicationProvider.getApplicationContext<Context>()
        }
        val host = FrameLayout(context)
        if (context is Activity) {
            context.setContentView(host)
        }
        host.layout(0, 0, 1000, 200)
        val siblings = mutableListOf<View>()
        for (i in 0 until 4) {
            val sibling = View(context).apply {
                alpha = 0.85f
                layout(i * 200, 100, (i + 1) * 200, 200)
            }
            host.addView(sibling)
            siblings.add(sibling)
        }
        val deleteKey = View(context).apply {
            layout(800, 100, 1000, 200)
        }
        host.addView(deleteKey)
        return Triple(host, deleteKey, siblings)
    }

    @Test
    fun cancelStopsAnimatorsAutoScrollAndRestoresSiblingAlphas() {
        val (host, deleteKey, siblings) = createRowHost(attachToWindow = true)
        val context = host.context
        val controller = DeleteScrubberOverlayController(context)
        var cancelled = false
        controller.listener = object : DeleteScrubberListener {
            override fun onDeleteScrubberStart() = DeleteScrubberStartInfo(maxDeletableCount = 80, unitStepPx = 20f)
            override fun onDeleteScrubberUpdate(deleteCount: Int) = Unit
            override fun onDeleteScrubberCommit(deleteCount: Int) = Unit
            override fun onDeleteScrubberCancel() { cancelled = true }
        }

        val colors = DeleteScrubberThemeColors.resolveDefault(context, isDark = false)
        assertTrue(controller.start(host, deleteKey, siblings, initialPointerX = 900f, colors = colors))
        assertTrue(controller.isActive)
        assertEquals(4, controller.trackedSiblingCountForTest())

        // Drag into left edge to schedule auto-scroll
        controller.onPointerMove(10f)
        assertTrue(controller.hasPendingAutoScrollForTest())

        controller.cancel(notifyListener = true)
        assertTrue(cancelled)
        assertFalse(controller.isActive)
        assertFalse(controller.isRendering)
        assertFalse(controller.hasPendingAutoScrollForTest())
        assertFalse(controller.hasActiveAnimatorForTest())
        assertFalse(controller.hasHostRefForTest())
        assertEquals(0, controller.trackedSiblingCountForTest())
        siblings.forEach { assertEquals(0.85f, it.alpha, 0.001f) }
    }

    @Test
    fun autoScrollPullbackDecreasesSmoothlyWithoutDiscontinuousJump() {
        val (host, deleteKey, siblings) = createRowHost(attachToWindow = true)
        val context = host.context
        val controller = DeleteScrubberOverlayController(context)
        val updates = mutableListOf<Int>()
        controller.listener = object : DeleteScrubberListener {
            override fun onDeleteScrubberStart() = DeleteScrubberStartInfo(maxDeletableCount = 120, unitStepPx = 20f)
            override fun onDeleteScrubberUpdate(deleteCount: Int) { updates.add(deleteCount) }
            override fun onDeleteScrubberCommit(deleteCount: Int) = Unit
            override fun onDeleteScrubberCancel() = Unit
        }

        val colors = DeleteScrubberThemeColors.resolveDefault(context, isDark = false)
        // Start from left side of Delete key (820f) so anchor clamps gently and wiggle doesn't jump.
        assertTrue(controller.start(host, deleteKey, siblings, initialPointerX = 820f, colors = colors))
        controller.onPointerMove(815f)
        assertEquals(0, controller.deleteCount)

        // Move into left edge and advance auto-scroll ticks.
        controller.onPointerMove(5f)
        repeat(5) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DeleteScrubberMath.AUTO_SCROLL_INTERVAL_MS))
        }
        val peak = controller.deleteCount
        assertTrue("Expected auto-scroll to advance beyond base count, got $peak", peak > 42)

        // Pull back slightly outside edge — count must not collapse dramatically in one step.
        controller.onPointerMove(200f)
        val afterEdgeExit = controller.deleteCount
        assertTrue("Pullback dropped too sharply: peak=$peak after=$afterEdgeExit", afterEdgeExit > peak / 2)

        // Pull back to anchor — must reach 0 cleanly.
        controller.onPointerMove(820f)
        assertEquals(0, controller.deleteCount)
        controller.cancel()
    }

    @Test
    fun detachedSiblingsAreNotRetainedAfterRelease() {
        val (host, deleteKey, _) = createRowHost(attachToWindow = false)
        val context = host.context
        val controller = DeleteScrubberOverlayController(context)
        controller.listener = object : DeleteScrubberListener {
            override fun onDeleteScrubberStart() = DeleteScrubberStartInfo(maxDeletableCount = 10, unitStepPx = 20f)
            override fun onDeleteScrubberUpdate(deleteCount: Int) = Unit
            override fun onDeleteScrubberCommit(deleteCount: Int) = Unit
            override fun onDeleteScrubberCancel() = Unit
        }

        var ephemeralSibling: View? = View(context).apply { layout(0, 100, 150, 200) }
        val siblingRef = WeakReference(ephemeralSibling)
        host.addView(ephemeralSibling)

        val colors = DeleteScrubberThemeColors.resolveDefault(context, isDark = false)
        assertTrue(controller.start(host, deleteKey, listOf(ephemeralSibling!!), initialPointerX = 900f, colors = colors))
        controller.release()

        host.removeView(ephemeralSibling)
        ephemeralSibling = null

        assertEquals(0, controller.trackedSiblingCountForTest())
        assertFalse(controller.hasHostRefForTest())
        repeat(5) {
            System.gc()
            System.runFinalization()
        }
        assertEquals(null, siblingRef.get())
    }

    @Test
    fun offscreenAndHiddenAncestorSiblingsDoNotInflateTrackBoundsOrStepPx() {
        val (host, deleteKey, siblings) = createRowHost(attachToWindow = true)
        val context = host.context

        // Simulate a sentinel/off-screen sibling (like a key laid out at -523966px) and one inside a GONE parent.
        val offscreenSibling = View(context).apply {
            layout(-523966, 100, -523766, 200)
        }
        host.addView(offscreenSibling)
        val hiddenContainer = FrameLayout(context).apply {
            visibility = View.GONE
            layout(0, 100, 200, 200)
        }
        val childInsideHidden = View(context).apply {
            visibility = View.VISIBLE
            layout(-1000, 0, -800, 100)
        }
        hiddenContainer.addView(childInsideHidden)
        host.addView(hiddenContainer)

        val updates = mutableListOf<Int>()
        val controller = DeleteScrubberOverlayController(context)
        controller.listener = object : DeleteScrubberListener {
            override fun onDeleteScrubberStart() = DeleteScrubberStartInfo(maxDeletableCount = 6)
            override fun onDeleteScrubberUpdate(deleteCount: Int) { updates.add(deleteCount) }
            override fun onDeleteScrubberCommit(deleteCount: Int) = Unit
            override fun onDeleteScrubberCancel() = Unit
        }

        val colors = DeleteScrubberThemeColors.resolveDefault(context, isDark = false)
        assertTrue(
            controller.start(
                host = host,
                deleteKeyView = deleteKey,
                siblingCandidates = siblings + offscreenSibling + childInsideHidden,
                initialPointerX = 900f,
                colors = colors,
            ),
        )
        assertEquals(4, controller.trackedSiblingCountForTest())
        controller.onPointerMove(700f)
        assertTrue("Expected dragging left 200px to advance deleteCount > 0, got ${controller.deleteCount}", controller.deleteCount > 0)
        controller.onPointerMove(400f)
        assertEquals(6, controller.deleteCount)
        controller.onPointerMove(900f)
        assertEquals(0, controller.deleteCount)
        assertTrue(updates.isNotEmpty())
        controller.cancel()
    }
}
