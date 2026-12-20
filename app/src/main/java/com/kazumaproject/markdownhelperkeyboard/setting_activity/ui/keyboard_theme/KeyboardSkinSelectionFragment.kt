package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.kazumaproject.markdownhelperkeyboard.ime_service.image_effect.SkinFlowSettings
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.textview.MaterialTextView
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.InkThemePreferences
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class KeyboardSkinSelectionFragment : Fragment(R.layout.fragment_keyboard_skin_selection) {
    @Inject lateinit var appPreference: AppPreference

    private val landscape get() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val list = view.findViewById<RecyclerView>(R.id.keyboard_theme_list)
        list.layoutManager = GridLayoutManager(requireContext(), if (!landscape && resources.configuration.screenWidthDp >= 600) 2 else 1)
        list.adapter = ThemeAdapter()
        view.findViewById<View>(R.id.keyboard_theme_preview_note).visibility = if (landscape) View.GONE else View.VISIBLE
    }

    override fun onDestroyView() {
        view?.findViewById<RecyclerView>(R.id.keyboard_theme_list)?.adapter = null
        super.onDestroyView()
    }

    private inner class ThemeAdapter : RecyclerView.Adapter<ThemeHolder>() {
        private val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        private var inkPreviewHeight = 0

        private fun refreshSelection(previous: KeyboardSkinId, position: Int) {
            val old = KeyboardThemeCatalog.options.indexOf(KeyboardThemeCatalog.find(previous))
            if (old != position) notifyItemChanged(old)
            notifyItemChanged(position)
        }

        override fun getItemCount() = KeyboardThemeCatalog.options.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ThemeHolder {
            val card = MaterialCardView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(8), dp(6), dp(8), dp(6)) }
                radius = dp(18).toFloat()
                cardElevation = 0f
                isClickable = true
                isFocusable = true
            }
            val content = LinearLayout(parent.context).apply {
                orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(14), dp(14), dp(14))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            card.addView(content)
            return ThemeHolder(card, content)
        }

        override fun onBindViewHolder(holder: ThemeHolder, position: Int) {
            val option = KeyboardThemeCatalog.options[position]
            val current = appPreference.keyboardSkin
            val id = if (option.id.isInk) InkThemePreferences.preset(prefs, current) else option.id
            val selected = current == id
            val context = holder.card.context
            holder.content.removeAllViews()
            val preview = KeyboardThemePreviewView(context, id)
            // While the current layout reloads, keep the Ink card at its measured height.
            if (id.isInk) preview.minimumHeight = inkPreviewHeight
            holder.content.addView(preview, LinearLayout.LayoutParams(
                if (landscape) dp(200) else ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val details = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                if (landscape) setPadding(dp(18), 0, 0, 0)
            }
            holder.content.addView(details, if (landscape)
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            fun label(text: String, size: Float): TextView = MaterialTextView(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                this.text = text
                textSize = size
                setPadding(0, dp(8), 0, 0)
            }
            val title = if (id.isInk) getString(R.string.keyboard_skin_ink_preset, getString(id.inkPresetTitle))
                else getString(option.titleRes)
            details.addView(label(title, 18f))
            details.addView(label(getString(option.descriptionRes), 14f))
            details.addView(label("✓ ${getString(R.string.keyboard_skin_selected)}", 14f).apply {
                visibility = if (selected) View.VISIBLE else View.INVISIBLE
                setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
            })
            if (option.id.hasFlow || option.id.isKeyGesture) {
                details.addView(MaterialButton(context).apply {
                    setText(if (id.isInk) R.string.keyboard_skin_ink_settings else R.string.flow_effects)
                    contentDescription = "$title $text"
                    setOnClickListener {
                        if (id.isInk) {
                            showInkThemeDialog(context, id) { settings, palette ->
                                val previous = appPreference.keyboardSkin
                                inkPreviewHeight = preview.height
                                InkThemePreferences.apply(prefs, settings, palette)
                                refreshSelection(previous, position)
                            }
                        } else showFlowSettings(context, option)
                    }
                })
            }
            holder.card.strokeWidth = dp(if (selected) 2 else 1)
            holder.card.strokeColor = MaterialColors.getColor(holder.card,
                if (selected) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOutline)
            holder.card.isSelected = selected
            holder.card.contentDescription = "${getString(option.titleRes)}。${getString(option.descriptionRes)}"
            ViewCompat.setStateDescription(holder.card, if (selected) getString(R.string.keyboard_skin_selected) else null)
            holder.card.setOnClickListener {
                val previous = appPreference.keyboardSkin
                if (previous != id) {
                    if (id.isInk) inkPreviewHeight = preview.height
                    appPreference.keyboardSkin = id
                    refreshSelection(previous, position)
                }
            }
        }
    }

    private class ThemeHolder(val card: MaterialCardView, val content: LinearLayout) : RecyclerView.ViewHolder(card)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}

