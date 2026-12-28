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
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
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
        val studio = FlickSensitivityStudioView(ctx).apply {
            onStateChanged = { next ->
                writingPreferences = true
                try {
                    AppPreference.flick_sensitivity_preference = next.sensitivity
                    AppPreference.flick_threshold_shape_preference = next.shape.preferenceValue
                    AppPreference.flickGestureProfile = next.profile
                } finally {
                    writingPreferences = false
                }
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
        if (key == null || key.startsWith("flick_")) {
            syncFromPreferences()
        }
    }

    private fun syncFromPreferences() {
        studioView?.bindState(
            sensitivity = AppPreference.flick_sensitivity_preference ?: 100,
            shape = FlickThresholdShape.fromPreferenceValue(
                AppPreference.flick_threshold_shape_preference,
            ),
            profile = AppPreference.flickGestureProfile,
        )
    }

    override fun onDestroyView() {
        sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
        sharedPreferences = null
        studioView?.clearCallbacks()
        studioView = null
        super.onDestroyView()
    }
}
