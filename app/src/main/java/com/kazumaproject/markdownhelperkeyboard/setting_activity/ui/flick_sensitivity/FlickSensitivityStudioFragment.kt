package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.flick_sensitivity

import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import com.kazumaproject.core.domain.flick.FlickSurfaceSettings
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.CommonPreferenceFragment
import dagger.hilt.android.AndroidEntryPoint
import kotlin.math.roundToInt

@AndroidEntryPoint
class FlickSensitivityStudioFragment : Fragment(), SharedPreferences.OnSharedPreferenceChangeListener {

    private var studioView: FlickSensitivityStudioView? = null
    private var sharedPreferences: SharedPreferences? = null
    private var writingPreferences = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val ctx = requireContext()
        val pad = (16 * resources.displayMetrics.density).roundToInt()
        val savedSurface = savedInstanceState?.getString(STATE_SELECTED_SURFACE)
            ?.let { name -> FlickPreviewSurface.entries.firstOrNull { it.name == name } }
        val startQwerty =
            arguments?.getString(ARG_INITIAL_SURFACE) == SURFACE_QWERTY ||
                arguments?.getString(CommonPreferenceFragment.ARG_HIGHLIGHT_PREFERENCE_KEY) ==
                KEY_QWERTY_STUDIO_PREFERENCE
        val initialSurface = savedSurface ?: if (startQwerty) {
            FlickPreviewSurface.QWERTY
        } else {
            FlickPreviewSurface.TENKEY
        }
        val studio = FlickSensitivityStudioView(
            context = ctx,
            initialSurface = initialSurface,
        ).apply {
            onStateChanged = { next ->
                writingPreferences = true
                try {
                    if (currentSurface.isQwertyTarget) {
                        AppPreference.qwertyFlickSettings = FlickSurfaceSettings(
                            sensitivity = next.sensitivity,
                            thresholdShape = next.shape,
                            profile = next.profile,
                        )
                    } else {
                        AppPreference.flick_sensitivity_preference = next.sensitivity
                        AppPreference.flick_threshold_shape_preference = next.shape.preferenceValue
                        AppPreference.flickGestureProfile = next.profile
                    }
                } finally {
                    writingPreferences = false
                }
            }
            onSurfaceChanged = {
                syncFromPreferences()
            }
        }
        studioView = studio
        return NestedScrollView(ctx).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(pad, pad, pad, pad)
            addView(
                studio,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                view.setPadding(pad, pad, pad, pad + bars.bottom)
                insets
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        sharedPreferences = prefs
        prefs.registerOnSharedPreferenceChangeListener(this)
        syncFromPreferences()
    }

    override fun onResume() {
        super.onResume()
        syncFromPreferences()
    }

    override fun onSharedPreferenceChanged(preferences: SharedPreferences?, key: String?) {
        if (writingPreferences || !isAdded || view == null) return
        if (key == null || key.startsWith("flick_") || key.startsWith("qwerty_flick_")) {
            syncFromPreferences()
        }
    }

    private fun syncFromPreferences() {
        val studio = studioView ?: return
        if (studio.currentSurface.isQwertyTarget) {
            val qwerty = AppPreference.qwertyFlickSettings
            studio.bindState(
                sensitivity = qwerty.sensitivity,
                shape = qwerty.thresholdShape,
                profile = qwerty.profile,
            )
        } else {
            studio.bindState(
                sensitivity = AppPreference.flick_sensitivity_preference ?: 100,
                shape = FlickThresholdShape.fromPreferenceValue(
                    AppPreference.flick_threshold_shape_preference,
                ),
                profile = AppPreference.flickGestureProfile,
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        studioView?.currentSurface?.name?.let { name ->
            outState.putString(STATE_SELECTED_SURFACE, name)
        }
    }

    override fun onDestroyView() {
        sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
        sharedPreferences = null
        studioView?.clearCallbacks()
        studioView = null
        super.onDestroyView()
    }

    companion object {
        const val ARG_INITIAL_SURFACE = "initialSurface"
        const val SURFACE_TENKEY = "tenkey"
        const val SURFACE_QWERTY = "qwerty"
        const val KEY_QWERTY_STUDIO_PREFERENCE = "qwerty_flick_sensitivity_studio_preference"
        private const val STATE_SELECTED_SURFACE = "state_selected_surface"
    }
}
