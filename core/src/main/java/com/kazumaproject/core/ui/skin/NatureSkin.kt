package com.kazumaproject.core.ui.skin

import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.Drawable
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.domain.skin.KeyboardSkinId.FIREFLY_NIGHT
import com.kazumaproject.core.domain.skin.KeyboardSkinId.RAMUNE_GUMMY
import com.kazumaproject.core.domain.skin.KeyboardSkinId.SUMIRE_BLOOM

internal class NatureSkin(
    override val id: KeyboardSkinId,
    val customInk: InkPalette? = null,
) : KeyboardSkin {
    override val palette = customInk?.toSkinPalette() ?: when (id) {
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
        KeyboardSkinId.INDIGO_INK -> SkinPalette(
            background = 0xfff6f3eb.toInt(), key = 0xffe0f2f3.toInt(),
            text = 0xff0c3855.toInt(), pressed = 0xff97cfd4.toInt(),
            selection = 0xff144f76.toInt(), selectionText = 0xfffffef8.toInt(),
            specialKey = 0xffdbe5e5.toInt(), specialText = 0xff0a253f.toInt(),
        )
        KeyboardSkinId.NIGHT_SAKURA -> SkinPalette(
            background = 0xff121829.toInt(), key = 0xff44283f.toInt(),
            text = 0xfffff1f2.toInt(), pressed = 0xff763c61.toInt(),
            selection = 0xffffb3c4.toInt(), selectionText = 0xff481a31.toInt(),
            specialKey = 0xff37293e.toInt(), specialText = 0xffffe4ee.toInt(),
        )
        KeyboardSkinId.JADE_INK -> SkinPalette(
            background = 0xffeff6eb.toInt(), key = 0xffd4f9e7.toInt(),
            text = 0xff004838.toInt(), pressed = 0xff9bddbc.toInt(),
            selection = 0xff006651.toInt(), selectionText = 0xffffffee.toInt(),
            specialKey = 0xffcde8df.toInt(), specialText = 0xff01392f.toInt(),
        )
        else -> error("Unsupported nature skin: $id")
    }.let { it.copy(spaceKey = it.specialKey, spaceText = it.specialText,
        actionKey = it.selection, actionText = it.selectionText) }

    override val hasActionKey = true
    override val drawsKeyboardBackdrop = true

    override fun keyboardDrawable(resources: Resources, floating: Boolean): Drawable =
        NatureBackdrop(this, resources.displayMetrics.density, floating)

    override fun keyDrawable(resources: Resources, qwerty: Boolean, role: SkinKeyRole): Drawable =
        NatureKeyDrawable(this, resources.displayMetrics.density, qwerty, role)
}
