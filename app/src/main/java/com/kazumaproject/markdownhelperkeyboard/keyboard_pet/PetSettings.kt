package com.kazumaproject.markdownhelperkeyboard.keyboard_pet

import android.content.Context
import androidx.annotation.StringRes
import androidx.preference.PreferenceManager
import com.kazumaproject.markdownhelperkeyboard.R

internal enum class PetKind(
    val defaultColor: Int,
    @get:StringRes val titleRes: Int,
    @get:StringRes val choiceRes: Int,
) {
    CAT(0xff45465d.toInt(), R.string.keyboard_pet_cat, R.string.keyboard_pet_cat_choice),
    DOG(0xffe79141.toInt(), R.string.keyboard_pet_dog, R.string.keyboard_pet_dog_choice),
    CHAMELEON(0xff92ca4c.toInt(), R.string.keyboard_pet_chameleon, R.string.keyboard_pet_chameleon_choice),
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
    val chameleon: PetAppearance = PetAppearance(PetKind.CHAMELEON),
    val selected: PetKind = PetKind.CAT,
) {
    val appearance get() = when (selected) {
        PetKind.CAT -> cat
        PetKind.DOG -> dog
        PetKind.CHAMELEON -> chameleon
    }

    fun withAppearance(value: PetAppearance): PetSettings = when (value.kind) {
        PetKind.CAT -> copy(cat = value, selected = value.kind)
        PetKind.DOG -> copy(dog = value, selected = value.kind)
        PetKind.CHAMELEON -> copy(chameleon = value, selected = value.kind)
    }

    fun save(context: Context) {
        val edit = PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(ENABLED, enabled)
            .putString(SELECTED, selected.name)
        for (coat in listOf(cat, dog, chameleon)) {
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
                enabled = prefs.getBoolean(ENABLED, false),
                cat = coat(PetKind.CAT),
                dog = coat(PetKind.DOG),
                chameleon = coat(PetKind.CHAMELEON),
                selected = PetKind.entries.firstOrNull { it.name == selected } ?: PetKind.CAT,
            )
        }
    }
}
