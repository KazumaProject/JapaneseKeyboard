package com.kazumaproject.tenkey.extensions

import com.kazumaproject.core.ui.skin.SkinPopupPlacement
import com.kazumaproject.core.ui.skin.PopupDirection
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.PopupWindow
import androidx.core.graphics.drawable.toDrawable
import com.kazumaproject.core.ui.key_window.ArrowDirection
import com.kazumaproject.core.ui.key_window.KeyWindowLayout
import com.kazumaproject.tenkey.R

private fun Int.scaledPopupSize(sizeScalePercent: Int): Int {
    val scale = sizeScalePercent.coerceIn(50, 200) / 100f
    return (this * scale).toInt().coerceAtLeast(1)
}

private fun calculateCenteredXOffset(popupWidth: Int, anchorWidth: Int): Int {
    return -((popupWidth - anchorWidth) / 2)
}

// 上フリックの y-offset は popup の拡大後 height に依存させない。
// sizeScalePercent によって popup サイズだけが変わり、表示基準位置は anchorView 基準で維持する。
private fun calculateFlickTopYOffset(anchorHeight: Int): Int {
    return -(anchorHeight * 2) - 16
}

private fun PopupWindow.showOrUpdateDropDown(
    anchorView: View,
    keyWindowLayout: KeyWindowLayout,
    xOffset: Int,
    yOffset: Int,
) {
    if (isShowing) {
        update(anchorView, xOffset, yOffset, width, height)
        keyWindowLayout.requestLayout()
        keyWindowLayout.invalidate()
    } else {
        showAsDropDown(anchorView, xOffset, yOffset, Gravity.CENTER)
    }
}

fun PopupWindow.setPopUpWindowFlickRight(
    context: Context,
    keyWindowLayout: KeyWindowLayout,
    anchorView: View,
    sizeScalePercent: Int = 100,
    tryShowInOverlay: ((width: Int, height: Int, xOffset: Int, yOffset: Int) -> Boolean)? = null,
) {
    if (SkinPopupPlacement.show(this, keyWindowLayout, anchorView, PopupDirection.RIGHT, true, sizeScalePercent)) return

    val baseWidth = anchorView.width + (anchorView.width) / 2 + 24
    val baseHeight = anchorView.height
    val popupWidth = baseWidth.scaledPopupSize(sizeScalePercent)
    val popupHeight = baseHeight.scaledPopupSize(sizeScalePercent)
    keyWindowLayout.let { bubble ->
        bubble.arrowDirection = ArrowDirection.LEFT_CENTER
        bubble.arrowHeight = anchorView.height.toFloat() - 5
        bubble.arrowWidth = (anchorView.width / 2).toFloat() - 8
        bubble.cornersRadius = 10f
    }
    val xOffset = anchorView.width - ((popupWidth - anchorView.width) / 2) - 10
    val yOffset = -(anchorView.height)
    when (context.resources.configuration.orientation) {
        Configuration.ORIENTATION_PORTRAIT,
        Configuration.ORIENTATION_LANDSCAPE,
        Configuration.ORIENTATION_UNDEFINED -> {
            if (tryShowInOverlay?.invoke(popupWidth, popupHeight, xOffset, yOffset) == true) return
            this.width = popupWidth
            this.height = popupHeight
            this.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            showOrUpdateDropDown(anchorView, keyWindowLayout, xOffset, yOffset)
        }

        else -> {}
    }
}

fun PopupWindow.setPopUpWindowFlickLeft(
    context: Context,
    keyWindowLayout: KeyWindowLayout,
    anchorView: View,
    sizeScalePercent: Int = 100,
    tryShowInOverlay: ((width: Int, height: Int, xOffset: Int, yOffset: Int) -> Boolean)? = null,
) {
    if (SkinPopupPlacement.show(this, keyWindowLayout, anchorView, PopupDirection.LEFT, true, sizeScalePercent)) return

    val baseWidth = anchorView.width + (anchorView.width) / 2 + 24
    val baseHeight = anchorView.height
    val popupWidth = baseWidth.scaledPopupSize(sizeScalePercent)
    val popupHeight = baseHeight.scaledPopupSize(sizeScalePercent)
    keyWindowLayout.let { bubble ->
        bubble.arrowDirection = ArrowDirection.RIGHT_CENTER
        bubble.arrowHeight = anchorView.height.toFloat() - 5
        bubble.arrowWidth = (anchorView.width / 2).toFloat() - 8
        bubble.cornersRadius = 10f
    }
    val xOffset = -popupWidth + (anchorView.width / 2) - 14
    val yOffset = -(anchorView.height)
    when (context.resources.configuration.orientation) {
        Configuration.ORIENTATION_PORTRAIT,
        Configuration.ORIENTATION_LANDSCAPE,
        Configuration.ORIENTATION_UNDEFINED -> {
            if (tryShowInOverlay?.invoke(popupWidth, popupHeight, xOffset, yOffset) == true) return
            this.width = popupWidth
            this.height = popupHeight
            this.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            showOrUpdateDropDown(anchorView, keyWindowLayout, xOffset, yOffset)
        }

        else -> {}
    }
}


