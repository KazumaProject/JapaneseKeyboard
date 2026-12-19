package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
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
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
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
            val selected = appPreference.keyboardSkin == option.id
            val context = holder.card.context
            holder.content.removeAllViews()
            holder.content.addView(KeyboardThemePreviewView(context, option.id), LinearLayout.LayoutParams(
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
            details.addView(label(getString(option.titleRes), 18f))
            details.addView(label(getString(option.descriptionRes), 14f))
            details.addView(label("✓ ${getString(R.string.keyboard_skin_selected)}", 14f).apply {
                visibility = if (selected) View.VISIBLE else View.INVISIBLE
                setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
            })
            if (option.id.hasFlow) {
                details.addView(MaterialButton(context).apply {
                    setText(R.string.flow_effects)
                    contentDescription = "${getString(option.titleRes)} ${text}"
                    setOnClickListener { showFlowSettings(option) }
                })
            }
            holder.card.strokeWidth = dp(if (selected) 2 else 1)
            holder.card.strokeColor = MaterialColors.getColor(holder.card,
                if (selected) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOutline)
            holder.card.isSelected = selected
            holder.card.contentDescription = "${getString(option.titleRes)}。${getString(option.descriptionRes)}"
            ViewCompat.setStateDescription(holder.card, if (selected) getString(R.string.keyboard_skin_selected) else null)
            holder.card.setOnClickListener {
                val oldIndex = KeyboardThemeCatalog.options.indexOfFirst { it.id == appPreference.keyboardSkin }
                if (appPreference.keyboardSkin != option.id) {
                    appPreference.keyboardSkin = option.id
                    if (oldIndex >= 0) notifyItemChanged(oldIndex)
                    notifyItemChanged(position)
                }
            }
        }
    }

    private fun showFlowSettings(option: KeyboardThemeOption) {
        val context = requireContext()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val settings = SkinFlowSettings.read(prefs, option.id)
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        fun toggle(label: Int, checked: Boolean) = MaterialSwitch(context).apply {
            setText(label)
            isChecked = checked
            minimumHeight = dp(48)
            panel.addView(this, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        fun choices(label: Int, index: Int, vararg values: Int): Spinner {
            val field = Spinner(context).apply {
                id = View.generateViewId()
                minimumHeight = dp(48)
                adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item,
                    values.map { getString(it) })
                setSelection(index)
            }
            panel.addView(MaterialTextView(context).apply { setText(label); labelFor = field.id })
            panel.addView(field, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            return field
        }
        val inside = toggle(R.string.flow_inside, settings.inside)
        val outside = toggle(R.string.flow_outside, settings.outside)
        var inkColor = settings.inkColor
        val inkButton = option.id.defaultInkColor?.let { defaultColor ->
            MaterialButton(context).apply {
                iconTint = null
                fun refreshColor() {
                    icon = inkColorSwatch(context, inkColor ?: defaultColor)
                    text = getString(R.string.flow_ink_color_value, inkColorLabel(context, inkColor))
                }
                refreshColor()
                setOnClickListener {
                    chooseInkColor(context, inkColor ?: defaultColor) {
                        inkColor = it
                        refreshColor()
                    }
                }
                panel.addView(this)
            }
        }
        val motion = when (option.id) {
            KeyboardSkinId.SUMIRE_BLOOM -> choices(R.string.flow_petals, settings.motion,
                R.string.flow_scatter, R.string.flow_twirl, R.string.flow_bloom)
            KeyboardSkinId.FIREFLY_NIGHT -> choices(R.string.flow_fireflies, settings.motion,
                R.string.flow_drift, R.string.flow_orbit, R.string.flow_pulse)
            KeyboardSkinId.RAMUNE_GUMMY -> choices(R.string.flow_bubbles, settings.motion,
                R.string.flow_float, R.string.flow_swirl, R.string.flow_pop)
            else -> choices(R.string.flow_motion, settings.motion,
                R.string.flow_bleed, R.string.flow_swirl, R.string.flow_ripples)
        }
        val strength = choices(R.string.flow_strength, settings.strength, R.string.flow_low,
            R.string.flow_medium, R.string.flow_high)
        fun updateChoices() {
            val enabled = inside.isChecked || outside.isChecked
            inkButton?.isEnabled = enabled
            motion.isEnabled = enabled
            strength.isEnabled = enabled
        }
        inside.setOnCheckedChangeListener { _, _ -> updateChoices() }
        outside.setOnCheckedChangeListener { _, _ -> updateChoices() }
        updateChoices()
        MaterialAlertDialogBuilder(context)
            .setTitle(option.titleRes)
            .setView(android.widget.ScrollView(context).apply { addView(panel) })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                settings.copy(
                    inside = inside.isChecked,
                    outside = outside.isChecked,
                    motion = motion.selectedItemPosition,
                    strength = strength.selectedItemPosition,
                    inkColor = inkColor,
                ).save(prefs)
            }.show()
    }

    private class ThemeHolder(val card: MaterialCardView, val content: LinearLayout) : RecyclerView.ViewHolder(card)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
