package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.View
import android.view.ViewStub
import androidx.media3.ui.PlayerView
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.gojuon_keyboard.GojuonKeyboardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.gemma.handwriting.GemmaHandwritingKeyboardView
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.CinematicWaveEffectView
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.LiquidRippleEffectView
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.LuminousBlobEffectView
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.SprayPaintEffectView
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.SuminagashiInkView
import com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input.VoiceKeyboardView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView
import com.kazumaproject.morse_keyboard.MorseKeyboardView
import com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView
import com.kazumaproject.symbol_keyboard.CustomSymbolKeyboardView
import com.kazumaproject.tenkey.TenKey

/**
 * Per-root cache and initialization tracker for [ViewStub]-backed views inside [MainLayoutBinding].
 *
 * Stored via [View.setTag] on [MainLayoutBinding.getRoot] so it is automatically discarded
 * whenever `setupKeyboardView()` creates a fresh [MainLayoutBinding] (no stale flags or leaks).
 */
internal class MainLayoutLazyHolder {
    var keyboardView: TenKey? = null
    var qwertyView: QWERTYKeyboardView? = null
    var gojuonView: GojuonKeyboardView? = null
    var morseView: MorseKeyboardView? = null
    var adaptiveTenKeyView: AdaptiveTenKeyView? = null
    var adaptiveQwertyView: AdaptiveQwertyView? = null
    var voiceView: VoiceKeyboardView? = null
    var customLayoutDefault: FlickKeyboardView? = null
    var gemmaHandwritingKeyboard: GemmaHandwritingKeyboardView? = null
    var keyboardSymbolView: CustomSymbolKeyboardView? = null
    var shortcutIntegratedPanel: com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.ShortcutIntegratedPanelView? = null
    var keyboardBackgroundVideo: PlayerView? = null
    var suminagashiInkView: SuminagashiInkView? = null
    var liquidRippleEffectView: LiquidRippleEffectView? = null
    var sprayPaintEffectView: SprayPaintEffectView? = null
    var luminousBlobEffectView: LuminousBlobEffectView? = null
    var cinematicWaveEffectView: CinematicWaveEffectView? = null

    var tenKeyInitialized: Boolean = false
    var qwertyInitialized: Boolean = false
    var gojuonInitialized: Boolean = false
    var customInitialized: Boolean = false
    var gemmaHandwritingInitialized: Boolean = false
    var symbolKeyboardInitialized: Boolean = false
    var shortcutIntegratedPanelInitialized: Boolean = false
}

internal fun MainLayoutBinding.lazyHolderOrNull(): MainLayoutLazyHolder? {
    val rootView: View = try {
        root
    } catch (_: Throwable) {
        return null
    } ?: return null
    val existing = rootView.getTag(R.id.main_layout_lazy_holder) as? MainLayoutLazyHolder
    if (existing != null) return existing
    return MainLayoutLazyHolder().also {
        rootView.setTag(R.id.main_layout_lazy_holder, it)
    }
}

private inline fun <reified T : View> MainLayoutBinding.findInflated(
    cached: T?,
    inflatedId: Int,
    crossinline store: (MainLayoutLazyHolder, T) -> Unit,
): T? {
    if (cached != null) return cached
    val holder = lazyHolderOrNull() ?: return null
    val found = root.findViewById<View>(inflatedId) as? T ?: return null
    store(holder, found)
    return found
}

private inline fun <reified T : View> MainLayoutBinding.inflateStub(
    stub: ViewStub?,
    cached: T?,
    inflatedId: Int,
    crossinline store: (MainLayoutLazyHolder, T) -> Unit,
): T {
    cached?.let { return it }
    val holder = lazyHolderOrNull()
    val existing = root?.findViewById<View>(inflatedId) as? T
    if (existing != null) {
        if (holder != null) store(holder, existing)
        return existing
    }
    val targetStub = stub
        ?: throw IllegalStateException("ViewStub is null and inflated view $inflatedId not found")
    val inflated = if (targetStub.parent != null) {
        targetStub.inflate() as T
    } else {
        root.findViewById<View>(inflatedId) as T
    }
    if (holder != null) store(holder, inflated)
    return inflated
}

// --- Non-inflating getters (never trigger ViewStub inflation) ---

internal val MainLayoutBinding.keyboardViewOrNull: TenKey?
    get() = findInflated(lazyHolderOrNull()?.keyboardView, R.id.keyboard_view) { h, v -> h.keyboardView = v }

internal val MainLayoutBinding.qwertyViewOrNull: QWERTYKeyboardView?
    get() = findInflated(lazyHolderOrNull()?.qwertyView, R.id.qwerty_view) { h, v -> h.qwertyView = v }

internal val MainLayoutBinding.gojuonViewOrNull: GojuonKeyboardView?
    get() = findInflated(lazyHolderOrNull()?.gojuonView, R.id.gojuon_view) { h, v -> h.gojuonView = v }