fun PopupWindow.setPopUpWindowFlickBottom(
    context: Context,
    keyWindowLayout: KeyWindowLayout,
    anchorView: View,
    sizeScalePercent: Int = 100,
    tryShowInOverlay: ((width: Int, height: Int, xOffset: Int, yOffset: Int) -> Boolean)? = null,
) {
    if (SkinPopupPlacement.show(this, keyWindowLayout, anchorView, PopupDirection.BOTTOM, true, sizeScalePercent)) return

    val baseWidth = anchorView.width
    val baseHeight = anchorView.height + (anchorView.height / 2) + 24
    val popupWidth = baseWidth.scaledPopupSize(sizeScalePercent)
    val popupHeight = baseHeight.scaledPopupSize(sizeScalePercent)
    keyWindowLayout.let { bubble ->
        bubble.arrowDirection = ArrowDirection.TOP_CENTER
        bubble.arrowHeight = (anchorView.height / 2).toFloat() - 8
        bubble.arrowWidth = anchorView.width.toFloat() - 10
        bubble.cornersRadius = 20f
    }
    val xOffset = -((popupWidth - anchorView.width) / 2)
    val yOffset = -(anchorView.height / 2) - 8
    when (context.resources.configuration.orientation) {
        Configuration.ORIENTATION_PORTRAIT,
        Configuration.ORIENTATION_UNDEFINED -> {
            when (anchorView.id) {
                R.id.key_small_letter,
                R.id.key_11,
                R.id.key_12 -> {
                    tryShowInOverlay?.invoke(0, 0, 0, 0)
                    if (isShowing) dismiss()
                }

                else -> {
                    if (tryShowInOverlay?.invoke(popupWidth, popupHeight, xOffset, yOffset) == true) return
                    this.width = popupWidth
                    this.height = popupHeight
                    this.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
                    showOrUpdateDropDown(anchorView, keyWindowLayout, xOffset, yOffset)
                }
            }
        }

        Configuration.ORIENTATION_LANDSCAPE -> {
            if (tryShowInOverlay?.invoke(popupWidth, popupHeight, xOffset, yOffset) == true) return
            this.width = popupWidth
            this.height = popupHeight
            this.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            showOrUpdateDropDown(anchorView, keyWindowLayout, xOffset, yOffset)
        }

        else -> {}
    }
}

fun PopupWindow.setPopUpWindowFlickTop(
    context: Context,
    keyWindowLayout: KeyWindowLayout,
    anchorView: View,
    sizeScalePercent: Int = 100,
    tryShowInOverlay: ((width: Int, height: Int, xOffset: Int, yOffset: Int) -> Boolean)? = null,
) {
    if (SkinPopupPlacement.show(this, keyWindowLayout, anchorView, PopupDirection.TOP, true, sizeScalePercent)) return

    val baseWidth = anchorView.width
    val baseHeight = anchorView.height + (anchorView.height / 2) + 24
    val popupWidth = baseWidth.scaledPopupSize(sizeScalePercent)
    val popupHeight = baseHeight.scaledPopupSize(sizeScalePercent)
    keyWindowLayout.let { bubble ->
        bubble.arrowDirection = ArrowDirection.BOTTOM_CENTER
        bubble.arrowHeight = (anchorView.height / 2).toFloat() - 8
        bubble.arrowWidth = anchorView.width.toFloat() - 10
        bubble.cornersRadius = 20f
    }
    // 上フリック popup の y-offset は popup の拡大後 height に依存させない。
    // sizeScalePercent によって popup サイズだけが変わり、表示基準位置は anchorView 基準で維持する。
    val xOffset = calculateCenteredXOffset(popupWidth, anchorView.width)
    val yOffset = calculateFlickTopYOffset(anchorView.height)
    when (context.resources.configuration.orientation) {
        Configuration.ORIENTATION_PORTRAIT,
        Configuration.ORIENTATION_LANDSCAPE,
        Configuration.ORIENTATION_UNDEFINED -> {
            if (tryShowInOverlay?.invoke(popupWidth, popupHeight, xOffset, yOffset) == true) return
            this.width = popupWidth
            this.height = popupHeight
            this.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            showOrUpdateDropDown(anchorView, keyWindowLayout, xOffset, yOffset)
        }

        else -> {}
    }
}

