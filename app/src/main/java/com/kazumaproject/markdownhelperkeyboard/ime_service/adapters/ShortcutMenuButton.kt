package com.kazumaproject.markdownhelperkeyboard.ime_service.adapters

import android.content.res.ColorStateList
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.core.domain.extensions.getThemeColorOrFallback
import com.kazumaproject.markdownhelperkeyboard.R

/** Keep the whole cell tappable while the smaller circle follows its pressed state. */
internal fun ImageView.bindShortcutMenuButton(
    cell: View,
    iconColor: Int?,
    iconSize: Int = context.dpToPx(24),
    rowHeight: Int = context.dpToPx(58),
) {
    val ink = iconColor ?: context.getColor(com.kazumaproject.core.R.color.keyboard_icon_color)
    val accent = iconColor ?: context.getThemeColorOrFallback(androidx.appcompat.R.attr.colorPrimary, ink)
    val diameter = minOf(rowHeight - context.dpToPx(4), iconSize + context.dpToPx(12)).coerceAtLeast(1)
    layoutParams = layoutParams.apply {
        width = diameter
        height = diameter
    }
    val inset = ((diameter - iconSize) / 2).coerceAtLeast(0)
    setPadding(inset, inset, inset, inset)
    setImageResource(R.drawable.shortcut_grid_24)
    setColorFilter(ink, PorterDuff.Mode.SRC_IN)
    isDuplicateParentStateEnabled = true
    background = RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 68)),
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ColorUtils.setAlphaComponent(accent, 36))
        },
        null,
    )
    cell.contentDescription = context.getString(R.string.shortcut_menu_open)
    contentDescription = cell.contentDescription
}
