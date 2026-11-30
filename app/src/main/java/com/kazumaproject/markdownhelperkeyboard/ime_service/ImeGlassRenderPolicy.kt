package com.kazumaproject.markdownhelperkeyboard.ime_service

internal object ImeGlassRenderPolicy {
    private const val SYSTEM_BLUR_MIN_API = 31
    private const val SYSTEM_BLUR_MAX_API = 36
    const val SYSTEM_BLUR_RADIUS = 50

    fun backgroundAlpha(glassEnabled: Boolean, preferredAlpha: Int): Int? =
        if (glassEnabled) preferredAlpha.coerceIn(0, 255) else null

    fun windowBlurRadius(
        sdkInt: Int,
        glassEnabled: Boolean,
        floatingMode: Boolean,
        physicalKeyboardEnabled: Boolean,
        hardwareKeyboardConnected: Boolean,
        crossWindowBlurEnabled: Boolean,
    ): Int {
        // Keep the existing compatibility limit for system blur. Surface opacity is independent.
        val canBlur = sdkInt in SYSTEM_BLUR_MIN_API..SYSTEM_BLUR_MAX_API && crossWindowBlurEnabled
        return if (glassEnabled && canBlur && !floatingMode &&
            !physicalKeyboardEnabled && !hardwareKeyboardConnected
        ) SYSTEM_BLUR_RADIUS else 0
    }
}