fun PopupWindow.setPopUpWindowCenter(
    context: Context,
    keyWindowLayout: KeyWindowLayout,
    anchorView: View,
    sizeScalePercent: Int = 100
) {
    if (SkinPopupPlacement.show(this, keyWindowLayout, anchorView, PopupDirection.CENTER, false, sizeScalePercent)) return

    this.width = anchorView.width.scaledPopupSize(sizeScalePercent)
    this.height = anchorView.height.scaledPopupSize(sizeScalePercent)
    this.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
    keyWindowLayout.let { bubble ->
        if (bubble.arrowDirection != ArrowDirection.TOP_RIGHT) this.dismiss()
        bubble.arrowDirection = ArrowDirection.TOP_RIGHT
        bubble.arrowWidth = 0f
        bubble.arrowHeight = 0f
    }
    when (context.resources.configuration.orientation) {
        Configuration.ORIENTATION_PORTRAIT -> {
            showAsDropDown(
                anchorView,
                -((width - anchorView.width) / 2),
                -((height + anchorView.height) / 2),
                Gravity.CENTER
            )
        }

        Configuration.ORIENTATION_LANDSCAPE -> {
            showAsDropDown(
                anchorView,
                -((width - anchorView.width) / 2),
                -((height + anchorView.height) / 2),
                Gravity.CENTER
            )
        }

        Configuration.ORIENTATION_UNDEFINED -> {
            showAsDropDown(
                anchorView,
                -((width - anchorView.width) / 2),
                -((height + anchorView.height) / 2),
                Gravity.CENTER
            )
        }

        else -> {}
    }
}

fun PopupWindow.setPopUpWindowRight(
    context: Context,
    keyWindowLayout: KeyWindowLayout,
    anchorView: View,
    sizeScalePercent: Int = 100
) {
    if (SkinPopupPlacement.show(this, keyWindowLayout, anchorView, PopupDirection.RIGHT, false, sizeScalePercent)) return

    this.width = anchorView.width.scaledPopupSize(sizeScalePercent)
    this.height = anchorView.height.scaledPopupSize(sizeScalePercent)
    this.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
    keyWindowLayout.let { bubble ->
        if (bubble.arrowDirection != ArrowDirection.LEFT_CENTER) this.dismiss()
        bubble.arrowDirection = ArrowDirection.LEFT_CENTER
        bubble.arrowWidth = 0f
        bubble.arrowHeight = 0f
    }
    when (context.resources.configuration.orientation) {
        Configuration.ORIENTATION_PORTRAIT -> {
            showAsDropDown(
                anchorView,
                anchorView.width,
                -((height + anchorView.height) / 2),
                Gravity.CENTER
            )
        }

        Configuration.ORIENTATION_LANDSCAPE -> {
            showAsDropDown(
                anchorView,
                anchorView.width,
                -((height + anchorView.height) / 2),
                Gravity.CENTER
            )
        }

        Configuration.ORIENTATION_UNDEFINED -> {
            showAsDropDown(
                anchorView,
                anchorView.width,
                -((height + anchorView.height) / 2),
                Gravity.CENTER
            )
        }

        else -> {}
    }
}