internal val MainLayoutBinding.morseViewOrNull: MorseKeyboardView?
    get() = findInflated(lazyHolderOrNull()?.morseView, R.id.morse_view) { h, v -> h.morseView = v }

internal val MainLayoutBinding.adaptiveTenKeyViewOrNull: AdaptiveTenKeyView?
    get() = findInflated(lazyHolderOrNull()?.adaptiveTenKeyView, R.id.adaptive_tenkey_view) { h, v -> h.adaptiveTenKeyView = v }

internal val MainLayoutBinding.adaptiveQwertyViewOrNull: AdaptiveQwertyView?
    get() = findInflated(lazyHolderOrNull()?.adaptiveQwertyView, R.id.adaptive_qwerty_view) { h, v -> h.adaptiveQwertyView = v }

internal val MainLayoutBinding.voiceViewOrNull: VoiceKeyboardView?
    get() = findInflated(lazyHolderOrNull()?.voiceView, R.id.voice_view) { h, v -> h.voiceView = v }

internal val MainLayoutBinding.customLayoutDefaultOrNull: FlickKeyboardView?
    get() = findInflated(lazyHolderOrNull()?.customLayoutDefault, R.id.custom_layout_default) { h, v -> h.customLayoutDefault = v }

internal val MainLayoutBinding.gemmaHandwritingKeyboardOrNull: GemmaHandwritingKeyboardView?
    get() = findInflated(lazyHolderOrNull()?.gemmaHandwritingKeyboard, R.id.gemma_handwriting_keyboard) { h, v -> h.gemmaHandwritingKeyboard = v }

internal val MainLayoutBinding.keyboardSymbolViewOrNull: CustomSymbolKeyboardView?
    get() = findInflated(lazyHolderOrNull()?.keyboardSymbolView, R.id.keyboard_symbol_view) { h, v -> h.keyboardSymbolView = v }

internal val MainLayoutBinding.shortcutIntegratedPanelOrNull: com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.ShortcutIntegratedPanelView?
    get() = findInflated(lazyHolderOrNull()?.shortcutIntegratedPanel, R.id.shortcut_integrated_panel) { h, v -> h.shortcutIntegratedPanel = v }

internal val MainLayoutBinding.keyboardBackgroundVideoOrNull: PlayerView?
    get() = findInflated(lazyHolderOrNull()?.keyboardBackgroundVideo, R.id.keyboard_background_video) { h, v -> h.keyboardBackgroundVideo = v }

internal val MainLayoutBinding.suminagashiInkViewOrNull: SuminagashiInkView?
    get() = findInflated(lazyHolderOrNull()?.suminagashiInkView, R.id.suminagashi_ink_view) { h, v -> h.suminagashiInkView = v }

internal val MainLayoutBinding.liquidRippleEffectViewOrNull: LiquidRippleEffectView?
    get() = findInflated(lazyHolderOrNull()?.liquidRippleEffectView, R.id.liquid_ripple_effect_view) { h, v -> h.liquidRippleEffectView = v }

internal val MainLayoutBinding.sprayPaintEffectViewOrNull: SprayPaintEffectView?
    get() = findInflated(lazyHolderOrNull()?.sprayPaintEffectView, R.id.spray_paint_effect_view) { h, v -> h.sprayPaintEffectView = v }

internal val MainLayoutBinding.luminousBlobEffectViewOrNull: LuminousBlobEffectView?
    get() = findInflated(lazyHolderOrNull()?.luminousBlobEffectView, R.id.luminous_blob_effect_view) { h, v -> h.luminousBlobEffectView = v }

internal val MainLayoutBinding.cinematicWaveEffectViewOrNull: CinematicWaveEffectView?
    get() = findInflated(lazyHolderOrNull()?.cinematicWaveEffectView, R.id.cinematic_wave_effect_view) { h, v -> h.cinematicWaveEffectView = v }

// --- On-demand inflating helpers ---

internal fun MainLayoutBinding.inflateKeyboardView(): TenKey =
    inflateStub(keyboardViewStub, lazyHolderOrNull()?.keyboardView, R.id.keyboard_view) { h, v -> h.keyboardView = v }

internal fun MainLayoutBinding.inflateQwertyView(): QWERTYKeyboardView =
    inflateStub(qwertyViewStub, lazyHolderOrNull()?.qwertyView, R.id.qwerty_view) { h, v -> h.qwertyView = v }

internal fun MainLayoutBinding.inflateGojuonView(): GojuonKeyboardView =
    inflateStub(gojuonViewStub, lazyHolderOrNull()?.gojuonView, R.id.gojuon_view) { h, v -> h.gojuonView = v }

internal fun MainLayoutBinding.inflateMorseView(): MorseKeyboardView =
    inflateStub(morseViewStub, lazyHolderOrNull()?.morseView, R.id.morse_view) { h, v -> h.morseView = v }

