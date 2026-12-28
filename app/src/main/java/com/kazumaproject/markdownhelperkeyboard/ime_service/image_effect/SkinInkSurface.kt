package com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect

import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Choreographer
import android.view.TextureView
import timber.log.Timber

/** One translucent layer per input burst. Each EGL context lives on its own looper. */
internal class SkinInkSurface(
    context: Context,
    private val settings: SkinFlowSettings,
    private val lifetimeMs: Long,
    private val onEmpty: () -> Unit,
    private val onFailure: () -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private val main = Handler(Looper.getMainLooper())
    private val density = resources.displayMetrics.density
    private val pending = ArrayDeque<Sample>()
    private var session: Session? = null
    private var revision = 0L

    init {
        isOpaque = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        surfaceTextureListener = this
    }

    private class Sample(
        val x: Float, val y: Float, val board: Rect, val start: Boolean, val id: Int,
        val end: Boolean, val time: Long, val revision: Long,
    )

    fun add(x: Float, y: Float, board: Rect, start: Boolean, id: Int, end: Boolean, now: Long) {
        val sample = Sample(x, y, Rect(board), start, id, end, now, ++revision)
        val current = session
        if (current != null) {
            current.input(sample)
        } else {
            // DOWN and even UP can arrive before the popup's first layout.
            if (pending.size == 64) {
                val move = pending.indexOfFirst { !it.start && !it.end }
                pending.removeAt(move.coerceAtLeast(0))
            }
            pending.addLast(sample)
        }
    }

    private fun screen(width: Int, height: Int): Rect {
        val origin = IntArray(2)
        getLocationOnScreen(origin)
        return Rect(origin[0], origin[1], origin[0] + width, origin[1] + height)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        session?.close()
        val current = Session()
        session = current
        current.attach(surface, screen(width, height))
        while (pending.isNotEmpty()) current.input(pending.removeFirst())
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        session?.resize(screen(width, height))
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        closeSession()
        return true
    }

    override fun onDetachedFromWindow() {
        closeSession()
        super.onDetachedFromWindow()
    }

    private fun closeSession() {
        session?.close()
        session = null
        pending.clear()
        main.removeCallbacksAndMessages(null)
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private inner class Session : Choreographer.FrameCallback {
        private val thread = HandlerThread("SkinInkWater", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        private val worker = Handler(thread.looper)
        @Volatile private var closed = false

        // Everything below is owned by the worker.
        private var egl: FluidInkRenderer.EglEnvironment? = null
        private var water: SkinInkWater? = null
        private var scheduled = false
        private var failed = false
        private lateinit var bounds: Rect
        private var last: Sample? = null

        private inline fun guarded(action: () -> Unit) {
            if (closed || failed) return
            runCatching(action).onFailure {
                if (closed) return
                failed = true
                Timber.w(it, "Falling back to canvas ink")
                main.post { if (session === this) onFailure() }
            }
        }

        fun attach(surface: SurfaceTexture, screen: Rect) {
            worker.post {
                guarded {
                    egl = FluidInkRenderer.EglEnvironment(surface)
                    water = SkinInkWater(settings, density)
                    bounds = screen
                    water!!.resize(screen.width(), screen.height())
                }
            }
        }

        fun resize(screen: Rect) {
            worker.post {
                guarded {
                    bounds = screen
                    water!!.resize(screen.width(), screen.height())
                }
            }
        }

        fun input(sample: Sample) {
            worker.post {
                guarded {
                    last = sample
                    water!!.add(sample.x, sample.y, sample.start, sample.id, sample.end, sample.time)
                    if (!scheduled) schedule(0L)
                }
            }
        }

        private fun schedule(delay: Long) {
            Choreographer.getInstance().postFrameCallbackDelayed(this, delay)
            scheduled = true
        }

        override fun doFrame(frameTimeNanos: Long) {
            scheduled = false
            guarded {
                val touch = last ?: return
                val now = SystemClock.uptimeMillis()
                val active = water!!.draw(bounds, touch.board, now, lifetimeMs)
                egl!!.swapBuffers()
                if (active) {
                    schedule(if (now - touch.time > 1000L) 16L else 0L)
                } else {
                    main.post { if (session === this && revision == touch.revision) onEmpty() }
                }
            }
        }

        fun close() {
            closed = true
            worker.post {
                if (scheduled) Choreographer.getInstance().removeFrameCallback(this)
                runCatching { water?.release() }
                runCatching { egl?.release() }
                thread.quitSafely()
            }
        }
    }
}
