package com.kazumaproject.core.ui

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable

/** Composites a key's face, highlight and shadow before applying the key opacity. */
class KeyFaceDrawable(face: Drawable) : InsetDrawable(face, 0) {
    private var faceAlpha = 255

    override fun setAlpha(alpha: Int) {
        if (faceAlpha == alpha) return
        faceAlpha = alpha
        invalidateSelf()
    }

    override fun getAlpha() = faceAlpha

    @Deprecated("Deprecated in Android")
    override fun getOpacity() = if (faceAlpha == 255) super.getOpacity() else PixelFormat.TRANSLUCENT

    override fun getOutline(outline: Outline) {
        super.getOutline(outline)
        outline.alpha *= faceAlpha / 255f
    }

    override fun draw(canvas: Canvas) {
        when (faceAlpha) {
            0 -> return
            255 -> super.draw(canvas)
            else -> {
                val b = bounds
                val layer = canvas.saveLayerAlpha(b.left.toFloat(), b.top.toFloat(),
                    b.right.toFloat(), b.bottom.toFloat(), faceAlpha)
                super.draw(canvas)
                canvas.restoreToCount(layer)
            }
        }
    }

    // Keyboards clone a shared selector for each key. Retain group compositing in the clone.
    override fun getConstantState(): ConstantState? {
        val child = drawable?.constantState ?: return null
        return object : ConstantState() {
            override fun getChangingConfigurations() = child.changingConfigurations
            override fun newDrawable() = KeyFaceDrawable(child.newDrawable())
            override fun newDrawable(res: Resources?) = KeyFaceDrawable(child.newDrawable(res))
        }
    }
}