internal fun MainLayoutBinding.inflateAdaptiveTenKeyView(): AdaptiveTenKeyView =
    inflateStub(adaptiveTenkeyViewStub, lazyHolderOrNull()?.adaptiveTenKeyView, R.id.adaptive_tenkey_view) { h, v -> h.adaptiveTenKeyView = v }

internal fun MainLayoutBinding.inflateAdaptiveQwertyView(): AdaptiveQwertyView =
    inflateStub(adaptiveQwertyViewStub, lazyHolderOrNull()?.adaptiveQwertyView, R.id.adaptive_qwerty_view) { h, v -> h.adaptiveQwertyView = v }

internal fun MainLayoutBinding.inflateVoiceView(): VoiceKeyboardView =
    inflateStub(voiceViewStub, lazyHolderOrNull()?.voiceView, R.id.voice_view) { h, v -> h.voiceView = v }

internal fun MainLayoutBinding.inflateCustomLayoutDefault(): FlickKeyboardView =
    inflateStub(customLayoutDefaultStub, lazyHolderOrNull()?.customLayoutDefault, R.id.custom_layout_default) { h, v -> h.customLayoutDefault = v }

internal fun MainLayoutBinding.inflateGemmaHandwritingKeyboard(): GemmaHandwritingKeyboardView =
    inflateStub(gemmaHandwritingKeyboardStub, lazyHolderOrNull()?.gemmaHandwritingKeyboard, R.id.gemma_handwriting_keyboard) { h, v -> h.gemmaHandwritingKeyboard = v }

internal fun MainLayoutBinding.inflateKeyboardSymbolView(): CustomSymbolKeyboardView =
    inflateStub(keyboardSymbolViewStub, lazyHolderOrNull()?.keyboardSymbolView, R.id.keyboard_symbol_view) { h, v -> h.keyboardSymbolView = v }

internal fun MainLayoutBinding.inflateShortcutIntegratedPanel(): com.kazumaproject.markdownhelperkeyboard.ime_service.shortcut_panel.ShortcutIntegratedPanelView =
    inflateStub(shortcutIntegratedPanelStub, lazyHolderOrNull()?.shortcutIntegratedPanel, R.id.shortcut_integrated_panel) { h, v -> h.shortcutIntegratedPanel = v }

internal fun MainLayoutBinding.inflateKeyboardBackgroundVideo(): PlayerView =
    inflateStub(keyboardBackgroundVideoStub, lazyHolderOrNull()?.keyboardBackgroundVideo, R.id.keyboard_background_video) { h, v -> h.keyboardBackgroundVideo = v }

internal fun MainLayoutBinding.inflateSuminagashiInkView(): SuminagashiInkView =
    inflateStub(suminagashiInkViewStub, lazyHolderOrNull()?.suminagashiInkView, R.id.suminagashi_ink_view) { h, v -> h.suminagashiInkView = v }

internal fun MainLayoutBinding.inflateLiquidRippleEffectView(): LiquidRippleEffectView =
    inflateStub(liquidRippleEffectViewStub, lazyHolderOrNull()?.liquidRippleEffectView, R.id.liquid_ripple_effect_view) { h, v -> h.liquidRippleEffectView = v }

internal fun MainLayoutBinding.inflateSprayPaintEffectView(): SprayPaintEffectView =
    inflateStub(sprayPaintEffectViewStub, lazyHolderOrNull()?.sprayPaintEffectView, R.id.spray_paint_effect_view) { h, v -> h.sprayPaintEffectView = v }

internal fun MainLayoutBinding.inflateLuminousBlobEffectView(): LuminousBlobEffectView =
    inflateStub(luminousBlobEffectViewStub, lazyHolderOrNull()?.luminousBlobEffectView, R.id.luminous_blob_effect_view) { h, v -> h.luminousBlobEffectView = v }

internal fun MainLayoutBinding.inflateCinematicWaveEffectView(): CinematicWaveEffectView =
    inflateStub(cinematicWaveEffectViewStub, lazyHolderOrNull()?.cinematicWaveEffectView, R.id.cinematic_wave_effect_view) { h, v -> h.cinematicWaveEffectView = v }

/**
 * Inflates a ViewStub inside a raw [R.layout.main_layout] root when callers use `findViewById`
 * directly without a [MainLayoutBinding] (e.g., debug host activities or UI tests).
 */
@Suppress("UNCHECKED_CAST")
fun <T : View> View.ensureMainLayoutStubInflated(stubId: Int, inflatedId: Int): T {
    (findViewById<View>(inflatedId) as? T)?.let { return it }
    val stub = findViewById<ViewStub>(stubId)
        ?: throw IllegalStateException("Neither view $inflatedId nor stub $stubId found")
    return stub.inflate() as T
}
