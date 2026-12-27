package com.kazumaproject.markdownhelperkeyboard.adaptive

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSurfaceKey
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge
import com.kazumaproject.adaptive_keyboard.view.AdaptiveLayoutEditorView
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.ResponsiveSettingsLayout
import dagger.hilt.android.AndroidEntryPoint
import kotlin.math.roundToInt

/**
 * Interactive manual layout editor screen:
 * - Switch between grip profiles or align back to standard grid
 * - Drag keys to move and reshape surrounding Voronoi cells in real time
 * - Drop a key onto another key to swap positions
 * - Tune per-key size, tilt angle, flick distance sensitivity, and lock status
 */
@AndroidEntryPoint
class FitLayoutEditorFragment : Fragment() {

    private lateinit var layoutKind: AdaptiveLayoutKind
    private var contentContainer: View? = null
    private var editorView: AdaptiveLayoutEditorView? = null
    private var selectedKeyTitle: TextView? = null
    private var sizeLabel: TextView? = null
    private var sizeSeek: SeekBar? = null
    private var angleLabel: TextView? = null
    private var angleSeek: SeekBar? = null
    private var flickLabel: TextView? = null
    private var flickSeek: SeekBar? = null
    private var lockCheck: CheckBox? = null
    private var profileBar: LinearLayout? = null
    private var updatingSliders = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val kindName = arguments?.getString(BaseFitPreferenceFragment.ARG_LAYOUT_KIND)
        layoutKind = runCatching { AdaptiveLayoutKind.valueOf(kindName ?: "") }
            .getOrDefault(AdaptiveLayoutKind.TENKEY)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val ctx = requireContext()
        val prefs = AdaptivePreferences(ctx)
        val theme = AdaptiveSkinBridge.resolve(ctx)
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(24f))
        }

        val hint = TextView(ctx).apply {
            text = "キーをタップして選択、ドラッグで移動、他キーに重ねて離すと入れ替えできます。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(theme.subTextColor)
            setPadding(0, 0, 0, dp(8f))
        }
        content.addView(hint)

        // Profile Switch Strip
        val pBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8f) }
        }
        profileBar = pBar
        content.addView(pBar)

        // Editor Canvas
        val editor = AdaptiveLayoutEditorView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(if (layoutKind == AdaptiveLayoutKind.TENKEY) 256f else 232f),
            ).apply { bottomMargin = dp(12f) }
            onKeySelected = { key -> syncControlsFromKey(key) }
            onProfileChanged = { updated -> prefs.saveProfile(updated) }
        }
        editorView = editor
        content.addView(editor)

        // Selected Key Controls Card
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                setColor(theme.fieldPalette.keyArgb)
                cornerRadius = 14f * density
                setStroke(dp(1f), theme.fieldPalette.borderArgb)
            }
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8f) }
        }
        val keyTitle = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.textColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        selectedKeyTitle = keyTitle
        val resetKeyBtn = Button(ctx).apply {
            text = "このキーを戻す"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setOnClickListener { resetSelectedKey() }
        }
        headerRow.addView(keyTitle)
        headerRow.addView(resetKeyBtn)
        card.addView(headerRow)

        // Size Slider (65%..145%)
        val sLbl = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(theme.textColor)
        }
        sizeLabel = sLbl
        val sBar = SeekBar(ctx).apply {
            max = 80 // +65 -> 65..145
            setOnSeekBarChangeListener(simpleSeekListener { p ->
                if (updatingSliders) return@simpleSeekListener
                val pct = p + 65
                sizeLabel?.text = "キーの大きさ: ${pct}%"
                editorView?.updateSelectedKey { it.copy(sizeWeight = pct / 100f) }
            })
        }
        sizeSeek = sBar
        card.addView(sLbl)
        card.addView(sBar)

        // Angle Slider (-35°..+35°)
        val aLbl = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(theme.textColor)
            setPadding(0, dp(8f), 0, 0)
        }
        angleLabel = aLbl
        val aBar = SeekBar(ctx).apply {
            max = 70 // -35..+35
            setOnSeekBarChangeListener(simpleSeekListener { p ->
                if (updatingSliders) return@simpleSeekListener
                val deg = (p - 35).toFloat()
                angleLabel?.text = "キーとフリック軸の傾き: ${deg.toInt()}°"
                editorView?.updateSelectedKey { k ->
                    val delta = deg - k.angleDeg
                    k.copy(
                        angleDeg = deg,
                        flickVectors = k.flickVectors?.rotatedBy(delta),
                    )
                }
            })
        }
        angleSeek = aBar
        card.addView(aLbl)
        card.addView(aBar)

        // Flick Distance Sensitivity Slider (TenKey only)
        if (layoutKind == AdaptiveLayoutKind.TENKEY) {
            val fLbl = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(theme.textColor)
                setPadding(0, dp(8f), 0, 0)
            }
            flickLabel = fLbl
            val fBar = SeekBar(ctx).apply {
                max = 80 // 65..145
                setOnSeekBarChangeListener(simpleSeekListener { p ->
                    if (updatingSliders) return@simpleSeekListener
                    val pct = p + 65
                    flickLabel?.text = "フリック発動距離: ${pct}%"
                    editorView?.updateSelectedKey { k ->
                        val nextScale = pct / 100f
                        val ratio = nextScale / k.flickScale.coerceAtLeast(0.5f)
                        k.copy(
                            flickScale = nextScale,
                            flickVectors = k.flickVectors?.scaledBy(ratio),
                        )
                    }
                })
            }
            flickSeek = fBar
            card.addView(fLbl)
            card.addView(fBar)
        }

        // Lock & Align Grid Row
        val actionRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10f), 0, 0)
        }
        val lock = CheckBox(ctx).apply {
            text = "この形状をロック（自動更新しない）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(theme.textColor)
            setOnCheckedChangeListener { _, checked ->
                if (updatingSliders) return@setOnCheckedChangeListener
                val cur = editorView?.currentProfile() ?: return@setOnCheckedChangeListener
                val updated = cur.copy(locked = checked)
                prefs.saveProfile(updated)
                editorView?.bind(updated, prefs.settings(layoutKind), theme)
            }
        }
        lockCheck = lock
        val alignBtn = Button(ctx).apply {
            text = "整列リセット"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setOnClickListener {
                val cur = editorView?.currentProfile() ?: return@setOnClickListener
                val aligned = AdaptivePresets.createPresetProfile(
                    kind = layoutKind,
                    gripTag = AdaptiveGripTag.STANDARD,
                    id = cur.id,
                    name = cur.name,
                    builtIn = cur.builtIn,
                )
                prefs.saveProfile(aligned)
                bindProfile(aligned)
                Toast.makeText(ctx, "標準グリッドに整列しました", Toast.LENGTH_SHORT).show()
            }
        }
        actionRow.addView(lock)
        actionRow.addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        actionRow.addView(alignBtn)
        card.addView(actionRow)
        content.addView(card)

        contentContainer = content
        ResponsiveSettingsLayout.applyCenteredMaxWidth(content)
        val active = prefs.activeProfile(layoutKind, AdaptiveSurfaceKey.PORTRAIT)
        bindProfile(active)
        return ScrollView(ctx).apply {
            setBackgroundColor(theme.fieldPalette.backgroundArgb)
            addView(content)
        }
    }

    private fun bindProfile(profile: AdaptiveProfile) {
        val ctx = context ?: return
        val prefs = AdaptivePreferences(ctx)
        val theme = AdaptiveSkinBridge.resolve(ctx)
        editorView?.bind(profile, prefs.settings(layoutKind), theme)
        updatingSliders = true
        lockCheck?.isChecked = profile.locked
        updatingSliders = false
        rebuildProfileButtons(profile.id)
    }

    private fun rebuildProfileButtons(activeId: String) {
        val ctx = context ?: return
        val bar = profileBar ?: return
        val prefs = AdaptivePreferences(ctx)
        val theme = AdaptiveSkinBridge.resolve(ctx)
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()

        bar.removeAllViews()
        for (p in prefs.allProfiles(layoutKind).take(5)) {
            val isAct = p.id == activeId
            val btn = Button(ctx).apply {
                text = p.name
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
                setBackgroundColor(if (isAct) theme.accentColor else theme.fieldPalette.specialKeyArgb)
                setTextColor(if (isAct) theme.selectedTextColor else theme.textColor)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(4f)
                }
                setOnClickListener {
                    prefs.setActiveProfileId(layoutKind, AdaptiveSurfaceKey.PORTRAIT, p.id)
                    bindProfile(p)
                }
            }
            bar.addView(btn)
        }
    }

    private fun syncControlsFromKey(key: AdaptiveKeySpec) {
        updatingSliders = true
        selectedKeyTitle?.text = "選択中のキー: 「${key.label}」"
        val sizePct = (key.sizeWeight * 100f).roundToInt().coerceIn(65, 145)
        sizeLabel?.text = "キーの大きさ: ${sizePct}%"
        sizeSeek?.progress = sizePct - 65

        val deg = key.angleDeg.roundToInt().coerceIn(-35, 35)
        angleLabel?.text = "キーとフリック軸の傾き: ${deg}°"
        angleSeek?.progress = deg + 35

        val flickPct = (key.flickScale * 100f).roundToInt().coerceIn(65, 145)
        flickLabel?.text = "フリック発動距離: ${flickPct}%"
        flickSeek?.progress = flickPct - 65
        updatingSliders = false
    }

    private fun resetSelectedKey() {
        val base = AdaptivePresets.createBaseKeys(layoutKind)
            .firstOrNull { it.id == editorView?.selectedKeyId } ?: return
        editorView?.updateSelectedKey { base }
        syncControlsFromKey(base)
    }

    private fun simpleSeekListener(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }

    override fun onDestroyView() {
        ResponsiveSettingsLayout.detach(contentContainer)
        contentContainer = null
        editorView?.onKeySelected = null
        editorView?.onProfileChanged = null
        editorView = null
        selectedKeyTitle = null
        sizeLabel = null
        sizeSeek = null
        angleLabel = null
        angleSeek = null
        flickLabel = null
        flickSeek = null
        lockCheck = null
        profileBar = null
        super.onDestroyView()
    }
}
