package com.kazumaproject.custom_keyboard.view

import android.graphics.Canvas
import android.graphics.Matrix
import android.view.View
import com.kazumaproject.custom_keyboard.data.KeyboardLayout

/** Optional key geometry. Sumire still owns each key's content and gesture controller. */
interface FlickKeySurface {
    val showFlickGuide: Boolean
    fun layout(view: FlickKeyboardView, layout: KeyboardLayout)
    fun draw(view: FlickKeyboardView, canvas: Canvas)
    fun hitTest(view: FlickKeyboardView, x: Float, y: Float): View?
    fun gestureTransform(index: Int, displayX: Float, displayY: Float): Matrix?
    fun release()
}
