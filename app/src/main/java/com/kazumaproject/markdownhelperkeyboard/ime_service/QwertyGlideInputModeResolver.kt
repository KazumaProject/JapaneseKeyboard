package com.kazumaproject.markdownhelperkeyboard.ime_service

object QwertyGlideInputModeResolver {
    fun resolve(
        qwertyGlideInputPreference: Boolean,
        isQwertySurfaceActive: Boolean,
        currentQwertyRomajiModeForSession: Boolean,
        qwertyRomajiGlideInputPreference: Boolean = false,
    ): Boolean {
        if (!isQwertySurfaceActive) return false
        return if (currentQwertyRomajiModeForSession) {
            qwertyRomajiGlideInputPreference
        } else {
            qwertyGlideInputPreference
        }
    }
}
