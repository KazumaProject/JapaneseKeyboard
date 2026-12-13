package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.release_notes

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.appcompat.R as AppCompatR
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentReleaseNotesBinding
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.release_notes.ReleaseNoteEntry
import com.kazumaproject.markdownhelperkeyboard.setting_activity.release_notes.ReleaseNoteItem
import com.kazumaproject.markdownhelperkeyboard.setting_activity.release_notes.ReleaseNoteType
import com.kazumaproject.markdownhelperkeyboard.setting_activity.release_notes.ReleaseNotesRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.CommonPreferenceFragment
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingDestinations
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingSearchIndex
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingsLoadStage
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.navigateSafely
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.settingsIo
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class ReleaseNotesFragment : Fragment() {

    private var _binding: FragmentReleaseNotesBinding? = null
    private val binding get() = _binding!!

    @Inject
    lateinit var appPreference: AppPreference

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentReleaseNotesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val entries = ReleaseNotesRepository.load(requireContext())
        markLatestAsSeen(entries)
        renderEntries(entries)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun markLatestAsSeen(entries: List<ReleaseNoteEntry>) {
        val latestCode = entries.firstOrNull()?.versionCode ?: return
        if (appPreference.last_seen_release_notes_version_code < latestCode) {
            appPreference.last_seen_release_notes_version_code = latestCode
            activity?.invalidateOptionsMenu()
        }
    }

    private fun renderEntries(entries: List<ReleaseNoteEntry>) {
        val list = binding.releaseNotesList
        list.removeAllViews()
        if (entries.isEmpty()) {
            list.addView(TextView(requireContext()).apply {
                text = getString(R.string.release_notes_empty)
                setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(dp(4), dp(12), dp(4), dp(12))
            })
            return
        }
        entries.forEachIndexed { index, entry ->
            list.addView(createReleaseCard(entry, isLatest = index == 0))
        }
    }

    private fun createReleaseCard(entry: ReleaseNoteEntry, isLatest: Boolean): View {
        val ctx = requireContext()
        val card = MaterialCardView(ctx).apply {
            radius = dp(18).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(
                resolveColor(
                    if (isLatest) MaterialR.attr.colorSurfaceContainerLowest
                    else MaterialR.attr.colorSurfaceContainerLow
                )
            )
            if (isLatest) {
                strokeWidth = dp(1)
                strokeColor = resolveColor(AppCompatR.attr.colorPrimary)
            } else {
                strokeWidth = dp(1)
                strokeColor = resolveColor(MaterialR.attr.colorOutlineVariant)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(14)
            }
        }

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        if (isLatest) {
            container.addView(
                createBadge(
                    text = getString(R.string.release_notes_latest_badge),
                    bgColor = resolveColor(AppCompatR.attr.colorPrimary),
                    fgColor = resolveColor(MaterialR.attr.colorOnPrimary),
                ),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = dp(8)
                },
            )
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(
            TextView(ctx).apply {
                text = getString(R.string.release_notes_version_header, entry.versionName)
                setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        if (entry.date.isNotEmpty()) {
            headerRow.addView(
                TextView(ctx).apply {
                    text = entry.date
                    setTextColor(resolveColor(MaterialR.attr.colorOnSurfaceVariant))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        container.addView(
            headerRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(10)
            },
        )

        entry.items.forEachIndexed { itemIdx, item ->
            container.addView(
                createItemRow(item),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (itemIdx > 0) topMargin = dp(10)
                },
            )
        }

        card.addView(container)
        return card
    }

    private fun createItemRow(item: ReleaseNoteItem): View {
        val ctx = requireContext()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }

        val (tagLabel, bgColor, fgColor) = when (item.type) {
            ReleaseNoteType.FEATURE -> Triple(
                getString(R.string.release_notes_type_feature),
                resolveColor(MaterialR.attr.colorPrimaryContainer),
                resolveColor(MaterialR.attr.colorOnPrimaryContainer),
            )
            ReleaseNoteType.PERFORMANCE -> Triple(
                getString(R.string.release_notes_type_performance),
                resolveColor(MaterialR.attr.colorSecondaryContainer),
                resolveColor(MaterialR.attr.colorOnSecondaryContainer),
            )
            ReleaseNoteType.IMPROVEMENT -> Triple(
                getString(R.string.release_notes_type_improvement),
                resolveColor(MaterialR.attr.colorTertiaryContainer),
                resolveColor(MaterialR.attr.colorOnTertiaryContainer),
            )
            ReleaseNoteType.FIX -> Triple(
                getString(R.string.release_notes_type_fix),
                resolveColor(MaterialR.attr.colorSurfaceContainerHighest),
                resolveColor(MaterialR.attr.colorOnSurfaceVariant),
            )
        }

        row.addView(
            createBadge(tagLabel, bgColor, fgColor),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(2)
                marginEnd = dp(10)
            },
        )

        val rightCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        rightCol.addView(
            TextView(ctx).apply {
                text = item.text
                setTextColor(resolveColor(MaterialR.attr.colorOnSurface))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setLineSpacing(dp(2).toFloat(), 1f)
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        val settingKey = item.settingKey
        if (!settingKey.isNullOrEmpty()) {
            val shortcutButton = MaterialButton(
                ctx,
                null,
                MaterialR.attr.materialButtonTonalStyle,
            ).apply {
                text = "${getString(R.string.release_notes_open_setting)} →"
                textSize = 12f
                minHeight = dp(34)
                minimumHeight = dp(34)
                insetTop = 0
                insetBottom = 0
                setPadding(dp(12), dp(4), dp(12), dp(4))
                cornerRadius = dp(999)
                backgroundTintList = ColorStateList.valueOf(
                    resolveColor(MaterialR.attr.colorSecondaryContainer),
                )
                setTextColor(resolveColor(MaterialR.attr.colorOnSecondaryContainer))
                setOnClickListener { openSettingByKey(settingKey) }
            }
            rightCol.addView(
                shortcutButton,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(6)
                },
            )
        }

        row.addView(
            rightCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        return row
    }

    private fun openSettingByKey(settingKey: String) {
        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            val destination = settingsIo(SettingsLoadStage.SEARCH) {
                SettingSearchIndex.destinationsForKeys(ctx, listOf(settingKey)).firstOrNull()
            } ?: return@launch
            val destinationId = SettingDestinations.destinationId(destination.destination) ?: return@launch
            val highlightKey = SettingDestinations.highlightPreferenceKey(destination.destination) ?: settingKey
            navigateSafely(
                destinationId,
                bundleOf(CommonPreferenceFragment.ARG_HIGHLIGHT_PREFERENCE_KEY to highlightKey),
            )
        }
    }

    private fun createBadge(text: String, bgColor: Int, fgColor: Int): TextView {
        return TextView(requireContext()).apply {
            this.text = text
            setTextColor(fgColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(bgColor)
            }
        }
    }

    private fun resolveColor(@AttrRes attr: Int): Int {
        val value = TypedValue()
        requireContext().theme.resolveAttribute(attr, value, true)
        return if (value.resourceId != 0) {
            ContextCompat.getColor(requireContext(), value.resourceId)
        } else {
            value.data
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
