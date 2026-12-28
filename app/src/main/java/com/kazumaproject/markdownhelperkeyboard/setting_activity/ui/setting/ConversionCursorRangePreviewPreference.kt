package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.kazumaproject.markdownhelperkeyboard.R
import java.lang.ref.WeakReference

/**
 * Inline interactive preview preference placed directly beneath
 * `conversion_cursor_resize_range_preference` in Conversion Engine settings.
 *
 * Uses a [WeakReference] to the bound [ConversionCursorRangePreviewView] and clears callbacks on
 * detach / fragment view destruction so RecyclerView view holders can never leak.
 */
class ConversionCursorRangePreviewPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : Preference(context, attrs, defStyleAttr) {

    private var cursorResizeRangeEnabled: Boolean = false
    private var keepComposingTextOnConversion: Boolean = false
    private var bunsetsuCursorMoveTakesPriority: Boolean = false
    private var boundPreviewRef: WeakReference<ConversionCursorRangePreviewView>? = null

    var onTryRealKeyboard: (() -> Unit)? = null
        set(value) {
            field = value
            boundPreviewRef?.get()?.apply {
                showTryRealKeyboardButton = value != null
                onTryRealKeyboard = value
            }
        }

    init {
        layoutResource = R.layout.preference_conversion_cursor_range_preview
        isSelectable = false
        isPersistent = false
    }

    fun updateOptions(
        cursorResizeRangeEnabled: Boolean,
        keepComposingTextOnConversion: Boolean,
        bunsetsuCursorMoveTakesPriority: Boolean,
    ) {
        val changed = this.cursorResizeRangeEnabled != cursorResizeRangeEnabled ||
            this.keepComposingTextOnConversion != keepComposingTextOnConversion ||
            this.bunsetsuCursorMoveTakesPriority != bunsetsuCursorMoveTakesPriority
        this.cursorResizeRangeEnabled = cursorResizeRangeEnabled
        this.keepComposingTextOnConversion = keepComposingTextOnConversion
        this.bunsetsuCursorMoveTakesPriority = bunsetsuCursorMoveTakesPriority
        val view = boundPreviewRef?.get()
        if (view != null) {
            view.updateOptions(
                cursorResizeRangeEnabled = cursorResizeRangeEnabled,
                keepComposingTextOnConversion = keepComposingTextOnConversion,
                bunsetsuCursorMoveTakesPriority = bunsetsuCursorMoveTakesPriority,
            )
        } else if (changed) {
            notifyChanged()
        }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = true
        val preview = holder.findViewById(R.id.conversion_cursor_range_preview_view) as? ConversionCursorRangePreviewView
            ?: return
        boundPreviewRef = WeakReference(preview)
        preview.showOuterCardChrome = false
        preview.showTryRealKeyboardButton = onTryRealKeyboard != null
        preview.onTryRealKeyboard = onTryRealKeyboard
        preview.updateOptions(
            cursorResizeRangeEnabled = cursorResizeRangeEnabled,
            keepComposingTextOnConversion = keepComposingTextOnConversion,
            bunsetsuCursorMoveTakesPriority = bunsetsuCursorMoveTakesPriority,
        )
    }

    fun clearPreview() {
        boundPreviewRef?.get()?.clearCallbacks()
        boundPreviewRef = null
        onTryRealKeyboard = null
    }

    override fun onDetached() {
        clearPreview()
        super.onDetached()
    }

    companion object {
        const val KEY = "conversion_cursor_resize_range_preview"
    }
}
