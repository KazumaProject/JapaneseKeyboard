package com.kazumaproject.markdownhelperkeyboard.util

import android.app.Dialog
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference

/**
 * Automatically dismisses this [Dialog] when [lifecycleOwner] reaches [Lifecycle.Event.ON_DESTROY]
 * (e.g. a Fragment's `viewLifecycleOwner` in `onDestroyView`), preventing `WindowLeaked` errors
 * and Activity/Fragment/Bitmap retention without clobbering existing dismiss listeners.
 */
internal fun <T : Dialog> T.dismissOnDestroy(lifecycleOwner: LifecycleOwner?): T {
    val owner = lifecycleOwner ?: return this
    val lifecycle = owner.lifecycle
    if (lifecycle.currentState == Lifecycle.State.DESTROYED) {
        if (isShowing) runCatching { dismiss() }
        return this
    }
    val dialogRef = WeakReference(this)
    val observer = object : LifecycleEventObserver {
        override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
            if (event == Lifecycle.Event.ON_DESTROY) {
                lifecycle.removeObserver(this)
                dialogRef.get()?.let { dialog ->
                    if (dialog.isShowing) runCatching { dialog.dismiss() }
                }
            }
        }
    }
    lifecycle.addObserver(observer)
    return this
}

/**
 * Automatically dismisses this [Dialog] when [view] is detached from its window, preventing
 * `WindowLeaked` errors from custom views that host dialogs.
 */
internal fun <T : Dialog> T.dismissOnDetach(view: View): T {
    if (!view.isAttachedToWindow) {
        if (isShowing) runCatching { dismiss() }
        return this
    }
    val dialogRef = WeakReference(this)
    val listener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit

        override fun onViewDetachedFromWindow(v: View) {
            v.removeOnAttachStateChangeListener(this)
            dialogRef.get()?.let { dialog ->
                if (dialog.isShowing) runCatching { dialog.dismiss() }
            }
        }
    }
    view.addOnAttachStateChangeListener(listener)
    return this
}
