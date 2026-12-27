package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.onboarding

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.appcompat.R as AppCompatR
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors

/**
 * Lightweight schematic keyboard thumbnail for preset cards (zero per-frame allocations).
 */
internal class OnboardingPresetThumbnailView(
    context: Context,
    private val presetId: OnboardingPresetId,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val density = resources.displayMetrics.density
    private val primaryColor = MaterialColors.getColor(this, AppCompatR.attr.colorPrimary)
    private val surfaceHighColor = MaterialColors.getColor(this, MaterialR.attr.colorSurfaceContainerHigh)
    private val cardColor = MaterialColors.getColor(this, MaterialR.attr.colorSurface)
    private val outlineColor = MaterialColors.getColor(this, MaterialR.attr.colorOutlineVariant)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = 8f * density
        val pad = 4f * density

        val bgColor: Int
        val keyColor: Int
        val accentColor: Int
        val borderColor: Int
        when (presetId) {
            OnboardingPresetId.SIMPLE_FLICK, OnboardingPresetId.READING_FLICK, OnboardingPresetId.AZOOKEY -> {
                bgColor = 0xFFD1D5DB.toInt()
                keyColor = 0xFFFFFFFF.toInt()
                accentColor = 0xFF2563EB.toInt()
                borderColor = 0xFFB6BCC6.toInt()
            }
            OnboardingPresetId.LIVE_FAST, OnboardingPresetId.EMOJI_FLICK -> {
                bgColor = 0xFFF3ECFA.toInt()
                keyColor = 0xFFFFFFFF.toInt()
                accentColor = 0xFF7C3AED.toInt()
                borderColor = 0xFFD8B4FE.toInt()
            }
            else -> {
                bgColor = surfaceHighColor
                keyColor = cardColor
                accentColor = primaryColor
                borderColor = outlineColor
            }
        }

        // Background card
        rect.set(0f, 0f, w, h)
        paint.style = Paint.Style.FILL
        paint.color = bgColor
        canvas.drawRoundRect(rect, r, r, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f * density
        paint.color = borderColor
        rect.inset(0.5f * density, 0.5f * density)
        canvas.drawRoundRect(rect, r, r, paint)
        paint.style = Paint.Style.FILL

        val innerW = w - pad * 2f
        val topBarH = when (presetId) {
            OnboardingPresetId.LIVE_FAST, OnboardingPresetId.READING_FLICK -> 13f * density
            else -> 8f * density
        }

        // Top bar visual cue
        when (presetId) {
            OnboardingPresetId.TOOLBAR_MULTIFUNCTION, OnboardingPresetId.AZOOKEY -> {
                paint.color = accentColor
                val dotR = 2.2f * density
                val cy = pad + topBarH / 2f
                val step = innerW / 4f
                for (i in 0 until 4) {
                    paint.alpha = if (i == 0) 255 else 180
                    canvas.drawCircle(pad + step * i + step / 2f, cy, dotR, paint)
                }
                paint.alpha = 255
            }
            OnboardingPresetId.ROMAJI_NUMBER -> {
                paint.color = accentColor
                rect.set(pad, pad, w - pad, pad + topBarH)
                canvas.drawRoundRect(rect, 2f * density, 2f * density, paint)
                paint.color = cardColor
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 7f * density
                for (i in 0 until 10) {
                    canvas.drawText("1234567890", i, i + 1, pad + innerW * (i + 0.5f) / 10f,
                        pad + topBarH / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
                }
            }
            OnboardingPresetId.READING_FLICK -> {
                paint.color = accentColor
                paint.textAlign = Paint.Align.LEFT
                paint.textSize = 10f * density
                canvas.drawText("かな", pad, pad + 9f * density, paint)
                rect.set(pad, pad + 11f * density, pad + 20f * density, pad + topBarH)
                canvas.drawRoundRect(rect, density, density, paint)
                paint.alpha = 120
                rect.set(pad + 25f * density, pad + 3f * density, w - pad, pad + 9f * density)
                canvas.drawRoundRect(rect, 2f * density, 2f * density, paint)
                paint.alpha = 255
            }
            OnboardingPresetId.LIVE_FAST -> {
                val barH = 4f * density
                paint.color = accentColor
                rect.set(pad, pad, pad + innerW * 0.65f, pad + barH)
                canvas.drawRoundRect(rect, 2f * density, 2f * density, paint)
                paint.alpha = 140
                rect.set(pad, pad + barH + 2.5f * density, pad + innerW * 0.45f, pad + barH * 2f + 2.5f * density)
                canvas.drawRoundRect(rect, 2f * density, 2f * density, paint)
                rect.set(pad + innerW * 0.52f, pad + barH + 2.5f * density, pad + innerW, pad + barH * 2f + 2.5f * density)
                canvas.drawRoundRect(rect, 2f * density, 2f * density, paint)
                paint.alpha = 255
            }
            else -> {
                paint.color = accentColor
                paint.alpha = 150
                rect.set(pad, pad + 1f * density, pad + innerW * 0.58f, pad + topBarH - 1f * density)
                canvas.drawRoundRect(rect, 2f * density, 2f * density, paint)
                paint.alpha = 255
            }
        }

        // Distinguish the number row, the side keys and the kana-only thumbnails.
        val gridTop = pad + topBarH + 3f * density
        val gridBottom = h - pad
        val romaji = presetId == OnboardingPresetId.ROMAJI_NUMBER || presetId == OnboardingPresetId.FIT_QWERTY
        val sideKeys = presetId == OnboardingPresetId.CURSOR_KANA || presetId == OnboardingPresetId.AZOOKEY ||
            presetId == OnboardingPresetId.FIT_TENKEY
        val raised = presetId == OnboardingPresetId.SIMPLE_FLICK || presetId == OnboardingPresetId.READING_FLICK
        val gap = if (romaji || sideKeys) 1.5f * density else 2.5f * density
        val cols = when {
            romaji -> 10
            sideKeys -> 5
            else -> 3
        }
        val rows = if (sideKeys || romaji) 4 else 3
        val cellW = (innerW - gap * (cols - 1)) / cols
        val cellH = ((gridBottom - gridTop) - gap * (rows - 1)) / rows
        val keyR = if (romaji) density else 2.5f * density

        for (row in 0 until rows) {
            val rowCols = if (romaji) when (row) {
                1 -> 9
                2 -> 7
                3 -> 1
                else -> cols
            } else cols
            val keyWidth = if (romaji && row == 3) innerW * 0.6f else cellW
            val start = (w - (keyWidth + gap) * rowCols + gap) / 2f
            for (col in 0 until rowCols) {
                val left = start + col * (keyWidth + gap)
                val top = gridTop + row * (cellH + gap)
                if (raised) {
                    paint.color = 0x33000000
                    rect.set(left, top + density, left + keyWidth, top + cellH + density)
                    canvas.drawRoundRect(rect, keyR, keyR, paint)
                }
                val label = when {
                    presetId == OnboardingPresetId.CURSOR_KANA && row == 1 && col == 0 -> "←"
                    presetId == OnboardingPresetId.CURSOR_KANA && row == 1 && col == 4 -> "→"
                    presetId == OnboardingPresetId.AZOOKEY && col == 0 && row == 0 -> "1"
                    presetId == OnboardingPresetId.AZOOKEY && col == 0 && row == 1 -> "A"
                    presetId == OnboardingPresetId.AZOOKEY && col == 0 && row == 2 -> "あ"
                    else -> null
                }
                val toolbarKey = presetId == OnboardingPresetId.TOOLBAR_MULTIFUNCTION && row == 2 && col == 1
                paint.color = if (label != null || toolbarKey) accentColor else keyColor
                rect.set(left, top, left + keyWidth, top + cellH)
                canvas.drawRoundRect(rect, keyR, keyR, paint)
                if (label != null) {
                    paint.color = keyColor
                    paint.textAlign = Paint.Align.CENTER
                    paint.textSize = cellH * 0.9f
                    canvas.drawText(label, rect.centerX(), rect.centerY() - (paint.ascent() + paint.descent()) / 2f, paint)
                }
            }
        }
        if (presetId == OnboardingPresetId.EMOJI_FLICK) {
            val cx = w / 2f
            val cy = (gridTop + gridBottom) / 2f
            paint.color = accentColor
            canvas.drawCircle(cx, cy, 11f * density, paint)
            paint.color = keyColor
            canvas.drawCircle(cx - 3.5f * density, cy - 2f * density, 1.2f * density, paint)
            canvas.drawCircle(cx + 3.5f * density, cy - 2f * density, 1.2f * density, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f * density
            rect.set(cx - 5f * density, cy - 4f * density, cx + 5f * density, cy + 5f * density)
            canvas.drawArc(rect, 20f, 140f, false, paint)
        }
    }
}

/**
 * Schematic visual showing 1 / 2 / 3 candidate rows on Step 4.
 */
internal class OnboardingCandidateColumnsGraphicView(
    context: Context,
    private val columns: Int,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val density = resources.displayMetrics.density
    private val primaryColor = MaterialColors.getColor(this, AppCompatR.attr.colorPrimary)
    private val mutedColor = MaterialColors.getColor(this, MaterialR.attr.colorOutline)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val rowCount = columns.coerceIn(1, 3)
        val barH = 6f * density
        val vGap = 4f * density
        val hGap = 4f * density
        val totalH = rowCount * barH + (rowCount - 1) * vGap
        val startY = (h - totalH) / 2f
        val r = 3f * density

        for (row in 0 until rowCount) {
            val top = startY + row * (barH + vGap)
            val leftW = (w - hGap) * 0.48f
            paint.color = if (row == 0) primaryColor else mutedColor
            paint.alpha = if (row == 0) 220 else 150
            rect.set(0f, top, leftW, top + barH)
            canvas.drawRoundRect(rect, r, r, paint)

            paint.color = mutedColor
            paint.alpha = 110
            rect.set(leftW + hGap, top, w, top + barH)
            canvas.drawRoundRect(rect, r, r, paint)
        }
        paint.alpha = 255
    }
}

/**
 * Compact 3-color swatch previewing a keyboard skin choice on Step 6.
 */
internal class OnboardingSkinSwatchView(
    context: Context,
    private val choice: OnboardingSkinChoice,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val density = resources.displayMetrics.density
    private val borderColor = MaterialColors.getColor(this, MaterialR.attr.colorOutlineVariant)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = 6f * density
        val pad = 4f * density

        rect.set(0f, 0f, w, h)
        paint.style = Paint.Style.FILL
        paint.color = choice.previewBgColor
        canvas.drawRoundRect(rect, r, r, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f * density
        paint.color = borderColor
        rect.inset(0.5f * density, 0.5f * density)
        canvas.drawRoundRect(rect, r, r, paint)
        paint.style = Paint.Style.FILL

        val keyH = h - pad * 2f
        val gap = 3f * density
        val keyW = (w - pad * 2f - gap) * 0.58f
        paint.color = choice.previewKeyColor
        rect.set(pad, pad, pad + keyW, pad + keyH)
        canvas.drawRoundRect(rect, 3f * density, 3f * density, paint)

        paint.color = choice.previewAccentColor
        rect.set(pad + keyW + gap, pad, w - pad, pad + keyH)
        canvas.drawRoundRect(rect, 3f * density, 3f * density, paint)
    }
}
