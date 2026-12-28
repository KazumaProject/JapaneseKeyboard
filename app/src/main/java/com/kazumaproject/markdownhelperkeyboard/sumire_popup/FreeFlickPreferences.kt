package com.kazumaproject.markdownhelperkeyboard.sumire_popup

import android.content.Context
import androidx.preference.PreferenceManager
import com.kazumaproject.custom_keyboard.data.PopupMapInputOptions
import com.kazumaproject.custom_keyboard.data.PopupMapPresentation
import com.kazumaproject.custom_keyboard.data.PopupTapSizeMode
import com.kazumaproject.custom_keyboard.data.PopupTapArea

object FreeFlickPreferences {
    const val PREFIX = "sumire_free_flick_"
    const val NEAREST = PREFIX + "nearest"
    const val TEXT = PREFIX + "nearest_text"
    const val SWITCH = PREFIX + "nearest_switch"
    const val BACK = PREFIX + "nearest_back"
    const val PRESENTATION = PREFIX + "presentation"
    const val TAP_SIZE = PREFIX + "tap_size"
    const val CUSTOM_TAP_SIZE = "custom_free_flick_tap_size"
    enum class Scope { SUMIRE, CUSTOM }
    fun tapArea(context: Context, keyWidth: Float, keyHeight: Float): PopupTapArea = PopupTapArea.resolve(
        read(context).tapSizeMode, keyWidth, keyHeight, gestureConfig(context).flickThresholdPx)
    fun gestureConfig(context: Context): com.kazumaproject.core.domain.flick.GestureSessionConfig {
        val p=com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
        val sensitivity=p.flick_sensitivity_preference ?: 100
        return com.kazumaproject.core.domain.flick.GestureSessionConfig(0L,sensitivity,
            com.kazumaproject.core.domain.flick.FlickGestureMath.thresholdPxForSensitivity(sensitivity,
                android.view.ViewConfiguration.get(context).scaledTouchSlop,1.5f,3.5f,4.25f),
            (p.long_press_timeout_preference ?: 300).toLong().coerceIn(100L,2000L),
            com.kazumaproject.core.domain.flick.FlickThresholdShape.fromPreferenceValue(p.flick_threshold_shape_preference),
            flickGestureProfile=p.flickGestureProfile,
            showFlickPopup=p.sumire_show_flick_popup_preference,
            showLongPressPopup=p.sumire_show_long_press_popup_preference)
    }
    fun read(context: Context, scope: Scope = Scope.SUMIRE): PopupMapInputOptions {
        val preferences=PreferenceManager.getDefaultSharedPreferences(context)
        val tapSize = when (scope) {
            Scope.SUMIRE -> preferences.getString(TAP_SIZE, PopupTapSizeMode.FLICK_SENSITIVITY.preferenceValue)
            Scope.CUSTOM -> preferences.getString(CUSTOM_TAP_SIZE, null)
        }
        return PopupMapInputOptions(
            preferences.getBoolean(NEAREST,true),preferences.getBoolean(TEXT,true),
            preferences.getBoolean(SWITCH,false),preferences.getBoolean(BACK,false),
            PopupMapPresentation.fromPreference(preferences.getString(PRESENTATION,null)),
            PopupTapSizeMode.fromPreference(tapSize)
        )
    }
}
