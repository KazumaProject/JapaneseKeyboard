package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.kazumaproject.markdownhelperkeyboard.R
import java.lang.ref.WeakReference

/**
 * Preference row hosting [DeleteLongPressPreviewView] so users can visually compare and select
 * between classic repeat delete and the new long-press scrubber directly in Settings.
 */
class DeleteLongPressPreviewPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : Preference(context, attrs, defStyleAttr) {

    private var previewViewRef: WeakReference<DeleteLongPressPreviewView>? = null
    private var useScrubberSelected: Boolean = false
    var onModeSelected: ((useScrubber: Boolean) -> Unit)? = null

    init {
        layoutResource = R.layout.preference_delete_long_press_preview
        isSelectable = false
        isPersistent = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val preview = holder.findViewById(R.id.delete_long_press_preview_view) as? DeleteLongPressPreviewView
            ?: return
        previewViewRef = WeakReference(preview)
        preview.setSelectedMode(useScrubberSelected)
        preview.onModeSelected = { useScrubber ->
            onModeSelected?.invoke(useScrubber)
        }
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = true
    }

    fun setSelectedMode(useScrubber: Boolean) {
        useScrubberSelected = useScrubber
        previewViewRef?.get()?.setSelectedMode(useScrubber)
    }

    fun clearPreviewReference() {
        previewViewRef?.get()?.onModeSelected = null
        previewViewRef = null
        onModeSelected = null
    }
}
