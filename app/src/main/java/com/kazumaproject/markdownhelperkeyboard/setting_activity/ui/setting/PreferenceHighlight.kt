package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.view.View
import android.graphics.drawable.ColorDrawable
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroupAdapter
import com.google.android.material.color.MaterialColors

internal fun PreferenceFragmentCompat.expandHighlightedPreferenceAncestors() {
    val targetKey = arguments?.getString(CommonPreferenceFragment.ARG_HIGHLIGHT_PREFERENCE_KEY)
        ?.takeIf { it.isNotBlank() }
        ?: arguments?.getString(LegacyPreferenceResultFilter.ARG_LEGACY_SEARCH_TARGET_KEY)
        ?: return
    val visited = mutableSetOf<String>()
    var key: String? = targetKey
    while (key != null && visited.add(key)) {
        val target = findPreference<Preference>(key)
        if (target is CollapsiblePreferenceCategory) target.setExpanded(true, persist = false)
        var parent = target?.parent
        while (parent != null) {
            if (parent is CollapsiblePreferenceCategory) parent.setExpanded(true, persist = false)
            parent = parent.parent
        }
        key = target?.dependency
    }
}

internal fun PreferenceFragmentCompat.scrollToHighlightedPreferenceAfterLayout(view: View) {
    arguments
        ?.getString(CommonPreferenceFragment.ARG_HIGHLIGHT_PREFERENCE_KEY)
        ?.takeIf { it.isNotBlank() }
        ?.let { preferenceKey ->
            var listRef: View? = null
            var listRunnable: Runnable? = null
            var itemRef: View? = null
            var itemRunnable: Runnable? = null
            var activeHighlight: ColorDrawable? = null

            val cleanup = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit

                override fun onViewDetachedFromWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    listRunnable?.let { listRef?.removeCallbacks(it) }
                    itemRunnable?.let { itemRef?.removeCallbacks(it) }
                    activeHighlight?.let { hl -> itemRef?.overlay?.remove(hl) }
                    listRef = null
                    listRunnable = null
                    itemRef = null
                    itemRunnable = null
                    activeHighlight = null
                }
            }
            view.addOnAttachStateChangeListener(cleanup)

            val postAction = Runnable {
                if (this.view !== view || !view.isAttachedToWindow) return@Runnable
                runCatching {
                    scrollToPreference(preferenceKey)
                    val list = listView
                    listRef = list
                    val delayedHighlight = Runnable {
                        if (this.view !== view || !view.isAttachedToWindow) return@Runnable
                        val adapter = list.adapter as? PreferenceGroupAdapter ?: return@Runnable
                        val position = adapter.getPreferenceAdapterPosition(preferenceKey)
                        val item = list.findViewHolderForAdapterPosition(position)?.itemView ?: return@Runnable
                        val color = MaterialColors.getColor(item, androidx.appcompat.R.attr.colorPrimary, 0xff6688aa.toInt())
                        val highlight = ColorDrawable(color).apply { alpha = 48; setBounds(0, 0, item.width, item.height) }
                        item.overlay.add(highlight)
                        itemRef = item
                        activeHighlight = highlight
                        val clearHighlight = Runnable {
                            item.overlay.remove(highlight)
                            if (activeHighlight === highlight) {
                                activeHighlight = null
                                itemRef = null
                                itemRunnable = null
                            }
                            view.removeOnAttachStateChangeListener(cleanup)
                        }
                        itemRunnable = clearHighlight
                        item.postDelayed(clearHighlight, 1600)
                    }
                    listRunnable = delayedHighlight
                    list.postDelayed(delayedHighlight, 180)
                }
            }
            view.post(postAction)
        }
}
