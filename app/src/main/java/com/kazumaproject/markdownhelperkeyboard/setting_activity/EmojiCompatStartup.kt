package com.kazumaproject.markdownhelperkeyboard.setting_activity

import androidx.emoji2.text.EmojiCompat
import timber.log.Timber

/**
 * Starts EmojiCompat metadata loading during process startup so IME-first launches
 * do not remain in [EmojiCompat.LOAD_STATE_DEFAULT] until an Activity resumes.
 */
internal object EmojiCompatStartup {
    fun startLoadIfNeeded(): Boolean {
        if (!EmojiCompat.isConfigured()) return false
        return startLoadIfNeeded(EmojiCompat.get())
    }

    internal fun startLoadIfNeeded(emojiCompat: EmojiCompat): Boolean {
        if (emojiCompat.loadState != EmojiCompat.LOAD_STATE_DEFAULT) return false
        return try {
            emojiCompat.load()
            true
        } catch (e: IllegalStateException) {
            Timber.d(e, "Skipping manual EmojiCompat load; current config is not manual")
            false
        }
    }
}
