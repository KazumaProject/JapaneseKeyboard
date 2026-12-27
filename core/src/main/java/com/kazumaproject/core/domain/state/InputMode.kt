package com.kazumaproject.core.domain.state

import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.key.KeyInfo
import com.kazumaproject.core.domain.key.KeyMap

sealed class InputMode {
    data object ModeJapanese : InputMode()
    data object ModeEnglish : InputMode()
    data object ModeNumber : InputMode()

    fun nextTenKeyMode(
        useThreeStateKeyboard: Boolean,
        numberReturnTarget: TwoStateNumberReturnTarget,
    ): InputMode = when (this) {
        ModeJapanese -> ModeEnglish
        ModeEnglish -> if (useThreeStateKeyboard) ModeNumber else ModeJapanese
        ModeNumber -> if (useThreeStateKeyboard) ModeJapanese else numberReturnTarget.toInputMode()
    }

    fun InputMode.next(keyMap: KeyMap, key: Key, isGojuon: Boolean): KeyInfo {
        return when (this) {
            ModeJapanese -> {
                keyMap.getKeyInfoJapanese(key, isGojuon)
            }

            ModeEnglish -> {
                keyMap.getKeyInfoEnglish(key, isGojuon)
            }

            ModeNumber -> {
                keyMap.getKeyInfoNumber(key, isGojuon)
            }
        }
    }
}