package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.util.AttributeSet
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.animation.doOnEnd
import androidx.core.graphics.withTranslation
import com.google.android.material.color.MaterialColors
import com.kazumaproject.android.flexbox.AlignItems
import com.kazumaproject.android.flexbox.FlexWrap
import com.kazumaproject.android.flexbox.FlexboxLayout
import com.kazumaproject.android.flexbox.JustifyContent
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.ViewBunsetsuCursorGuideBinding
import kotlin.math.abs
import kotlin.math.roundToInt
import com.google.android.material.R as MaterialR

/** Compare the same tap in both modes without reading or writing IME preferences. */
class BunsetsuCursorGuideView(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private lateinit var binding: ViewBunsetsuCursorGuideBinding
    private val candidates = Example(R.string.bunsetsu_guide_off)
    private val segments = Example(R.string.bunsetsu_guide_on)
    private var progress = 0f
    private var manualTarget: Float? = null
    private var animation: Animator? = null
    private var demoPending = true

    override fun onFinishInflate() {
        super.onFinishInflate()
        binding = ViewBunsetsuCursorGuideBinding.bind(this)
        binding.examples.addView(candidates)
        binding.examples.addView(segments)
        binding.previous.setOnClickListener { tryKey(forward = false) }
        binding.next.setOnClickListener { tryKey(forward = true) }
        render(0f)
    }

    // The settings list can reattach a row during layout. Play only once, when both
    // examples and the keys are in view, and never restart after a manual tap.
    private val visibleArea = Rect()
    private val startDemo = object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (getLocalVisibleRect(visibleArea) && visibleArea.top <= binding.examples.top &&
                visibleArea.bottom >= height - paddingBottom
            ) {
                viewTreeObserver.removeOnPreDrawListener(this)
                demoPending = false
                animation = AnimatorSet().apply {
                    playSequentially(
                        keyPress(0f, 1f).apply { startDelay = 1200L },
                        keyPress(1f, 0f).apply { startDelay = 1800L },
                    )
                    start()
                }
            }
            return true
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        viewTreeObserver.removeOnPreDrawListener(startDemo)
        if (!isVisible) {
            animation?.cancel()
            animation = null
            // A settings change can reattach the card mid-animation. Honor the key the user tapped.
            render(manualTarget ?: if (progress >= 0.5f) 1f else 0f)
        } else {
            // Preference binding can enable every child, including the inactive key.
            updateKeys()
            if (demoPending && animationsEnabled() &&
                context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled != true
            ) {
                viewTreeObserver.addOnPreDrawListener(startDemo)
            }
        }
    }

    private fun animationsEnabled() = if (Build.VERSION.SDK_INT >= 26) {
        ValueAnimator.areAnimatorsEnabled()
    } else {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }

    private fun tryKey(forward: Boolean) {
        demoPending = false
        viewTreeObserver.removeOnPreDrawListener(startDemo)
        animation?.cancel()
        val target = if (forward) 1f else 0f
        manualTarget = target
        if (animationsEnabled()) animation = keyPress(progress, target).apply { start() }
        else render(target)
    }

    private fun keyPress(from: Float, to: Float) = ValueAnimator.ofFloat(from, to).apply {
        val key = if (to > from) binding.next else binding.previous
        duration = 520L
        addUpdateListener {
            val scale = 0.9f + 0.1f * abs(2 * it.animatedFraction - 1)
            key.scaleX = scale
            key.scaleY = scale
            render(it.animatedValue as Float)
        }
        doOnEnd {
            key.scaleX = 1f
            key.scaleY = 1f
        }
    }

    private fun updateKeys() {
        binding.previous.isEnabled = progress >= 0.5f
        binding.next.isEnabled = progress < 0.5f
    }

    private fun render(value: Float) {
        progress = value
        updateKeys()
        val forward = value >= 0.5f
        candidates.first.alpha = abs(2 * value - 1)
        candidates.select(if (forward) R.string.bunsetsu_guide_next else R.string.bunsetsu_guide_first)
        segments.select(if (forward) R.string.bunsetsu_guide_second else R.string.bunsetsu_guide_first)
        segments.offset = value
        segments.invalidate()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private inner class Example(label: Int) : FlexboxLayout(this@BunsetsuCursorGuideView.context) {
        private val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MaterialColors.getColor(this@BunsetsuCursorGuideView, MaterialR.attr.colorPrimaryContainer)
        }
        private val normalColor = MaterialColors.getColor(this, MaterialR.attr.colorOnSurface)
        private val selectedColor = MaterialColors.getColor(this, MaterialR.attr.colorOnPrimaryContainer)
        private val description = context.getString(label)
        private var selection = 0
        var offset = 0f
        val first = word(R.string.bunsetsu_guide_first)
        private val second = word(R.string.bunsetsu_guide_second)
        private val words = LinearLayout(context).apply {
            minimumHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            addView(first)
            addView(second)
        }

        init {
            layoutDirection = LAYOUT_DIRECTION_LTR
            alignItems = AlignItems.CENTER
            flexWrap = FlexWrap.WRAP
            justifyContent = JustifyContent.CENTER
            setWillNotDraw(false)
            val mode = TextView(context).apply {
                setText(label)
                textSize = 14f
                setTextColor(normalColor)
                setPadding(0, dp(4), dp(6), dp(4))
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            // Wrap the word pair together when the label would be squeezed below six em.
            addView(mode, FlexboxLayout.LayoutParams((6 * mode.textSize).roundToInt(), WRAP_CONTENT).apply {
                flexGrow = 1f
            })
            addView(words, FlexboxLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }

        private fun word(text: Int) = TextView(context).apply {
            setText(text)
            textSize = 18f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun select(text: Int) {
            if (selection == text) return
            selection = text
            val selectSecond = text == R.string.bunsetsu_guide_second
            if (!selectSecond) first.setText(text)
            first.paint.isUnderlineText = !selectSecond
            second.paint.isUnderlineText = selectSecond
            first.setTextColor(if (selectSecond) normalColor else selectedColor)
            second.setTextColor(if (selectSecond) selectedColor else normalColor)
            contentDescription = context.getString(R.string.bunsetsu_guide_selection, description, context.getString(text))
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val left = first.left + (second.left - first.left) * offset
            val right = first.right + (second.right - first.right) * offset
            val radius = dp(9).toFloat()
            canvas.withTranslation(words.left.toFloat(), words.top.toFloat()) {
                drawRoundRect(left, first.top.toFloat(), right, first.bottom.toFloat(), radius, radius, highlight)
            }
        }
    }
}
