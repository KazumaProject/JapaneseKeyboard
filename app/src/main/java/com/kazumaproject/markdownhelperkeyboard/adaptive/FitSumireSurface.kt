package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.view.View
import com.kazumaproject.adaptive_keyboard.adaptation.NextCharWeightBooster
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.geometry.PreparedKeyGeometry
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind.TENKEY
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSurfaceKey
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyboardRenderer
import com.kazumaproject.adaptive_keyboard.render.AdaptiveRenderTheme
import com.kazumaproject.custom_keyboard.data.KeyItem
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.view.FlickKeySurface
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.markdownhelperkeyboard.keyboard_presentation.KeyboardVisualStyle

internal fun applyFitSumire(
    view: FlickKeyboardView,
    surface: AdaptiveSurfaceKey?,
    style: KeyboardVisualStyle? = null,
    lastKana: () -> Char? = { null },
) {
    view.keySurface = surface?.let {
        val prefs = AdaptivePreferences(view.context)
        val theme = (style ?: KeyboardVisualStyle.read(view.context)).adaptiveTheme(view.context, TENKEY)
        val profile = prefs.activeProfile(TENKEY, it)
        val settings = prefs.settings(TENKEY)
        val transparent = theme.copy(fieldPalette = theme.fieldPalette.copy(backgroundArgb = Color.TRANSPARENT))
        // Reuse the cached key background when switching between Japanese, English and numbers.
        val current = view.keySurface as? FitSumireSurface
        if (current != null && current.profile.keys == profile.keys &&
            current.settings == settings && current.theme == transparent
        ) {
            current.lastKana = lastKana
            current
        } else FitSumireSurface(profile, settings, transparent, lastKana)
    }
}

/** Keep the real Sumire child views and controllers, including multi-stage and popup gestures. */
private class FitSumireSurface(
    val profile: AdaptiveProfile,
    val settings: AdaptiveSettings,
    val theme: AdaptiveRenderTheme,
    var lastKana: () -> Char?,
) : FlickKeySurface {
    private var renderer: AdaptiveKeyboardRenderer? = null
    private var keys = emptyList<AdaptiveKeySpec>()
    private var hits = emptyList<PreparedKeyGeometry>()
    private var dakutenId: String? = null
    private val morph = settings.effectiveVisualMorphStrength()
    override val showFlickGuide = settings.showFlickGuide

    override fun layout(view: FlickKeyboardView, layout: KeyboardLayout) {
        keys = fitSumireKeys(layout, profile)
        dakutenId = keys.getOrNull(layout.items.indexOfFirst {
            (it as? KeyItem)?.keyData?.keyId == "dakuten_toggle_key"
        })?.id
        // As on Fit Kana, stealth and soft change only the visible positions.
        hits = CapsuleVoronoiField.prepare(keys, view.width, view.height, TENKEY)
        keys.forEachIndexed { index, key ->
            val child = view.getChildAt(index)
            child.x = (key.baseX + (key.x - key.baseX) * morph) * view.width - child.width / 2f
            child.y = (key.baseY + (key.y - key.baseY) * morph) * view.height - child.height / 2f
            child.rotation = labelRotation(key)
        }
    }

    private fun labelRotation(key: AdaptiveKeySpec) = if (settings.rotateLabels) key.angleDeg * morph else 0f

    override fun hitTest(view: FlickKeyboardView, x: Float, y: Float): View? {
        if (view.width <= 0 || view.height <= 0) return null
        val dakuten = dakutenId
        val boost = if (settings.nextCharBoostEnabled && dakuten != null) {
            val kana = lastKana()
            val weight = NextCharWeightBooster.computeBoostPx(TENKEY, true, false, kana, kana != null, view.width)
            mapOf(dakuten to weight.getValue(AdaptivePresets.KEY_ID_DAKUTEN))
        } else emptyMap()
        val hit = AdaptiveHitTest.resolvePrepared(
            x, y, hits, view.width, TENKEY, settings.functionKeyGuardEnabled, boost
        ) ?: return null
        return view.getChildAt(keys.indexOf(hit.key))?.takeIf { it.width > 0 && it.height > 0 }
    }

    override fun gestureTransform(index: Int, displayX: Float, displayY: Float): Matrix? {
        val key = keys.getOrNull(index) ?: return null
        // Sumire already subtracts the child rotation. Only compensate for any difference
        // between the visual angle and the input angle, about this pointer's DOWN position.
        val rotation = labelRotation(key) - if (settings.skewFlickEnabled) key.angleDeg else 0f
        if (rotation == 0f && key.flickScale == 1f) return null
        return Matrix().apply {
            setRotate(rotation, displayX, displayY)
            postScale(1f / key.flickScale, 1f / key.flickScale, displayX, displayY)
        }
    }

    override fun draw(view: FlickKeyboardView, canvas: Canvas) {
        val field = renderer ?: AdaptiveKeyboardRenderer(view.context).also { renderer = it }
        field.drawKeyboard(
            canvas, view.width, view.height, view.resources.displayMetrics.density, keys, TENKEY, settings,
            theme, isKeyPressed = { view.getChildAt(it)?.isPressed == true }
        )
    }

    override fun release() {
        renderer?.release()
        renderer = null
    }
}
