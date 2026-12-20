package com.kazumaproject.core.ui.skin

import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.view.View
import com.kazumaproject.core.domain.skin.KeyboardSkinId

/** The skin owns presentation only. Input geometry and gesture decisions stay in the keyboard. */
interface KeyboardSkin {
    val id: KeyboardSkinId
    val palette: SkinPalette
    val hasActionKey: Boolean get() = false
    val drawsKeyboardBackdrop: Boolean get() = false
    fun keyboardDrawable(resources: Resources, floating: Boolean = false): Drawable
    fun keyDrawable(resources: Resources, qwerty: Boolean = false,
                    role: SkinKeyRole = SkinKeyRole.CHARACTER): Drawable
    fun popupDrawable(resources: Resources, direction: PopupDirection, selected: Boolean = false): Drawable =
        keyDrawable(resources)
    fun configurePopupText(view: android.widget.TextView, flick: Boolean) {}
    fun configurePreviewText(view: android.widget.TextView) {}
    fun keyPreview(resources: Resources, keyWidth: Int, keyHeight: Int, keyLeft: Int,
                   screenWidth: Int, lowerRow: Boolean): SkinKeyPreview? = null
    fun guideDrawable(resources: Resources, direction: PopupDirection, selected: Boolean): Drawable =
        popupDrawable(resources, PopupDirection.CENTER, selected)
    fun variationDrawable(resources: Resources): Drawable = popupDrawable(resources, PopupDirection.CENTER)
    /** Hold deferred QWERTY popups for this long after a key release. */
    val popupReleaseDelayMillis: Long get() = 0L
    /** Duration of the standard flick popup's exit animation after a selection commits. */
    val popupReleaseAnimationMillis: Long get() = 0L
    val longPressLabelColor: Int? get() = null
    val longPressLabelFadeMillis: Long get() = 0L
    val longPressLabelRestoreMillis: Long get() = 0L
    val longPressLabelInterpolator: android.animation.TimeInterpolator
        get() = android.view.animation.LinearInterpolator()
    val longPressLabelRestoreInterpolator: android.animation.TimeInterpolator
        get() = longPressLabelInterpolator
    fun showPopup(view: View) = Unit
    fun clearPopup(view: View) = Unit
}

/** Keeps a physical space/convert toggle visually consistent while its icon changes. */
data class SpaceConvertKeyStyle(val role: SkinKeyRole, val textColor: Int)

fun KeyboardSkin.spaceConvertKeyStyle(): SpaceConvertKeyStyle =
    if (id == KeyboardSkinId.CUPERTINO_CLASSIC) {
        SpaceConvertKeyStyle(SkinKeyRole.MODIFIER, palette.specialText)
    } else {
        SpaceConvertKeyStyle(SkinKeyRole.SPACE, palette.spaceText)
    }

/** Presentation bounds only; the anchor key remains the input target. */
data class SkinKeyPreview(val width: Int, val height: Int, val xOffset: Int, val yOffset: Int,
                          val background: Drawable)

data class SkinPalette(
    val background: Int,
    val key: Int,
    val text: Int,
    val pressed: Int,
    val selection: Int,
    val selectionText: Int,
    val specialKey: Int = key,
    val specialText: Int = text,
    val spaceKey: Int = key,
    val spaceText: Int = text,
    val actionKey: Int = specialKey,
    val actionText: Int = specialText,
    /** Opacity of the key surface only. Labels, candidates and popups remain opaque. */
    val keyAlpha: Int = 255,
)

/** Per-keyboard values shared with drawable callbacks before the press is dispatched. */
interface SkinKeyFeedback {
    val inside: Boolean
    val strength: Int
}

enum class SkinKeyRole { CHARACTER, MODIFIER, SPACE, ACTION }

/** Standard flick keys paint their own labels and do not always set View.isPressed. */
interface SkinFlickFeedback {
    fun setFlickDirection(direction: PopupDirection?)
}

enum class PopupDirection { CENTER, LEFT, TOP, RIGHT, BOTTOM, PREVIEW }

/** Null means delegate to the existing renderer, including custom colors and image themes. */
object KeyboardSkinRegistry {
    private val skins: Map<KeyboardSkinId, KeyboardSkin> = listOf(
        CupertinoSkin(KeyboardSkinId.CUPERTINO_LIGHT),
        CupertinoSkin(KeyboardSkinId.CUPERTINO_DARK),
        CupertinoClassicSkin(),
        FeverSkin(),
        NatureSkin(KeyboardSkinId.SUMIRE_BLOOM),
        NatureSkin(KeyboardSkinId.FIREFLY_NIGHT),
        NatureSkin(KeyboardSkinId.RAMUNE_GUMMY),
        NatureSkin(KeyboardSkinId.INDIGO_INK),
        NatureSkin(KeyboardSkinId.NIGHT_SAKURA),
        NatureSkin(KeyboardSkinId.JADE_INK),
        GestureSkin(KeyboardSkinId.ISSEN),
        GestureSkin(KeyboardSkinId.HIKIAME),
    ).associateBy { it.id }

    @Volatile private var customSkin = NatureSkin(KeyboardSkinId.INK_CUSTOM, InkPalette.fromPreset())

    fun setCustomInk(palette: InkPalette) {
        if (customSkin.customInk != palette) customSkin = NatureSkin(KeyboardSkinId.INK_CUSTOM, palette)
    }

    /** An unsaved preview must not recolor the running IME. */
    fun previewInk(palette: InkPalette): KeyboardSkin = NatureSkin(KeyboardSkinId.INK_CUSTOM, palette)

    @JvmStatic fun find(id: KeyboardSkinId): KeyboardSkin? =
        if (id == KeyboardSkinId.INK_CUSTOM) customSkin else skins[id]
}
