package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.SharedPreferences

/** A pending preference write can keep a snapshot of its listeners after unregistration. */
internal class ImePreferenceListener(
    onChange: (SharedPreferences, String?) -> Unit,
) : SharedPreferences.OnSharedPreferenceChangeListener {
    private var callback: ((SharedPreferences, String?) -> Unit)? = onChange

    override fun onSharedPreferenceChanged(preferences: SharedPreferences, key: String?) {
        callback?.invoke(preferences, key)
    }

    fun dispose(preferences: SharedPreferences) {
        callback = null
        preferences.unregisterOnSharedPreferenceChangeListener(this)
    }
}
