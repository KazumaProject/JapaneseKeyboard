package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.withTranslation
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkin
import com.kazumaproject.core.ui.skin.SkinKeyRole
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.*
import kotlinx.coroutines.*

/** The real current layout, with only the offered skin overridden. */
class KeyboardThemePreviewView(context: Context, private val skin: KeyboardSkinId) : FrameLayout(context) {
    private var scope: CoroutineScope? = null
    private var loadJob: Job? = null
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        load()
    }
    private fun load() {
        loadJob?.cancel()
        loadJob = scope?.launch {
            try {
                val target = currentKeyboardPreviewTarget(context)
                removeAllViews()
                addView(KeyboardPreviewView(context, target, skin), LayoutParams(-1, -2))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                removeAllViews()
                addView(TextView(context).apply {
                    setText(R.string.keyboard_preview_unavailable); gravity = Gravity.CENTER
                    setOnClickListener { load() }
                }, LayoutParams(-1, -2))
            }
        }
    }
    override fun onDetachedFromWindow() { scope?.cancel(); scope = null; removeAllViews(); super.onDetachedFromWindow() }
}

/** A small sample using the actual key drawables. Slider changes never reload the IME layout. */
internal class InkPalettePreview(context: Context) : View(context) {
    private val labels = listOf("←", "あ", "か", "さ", "⌫", "→", "た", "な", "は", "␣", "ABC", "ま", "や", "ら", "↵")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private data class Key(val drawable: Drawable, val textColor: Int)
    private lateinit var letter: Key
    private lateinit var modifier: Key
    private lateinit var action: Key

    fun render(skin: KeyboardSkin) {
        background = skin.keyboardDrawable(resources, floating = true)
        fun key(role: SkinKeyRole, color: Int) = Key(skin.keyDrawable(resources, role = role), color)
        letter = key(SkinKeyRole.CHARACTER, skin.palette.text)
        modifier = key(SkinKeyRole.MODIFIER, skin.palette.specialText)
        action = key(SkinKeyRole.ACTION, skin.palette.actionText)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val inset = 6 * resources.displayMetrics.density
        val w = (width - inset * 2) / 5
        val h = (height - inset * 2) / 3
        paint.textSize = minOf(w, h) * .42f
        val baseline = (h - paint.ascent() - paint.descent()) / 2
        labels.forEachIndexed { i, label ->
            val key = when {
                i == labels.lastIndex -> action
                i % 5 in 1..3 -> letter
                else -> modifier
            }
            canvas.withTranslation(inset + w * (i % 5), inset + h * (i / 5)) {
                key.drawable.setBounds(0, 0, w.toInt(), h.toInt())
                key.drawable.draw(this)
                paint.color = key.textColor
                drawText(label, w / 2, baseline, paint)
            }
        }
    }
}
