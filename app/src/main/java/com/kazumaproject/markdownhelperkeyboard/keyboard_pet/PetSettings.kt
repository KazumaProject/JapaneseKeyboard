package com.kazumaproject.markdownhelperkeyboard.keyboard_pet

import android.content.Context
import androidx.preference.PreferenceManager

internal enum class PetKind(val defaultColor: Int) {
    CAT(0xff45465d.toInt()), DOG(0xffe79141.toInt()),
}

internal enum class PetPattern { PLAIN, STRIPES, PATCHES, SPOTS }

internal data class PetAppearance(
    val kind: PetKind,
    val color: Int = kind.defaultColor,
    val pattern: PetPattern = PetPattern.PLAIN,
)

/** Pet choices are independent of the keyboard skin and background. */
internal data class PetSettings(
    val enabled: Boolean = false,
    val cat: PetAppearance = PetAppearance(PetKind.CAT),
    val dog: PetAppearance = PetAppearance(PetKind.DOG),
    val selected: PetKind = PetKind.CAT,
) {
    val appearance get() = if (selected == PetKind.CAT) cat else dog

    fun withAppearance(value: PetAppearance): PetSettings = when (value.kind) {
        PetKind.CAT -> copy(cat = value, selected = value.kind)
        PetKind.DOG -> copy(dog = value, selected = value.kind)
    }

    fun save(context: Context) {
        val edit = PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(ENABLED, enabled)
            .putString(SELECTED, selected.name)
        for (coat in listOf(cat, dog)) {
            edit.putInt(colorKey(coat.kind), coat.color)
            edit.putString(patternKey(coat.kind), coat.pattern.name)
        }
        edit.apply()
    }

    companion object {
        const val PREFIX = "keyboard_pet_"
        private const val ENABLED = "${PREFIX}enabled"
        private const val SELECTED = "${PREFIX}selected"
        private fun colorKey(kind: PetKind) = "${PREFIX}${kind.name}_color"
        private fun patternKey(kind: PetKind) = "${PREFIX}${kind.name}_pattern"

        fun read(context: Context): PetSettings {
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            fun coat(kind: PetKind): PetAppearance {
                val pattern = prefs.getString(patternKey(kind), null)
                return PetAppearance(
                    kind,
                    prefs.getInt(colorKey(kind), kind.defaultColor) or 0xff000000.toInt(),
                    PetPattern.entries.firstOrNull { it.name == pattern } ?: PetPattern.PLAIN,
                )
            }
            val selected = prefs.getString(SELECTED, null)
            return PetSettings(
                prefs.getBoolean(ENABLED, false), coat(PetKind.CAT), coat(PetKind.DOG),
                PetKind.entries.firstOrNull { it.name == selected } ?: PetKind.CAT,
            )
        }
    }
}