internal fun showFlowSettings(context: Context, option: KeyboardThemeOption): AlertDialog {
    val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    val settings = SkinFlowSettings.read(prefs, option.id)
    val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.dpToPx(24), context.dpToPx(8), context.dpToPx(24), context.dpToPx(8))
    }
    val (switchLabel, motions) = when (option.id) {
        KeyboardSkinId.SUMIRE_BLOOM -> R.string.flow_show_petals to
            intArrayOf(R.string.flow_scatter, R.string.flow_twirl, R.string.flow_bloom)
        KeyboardSkinId.FIREFLY_NIGHT -> R.string.flow_show_fireflies to
            intArrayOf(R.string.flow_drift, R.string.flow_orbit, R.string.flow_pulse)
        KeyboardSkinId.RAMUNE_GUMMY -> R.string.flow_show_bubbles to
            intArrayOf(R.string.flow_float, R.string.flow_swirl, R.string.flow_pop)
        KeyboardSkinId.ISSEN -> R.string.flow_show_slashes to null
        KeyboardSkinId.HIKIAME -> R.string.flow_show_candy to null
        else -> error("Unsupported theme ${option.id}")
    }
    val showEffects = MaterialSwitch(context).apply {
        setText(switchLabel)
        isChecked = settings.enabled
        minimumHeight = context.dpToPx(48)
    }
    panel.addView(showEffects, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    panel.addView(MaterialTextView(context).apply {
        setText(when (option.id) {
            KeyboardSkinId.RAMUNE_GUMMY -> R.string.flow_keep_gummy_bounce
            KeyboardSkinId.ISSEN -> R.string.keyboard_skin_issen_strength
            KeyboardSkinId.HIKIAME -> R.string.keyboard_skin_hikiame_strength
            else -> R.string.flow_keep_key_feedback
        })
        setPadding(0, 0, 0, context.dpToPx(12))
    })
    fun choices(label: Int, index: Int, vararg values: Int): Spinner {
        val field = Spinner(context).apply {
            id = View.generateViewId()
            minimumHeight = context.dpToPx(48)
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item,
                values.map { context.getString(it) })
            setSelection(index)
        }
        panel.addView(MaterialTextView(context).apply { setText(label); labelFor = field.id })
        panel.addView(field, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return field
    }
    val motion = motions?.let { choices(R.string.flow_motion, settings.motion, *it) }
    val strength = choices(R.string.flow_strength, settings.strength, R.string.flow_low,
        R.string.flow_medium, R.string.flow_high)
    fun updateChoices() {
        motion?.isEnabled = showEffects.isChecked
        strength.isEnabled = showEffects.isChecked ||
            option.id == KeyboardSkinId.RAMUNE_GUMMY || option.id == KeyboardSkinId.HIKIAME
    }
    showEffects.setOnCheckedChangeListener { _, _ -> updateChoices() }
    updateChoices()
    return MaterialAlertDialogBuilder(context)
        .setTitle(option.titleRes)
        .setView(android.widget.ScrollView(context).apply { addView(panel) })
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            settings.copy(
                showMotifs = showEffects.isChecked,
                motion = motion?.selectedItemPosition ?: settings.motion,
                strength = strength.selectedItemPosition,
            ).save(prefs)
        }.show()
}
