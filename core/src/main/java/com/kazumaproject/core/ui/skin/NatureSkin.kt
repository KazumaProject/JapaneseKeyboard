package com.kazumaproject.core.ui.skin

import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.TextView
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.domain.skin.KeyboardSkinId.FIREFLY_NIGHT
import com.kazumaproject.core.domain.skin.KeyboardSkinId.RAMUNE_GUMMY
import com.kazumaproject.core.domain.skin.KeyboardSkinId.SUMIRE_BLOOM
import kotlin.math.roundToInt

internal class NatureSkin(override val id: KeyboardSkinId) : KeyboardSkin {
    override val palette = when (id) {
        SUMIRE_BLOOM -> SkinPalette(
            background = 0xffede4fc.toInt(), key = 0xfffcf7ff.toInt(), text = 0xff372451.toInt(),
            pressed = 0xffd5b6fa.toInt(), selection = 0xff6940b0.toInt(), selectionText = Color.WHITE,
            specialKey = 0xffe4d4fb.toInt(), specialText = 0xff54377b.toInt(),
        )
        FIREFLY_NIGHT -> SkinPalette(
            background = 0xff0d263c.toInt(), key = 0xff122f46.toInt(), text = 0xffedfbff.toInt(),
            pressed = 0xff285660.toInt(), selection = 0xffabf7ce.toInt(), selectionText = 0xff082936.toInt(),
            specialKey = 0xff1b394c.toInt(), specialText = 0xffb8e9ee.toInt(),
        )
        RAMUNE_GUMMY -> SkinPalette(
            background = 0xffc3f4fc.toInt(), key = 0xffc1f2ff.toInt(), text = 0xff06425a.toInt(),
            pressed = 0xff7ddbef.toInt(), selection = 0xffd21b54.toInt(), selectionText = Color.WHITE,
            specialKey = 0xff84d7f4.toInt(), specialText = 0xff0d4769.toInt(),
        )
        else -> error("Unsupported nature skin: $id")
    }.let { it.copy(spaceKey = it.specialKey, spaceText = it.specialText,
        actionKey = it.selection, actionText = it.selectionText) }

    override val hasActionKey = true
    override val drawsKeyboardBackdrop = true
    override val prefersFlickGuide = true
    override val popupReleaseAnimationMillis = 65L

    override fun keyboardDrawable(resources: Resources, floating: Boolean): Drawable =
        NatureBackdrop(id, resources.displayMetrics.density, floating)

    override fun keyDrawable(resources: Resources, qwerty: Boolean, role: SkinKeyRole): Drawable =
        NatureKeyDrawable(this, resources.displayMetrics.density, qwerty, role)

    override fun popupDrawable(resources: Resources, direction: PopupDirection, selected: Boolean): Drawable =
        NaturePopupDrawable(id, palette, resources.displayMetrics.density, direction, selected, guide = false)

    override fun guideDrawable(resources: Resources, direction: PopupDirection, selected: Boolean): Drawable =
        NaturePopupDrawable(id, palette, resources.displayMetrics.density, direction, selected, guide = true)

    override fun configurePopupText(view: TextView, flick: Boolean) {
        view.gravity = Gravity.CENTER
        view.includeFontPadding = false
        view.textSize = if (flick) 26f else 22f
    }

    override fun configurePreviewText(view: TextView) = configurePopupText(view, true)

    override fun keyPreview(
        resources: Resources, keyWidth: Int, keyHeight: Int, keyLeft: Int, screenWidth: Int, lowerRow: Boolean,
    ): SkinKeyPreview {
        val size = maxOf(keyWidth, (52 * resources.displayMetrics.density).roundToInt())
            .coerceAtMost(screenWidth)
        val left = (keyLeft + (keyWidth - size) / 2).coerceIn(0, screenWidth - size)
        return SkinKeyPreview(size, size, left - keyLeft, -keyHeight - size,
            popupDrawable(resources, PopupDirection.PREVIEW))
    }

    override fun showPopup(view: View) = NaturePopupMotion.show(view, id)
    override fun clearPopup(view: View) = NaturePopupMotion.clear(view)
}
