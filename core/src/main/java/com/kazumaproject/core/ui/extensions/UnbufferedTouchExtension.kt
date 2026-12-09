package com.kazumaproject.core.ui.extensions

import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View

/**
 * Disables Android VSync MotionEvent batching so flick / two-stage flick / glide / rollover
 * touches arrive immediately when reported by the touch digitizer.
 */
fun View.enableUnbufferedPointerDispatch() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isAttachedToWindow) {
        requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER)
    }
}

/** Pre-API 30 fallback: request unbuffered dispatch on each ACTION_DOWN gesture stream. */
fun View.enableUnbufferedDispatchForDown(event: MotionEvent) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
        event.actionMasked == MotionEvent.ACTION_DOWN &&
        isAttachedToWindow
    ) {
        requestUnbufferedDispatch(event)
    }
}
