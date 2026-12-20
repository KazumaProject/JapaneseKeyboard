package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyGestureRendererTest {
    private val board = RectF(0f, 0f, 400f, 216f)
    private val blank = Bitmap.createBitmap(400, 216, Bitmap.Config.ARGB_8888)

    private fun stroke(kind: KeyGestureKind, x: Float, time: Long, duration: Long = 126L): KeyGesture {
        val key = RectF(x - 34f, 74f, x + 34f, 124f)
        return KeyGesture(key, kind, 2, x, 99f, time - duration).apply {
            move(x + 58f, 99f, time, 1f, true)
        }
    }

    private fun KeyGestureRenderer.frame(t: Long, vararg hits: KeyGesture): Bitmap =
        Bitmap.createBitmap(400, 216, Bitmap.Config.ARGB_8888).also {
            draw(Canvas(it), board, t, emptyList(), hits.toList())
        }

    @Test fun speedAndStrengthChangeTheReleaseWithoutChangingTheKey() {
        val fast = stroke(KeyGestureKind.INPUT, 170f, 500, 48)
        val slow = stroke(KeyGestureKind.INPUT, 170f, 500, 460)
        for (renderer in listOf(::IssenRenderer, ::HikiameRenderer)) {
            val normal = renderer(1f, 1)
            val image = normal.frame(596, fast)
            assertFalse(blank.sameAs(image))
            assertFalse(image.sameAs(normal.frame(596, slow)))
            assertFalse(renderer(1f, 0).frame(596, fast).sameAs(renderer(1f, 2).frame(596, fast)))
            assertTrue(fast.key == slow.key && fast.dx == slow.dx)
        }
    }

    @Test fun deleteAndCommitHaveDistinctTransientFrames() {
        val input = stroke(KeyGestureKind.INPUT, 130f, 200)
        val delete = stroke(KeyGestureKind.DELETE, 354f, 550)
        val commit = stroke(KeyGestureKind.COMMIT, 354f, 550)
        for (renderer in listOf(IssenRenderer(1f, 1), HikiameRenderer(1f, 1))) {
            val erased = renderer.frame(671, input, delete)
            val finished = renderer.frame(905, input, commit)
            assertFalse(blank.sameAs(erased))
            assertFalse(blank.sameAs(finished))
            assertFalse(erased.sameAs(finished))
            assertTrue(blank.sameAs(renderer.frame(1801, input, commit)))
        }
    }
}
