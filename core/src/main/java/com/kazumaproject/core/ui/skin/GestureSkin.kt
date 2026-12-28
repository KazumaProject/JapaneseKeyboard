package com.kazumaproject.core.ui.skin

import android.content.res.Resources
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import com.kazumaproject.core.domain.skin.KeyboardSkinId

/** Resolved key geometry for single-canvas keyboards (e.g. Fit adaptive layouts). */
data class GestureKeyHit(
    val bounds: RectF,
    val role: SkinKeyRole,
    val isDelete: Boolean,
    val flavor: Int,
)

/** Allows single-canvas keyboard views to participate in key-gesture themes. */
interface GestureKeySurface {
    fun findGestureKey(x: Float, y: Float): GestureKeyHit?
}

/** The gesture overlay follows actual caps, including keys with separate label layers. */
interface GestureKeyFace {
    val role: SkinKeyRole
    /** Strawberry, apricot, mint or strawberry milk. Shared with the pulled candy. */
    val flavor: Int
    fun bounce()

    companion object {
        fun find(drawable: Drawable?): GestureKeyFace? {
            if (drawable is GestureKeyFace) return drawable
            if (drawable is InsetDrawable) return find(drawable.drawable)
            if (drawable is LayerDrawable) {
                for (i in 0 until drawable.numberOfLayers) {
                    find(drawable.getDrawable(i))?.let { return it }
                }
            }
            return null
        }
    }
}

internal class GestureSkin(override val id: KeyboardSkinId) : KeyboardSkin {
    override val hasActionKey = true
    override val drawsKeyboardBackdrop = true
    override val palette = when (id) {
        KeyboardSkinId.ISSEN -> SkinPalette(
            background = 0xff0d1120.toInt(), key = 0xff202a41.toInt(), text = 0xfff2f6ff.toInt(),
            pressed = 0xff472738.toInt(), selection = 0xffc32238.toInt(), selectionText = Color.WHITE,
            specialKey = 0xff1e263a.toInt(), specialText = 0xffd5e3f6.toInt(),
            actionKey = 0xffed4c40.toInt(), actionText = Color.WHITE,
        )
        KeyboardSkinId.HIKIAME -> SkinPalette(
            background = 0xffffb3a1.toInt(), key = 0xfffff7e7.toInt(), text = 0xff662536.toInt(),
            pressed = 0xffffdcc4.toInt(), selection = 0xffbb2a50.toInt(), selectionText = Color.WHITE,
            specialKey = 0xffffb2a4.toInt(), specialText = 0xff67263b.toInt(),
            actionKey = 0xffec2d59.toInt(), actionText = Color.WHITE,
        )
        else -> error("Unsupported gesture skin: $id")
    }.let { it.copy(spaceKey = it.specialKey, spaceText = it.specialText) }

    override fun keyboardDrawable(resources: Resources, floating: Boolean): Drawable {
        val colors = if (id == KeyboardSkinId.HIKIAME) {
            intArrayOf(0xffffdfcc.toInt(), palette.background, 0xfffb9e95.toInt())
        } else {
            intArrayOf(0xff131b2d.toInt(), palette.background, 0xff141b2f.toInt())
        }
        val r = resources.displayMetrics.density * 16f
        val bottom = if (floating) r else 0f
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadii = floatArrayOf(r, r, r, r, bottom, bottom, bottom, bottom)
        }
    }

    override fun keyDrawable(resources: Resources, qwerty: Boolean, role: SkinKeyRole): Drawable =
        GestureKeyDrawable(this, resources.displayMetrics.density, qwerty, role)
}