fun PopupWindow.setPopUpWindowLeft(
    context: Context,
    keyWindowLayout: KeyWindowLayout,
    anchorView: View,
    sizeScalePercent: Int = 100
) {
    if (SkinPopupPlacement.show(this, keyWindowLayout, anchorView, PopupDirection.LEFT, false, sizeScalePercent)) return

    this.width = anchorView.width.scaledPopupSize(sizeScalePercent)
    this.height = anchorView.height.scaledPopupSize(sizeScalePercent)
    this.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
    keyWindowLayout.let { bubble ->
        if (bubble.arrowDirection != ArrowDirection.RIGHT_CENTER) this.dismiss()
        bubble.arrowDirection = ArrowDirection.RIGHT_CENTER
        bubble.arrowWidth = 0f
        bubble.arrowHeight = 0f
    }
    when (context.resources.configuration.orientation) {
        Configuration.ORIENTATION_PORTRAIT -> {
            showAsDropDown(
                anchorView,
                -width,
                -((height + anchorView.height) / 2),
                Gravity.CENTER
            )
        }

        Configuration.ORIENTATION_LANDSCAPE -> {
            showAsDropDown(
                anchorView,
                -width,
                -((height + anchorView.height) / 2),
                Gravity.CENTER
            )
        }

        Configuration.ORIENTATION_UNDEFINED -> {
            showAsDropDown(
                anchorView,
                -width,
                -((height + anchorView.height) / 2),
                Gravity.CENTER
            )
        }

        else -> {

        }
    }
}


fun PopupWindow.setPopUpWindowBottom(
    context: Context,
    keyWindowLayout: KeyWindowLayout,
    anchorView: View,
    sizeScalePercent: Int = 100
) {
    if (SkinPopupPlacement.show(this, keyWindowLayout, anchorView, PopupDirection.BOTTOM, false, sizeScalePercent)) return

    this.width = anchorView.width.scaledPopupSize(sizeScalePercent)
    this.height = anchorView.height.scaledPopupSize(sizeScalePercent)
    this.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
    keyWindowLayout.let { bubble ->
        if (bubble.arrowDirection != ArrowDirection.TOP_CENTER) this.dismiss()
        bubble.arrowDirection = ArrowDirection.TOP_CENTER
        bubble.arrowWidth = 0f
        bubble.arrowHeight = 0f
    }
    when (context.resources.configuration.orientation) {
        Configuration.ORIENTATION_PORTRAIT -> {
            when (anchorView.id) {
                R.id.key_small_letter,
                R.id.key_11,
                R.id.key_12 -> {

                }

                else -> {
                    showAsDropDown(
                        anchorView,
                        -((width - anchorView.width) / 2),
                        0,
                        Gravity.CENTER
                    )
                }
            }
        }

        Configuration.ORIENTATION_LANDSCAPE -> {
            showAsDropDown(
                anchorView,
                -((width - anchorView.width) / 2),
                0,
                Gravity.CENTER
            )
        }

        Configuration.ORIENTATION_UNDEFINED -> {
            when (anchorView.id) {
                R.id.key_small_letter,
                R.id.key_11,
                R.id.key_12 -> {

                }

                else -> {
                    showAsDropDown(
                        anchorView,
                        -((width - anchorView.width) / 2),
                        0,
                        Gravity.CENTER
                    )
                }
            }
        }

        else -> {

        }
    }
}

fun PopupWindow.setPopUpWindowTop(
    context: Context,
    keyWindowLayout: KeyWindowLayout,
    anchorView: View,
    sizeScalePercent: Int = 100
) {
    if (SkinPopupPlacement.show(this, keyWindowLayout, anchorView, PopupDirection.TOP, false, sizeScalePercent)) return

    this.width = anchorView.width.scaledPopupSize(sizeScalePercent)
    this.height = anchorView.height.scaledPopupSize(sizeScalePercent)
    this.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
    keyWindowLayout.let { bubble ->
        if (bubble.arrowDirection != ArrowDirection.BOTTOM_CENTER) this.dismiss()
        bubble.arrowDirection = ArrowDirection.BOTTOM_CENTER
        bubble.arrowWidth = 0f
        bubble.arrowHeight = 0f
    }
    when (context.resources.configuration.orientation) {
        Configuration.ORIENTATION_PORTRAIT -> {
            showAsDropDown(
                anchorView,
                -((width - anchorView.width) / 2),
                -height - anchorView.height,
                Gravity.CENTER
            )
        }

        Configuration.ORIENTATION_LANDSCAPE -> {
            showAsDropDown(
                anchorView,
                -((width - anchorView.width) / 2),
                -height - anchorView.height,
                Gravity.CENTER
            )
        }

        Configuration.ORIENTATION_UNDEFINED -> {
            showAsDropDown(
                anchorView,
                -((width - anchorView.width) / 2),
                -height - anchorView.height,
                Gravity.CENTER
            )
        }

        else -> {

        }
    }
}
