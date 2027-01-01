package com.kazumaproject.core.domain.state

sealed class TenKeyQWERTYMode {
    data object Default : TenKeyQWERTYMode()
    data object AdaptiveTenKey : TenKeyQWERTYMode()
    data object AdaptiveQwerty : TenKeyQWERTYMode()
    data object Morse : TenKeyQWERTYMode()
    data object Gojuon : TenKeyQWERTYMode()
    data object TenKeyQWERTY : TenKeyQWERTYMode()
    data object TenKeyQWERTYRomaji : TenKeyQWERTYMode()
    data object TenKeyQWERTYModeless : TenKeyQWERTYMode()
    data object Sumire : TenKeyQWERTYMode()
    data object Custom : TenKeyQWERTYMode()
    data object Number : TenKeyQWERTYMode()
    data object Voice : TenKeyQWERTYMode()
}
