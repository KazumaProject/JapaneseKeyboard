package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.graphics.Color
import android.graphics.Rect
import android.opengl.EGL14 as EGL
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES30 as GL
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/** Exercise the actual shaders without switching the device IME or changing preferences. */
@RunWith(AndroidJUnit4::class)
class SkinInkWaterDeviceTest {
    private val screen = Rect(10, 20, 250, 212)
    private val board = Rect(24, 92, 236, 196)
    private val pixels = ByteBuffer.allocateDirect(screen.width() * screen.height() * 4)

    @Test fun redInkRespectsThePanelFollowsFlicksAndClears() = withPbuffer {
        for (inside in listOf(true, false)) {
            val clip = if (inside) board else Rect(board.left, screen.top, board.right, board.top)
            val lifetime = if (inside) 1600L else 4200L
            val settings = SkinFlowSettings(KeyboardSkinId.INDIGO_INK,
                inside = inside, outside = !inside, inkColor = Color.RED)
            val water = SkinInkWater(settings, 1f)
            try {
                water.resize(screen.width(), screen.height())
                // Place the drop near both edges so a missing scissor leaks visible ink.
                val x = board.left + 4f
                val y = board.top + 4f
                water.add(x, y, true, 0, false, 1000L)
                water.add(x, y, false, 0, true, 1000L)
                assertTrue(water.draw(screen, board, 1016L, lifetime))
                assertFrame(clip)
                assertFalse(water.draw(screen, board, 1000L + lifetime, lifetime))
                assertFrame(Rect())

                if (!inside) continue
                var time = 5000L
                for (direction in listOf(-1, 1)) {
                    for (step in 0..3) {
                        time += 16L
                        water.add(board.centerX() + direction * step * 20f, board.exactCenterY(),
                            step == 0, 1, step == 3, time)
                        assertTrue(water.draw(screen, board, time, lifetime))
                    }
                    repeat(4) {
                        time += 16L
                        assertTrue(water.draw(screen, board, time, lifetime))
                    }
                    assertFrame(clip, direction)
                    time += lifetime
                    assertFalse(water.draw(screen, board, time, lifetime))
                    assertFrame(Rect())
                }
            } finally {
                water.release()
            }
        }
    }

    @Test fun inkFollowsANearRightAngleWithinOneFrame() = withPbuffer {
        val bounds = Rect(0, 0, screen.width(), screen.height())
        val water = SkinInkWater(SkinFlowSettings(KeyboardSkinId.INDIGO_INK, outside = false), 1f)
        try {
            water.resize(bounds.width(), bounds.height())
            water.add(10f, 40f, true, 0, false, 1000L)
            water.add(80f, 40f, false, 0, false, 1035L)
            water.add(103f, 40f, false, 0, false, 1045L)
            water.add(104f, 100f, false, 0, true, 1070L)
            assertTrue(water.draw(bounds, bounds, 1072L, 1600L))

            fun peakAlpha(x: Int, y: Int): Int {
                GL.glReadPixels(x - 3, bounds.height() - 1 - y - 3, 7, 7, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, pixels)
                assertEquals(GL.GL_NO_ERROR, GL.glGetError())
                return (0 until 49).maxOf { pixels[it * 4 + 3].toInt() and 255 }
            }
            val corner = peakAlpha(103, 40)
            val diagonal = peakAlpha(92, 70)
            assertTrue("Ink cut across the bend: corner=$corner, diagonal=$diagonal", corner > diagonal)
        } finally {
            water.release()
        }
    }

    private fun assertFrame(clip: Rect, direction: Int = 0) {
        GL.glReadPixels(0, 0, screen.width(), screen.height(), GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, pixels)
        assertEquals(GL.GL_NO_ERROR, GL.glGetError())
        var mass = 0L
        var moment = 0L
        var red = 0
        var green = 0
        var blue = 0
        var i = 0
        // GLES starts at the bottom row. The renderer receives screen coordinates.
        for (y in screen.bottom - 1 downTo screen.top) for (x in screen.left until screen.right) {
            red += pixels[i++].toInt() and 255
            green += pixels[i++].toInt() and 255
            blue += pixels[i++].toInt() and 255
            val a = pixels[i++].toInt() and 255
            if (a == 0) continue
            assertTrue("Ink outside clip", clip.contains(x, y))
            mass += a
            moment += (x - board.centerX()) * a
        }
        if (clip.isEmpty) return
        assertTrue("No pigment in $clip", mass > 0)
        assertTrue("Expected red ink", red > 2 * maxOf(green, blue))
        if (direction != 0) assertTrue("Flick direction $direction, moment $moment", direction * moment > 4 * mass)
    }

    private fun withPbuffer(test: () -> Unit) {
        val display = EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        assertTrue(EGL.eglInitialize(display, version, 0, version, 1))
        var context = EGL.EGL_NO_CONTEXT
        var surface = EGL.EGL_NO_SURFACE
        try {
            val configs = arrayOfNulls<EGLConfig>(1)
            val attrs = intArrayOf(
                EGL.EGL_SURFACE_TYPE, EGL.EGL_PBUFFER_BIT,
                EGL.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL.EGL_RED_SIZE, 8, EGL.EGL_GREEN_SIZE, 8, EGL.EGL_BLUE_SIZE, 8,
                EGL.EGL_ALPHA_SIZE, 8, EGL.EGL_NONE
            )
            assertTrue(EGL.eglChooseConfig(display, attrs, 0, configs, 0, 1, IntArray(1), 0))
            assumeTrue("Requires an RGBA GLES3 pbuffer", configs[0] != null)
            val config = requireNotNull(configs[0])
            context = EGL.eglCreateContext(display, config, EGL.EGL_NO_CONTEXT,
                intArrayOf(EGL.EGL_CONTEXT_CLIENT_VERSION, 3, EGL.EGL_NONE), 0)
            assertTrue(context != EGL.EGL_NO_CONTEXT)
            surface = EGL.eglCreatePbufferSurface(display, config,
                intArrayOf(EGL.EGL_WIDTH, screen.width(), EGL.EGL_HEIGHT, screen.height(), EGL.EGL_NONE), 0)
            assertTrue(surface != EGL.EGL_NO_SURFACE)
            assertTrue(EGL.eglMakeCurrent(display, surface, surface, context))
            test()
        } finally {
            EGL.eglMakeCurrent(display, EGL.EGL_NO_SURFACE, EGL.EGL_NO_SURFACE, EGL.EGL_NO_CONTEXT)
            if (surface != EGL.EGL_NO_SURFACE) EGL.eglDestroySurface(display, surface)
            if (context != EGL.EGL_NO_CONTEXT) EGL.eglDestroyContext(display, context)
            EGL.eglTerminate(display)
        }
    }
}
