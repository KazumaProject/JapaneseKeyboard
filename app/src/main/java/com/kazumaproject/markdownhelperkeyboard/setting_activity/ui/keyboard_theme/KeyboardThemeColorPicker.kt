package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import com.afollestad.materialdialogs.MaterialDialog
import com.afollestad.materialdialogs.color.colorChooser
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.markdownhelperkeyboard.R

/** Shared by the theme and candidate appearance editors. */
@SuppressLint("CheckResult")
internal fun showKeyboardThemeColorPicker(
    context: Context,
    initialColor: Int,
    onReset: (() -> Unit)? = null,
    allowTransparent: Boolean = true,
    onColorSelected: (Int) -> Unit,
): MaterialDialog {
    val palette = intArrayOf(
        if (allowTransparent) Color.TRANSPARENT else 0xffdd305f.toInt(),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.blue),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.char_in_edit_color),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.orange),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.violet),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.violet_light),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.violet_dark),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.mint),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.mint_light),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.mint_dark),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.sky),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.sky_light),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.sky_dark),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.orange2),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.orange_light),
        ContextCompat.getColor(context, com.kazumaproject.core.R.color.orange_dark),
        Color.WHITE, Color.BLACK, Color.DKGRAY, Color.LTGRAY,
        "#1C1C1E".toColorInt(), "#1E2022".toColorInt(),
    )
    return MaterialDialog(context).show {
        title(text = context.getString(R.string.keyboard_theme_dialog_title_2))
        colorChooser(colors = palette, initialSelection = initialColor, allowCustomArgb = true) { _, color -> onColorSelected(color) }
        positiveButton(android.R.string.ok)
        negativeButton(android.R.string.cancel)
        if (onReset != null) {
            neutralButton(R.string.reset_to_default) { onReset() }
        }
    }
}

internal val KeyboardSkinId.defaultInkColor: Int?
    get() = when (this) {
        KeyboardSkinId.INDIGO_INK -> 0xff0a3062.toInt()
        KeyboardSkinId.NIGHT_SAKURA -> 0xfff17796.toInt()
        KeyboardSkinId.JADE_INK -> 0xff068273.toInt()
        else -> null
    }

internal fun inkColorSwatch(context: Context, color: Int): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        val side = (24 * context.resources.displayMetrics.density).toInt()
        setSize(side, side)
        setColor(color)
        setStroke(2, 0x80909090.toInt())
    }

internal fun inkColorLabel(context: Context, color: Int?): String =
    if (color == null) context.getString(R.string.keyboard_skin_default)
    else "#%06X".format(color and 0xffffff)

internal fun chooseInkColor(context: Context, color: Int, onSelect: (Int?) -> Unit) {
    showKeyboardThemeColorPicker(context, color, onReset = { onSelect(null) },
        allowTransparent = false) { onSelect(it) }
}
