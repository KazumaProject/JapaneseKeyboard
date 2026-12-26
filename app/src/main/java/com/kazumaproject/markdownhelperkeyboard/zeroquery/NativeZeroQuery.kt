package com.kazumaproject.markdownhelperkeyboard.zeroquery

import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge

internal object NativeZeroQuery {
    fun lookup(context: ZeroQueryContext, includeParticles: Boolean): Array<String>? {
        if (!ConverterNativeBridge.isAvailable) return null
        return nativeLookup(
            context.key, context.previous, context.categoryHint, context.rightId, includeParticles,
        )
    }

    private external fun nativeLookup(
        key: String,
        previous: String?,
        categoryHint: Int,
        rightId: Int,
        includeParticles: Boolean,
    ): Array<String>?
}
