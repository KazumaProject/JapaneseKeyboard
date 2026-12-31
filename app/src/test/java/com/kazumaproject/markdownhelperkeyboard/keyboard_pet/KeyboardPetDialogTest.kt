package com.kazumaproject.markdownhelperkeyboard.keyboard_pet

import android.graphics.Rect
import android.os.Looper
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.allViews
import androidx.core.view.ancestors
import androidx.fragment.app.FragmentActivity
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_theme.KeyboardPetDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w840dp-h360dp-land-mdpi")
class KeyboardPetDialogTest {
    @Test
    @Config(qualifiers = "ja-w320dp-h640dp-port-mdpi")
    fun chameleonStyleSurvivesDialogRecreationAndIsAppliedOnlyOnConfirmation() {
        Robolectric.buildActivity(FragmentActivity::class.java).use { owner ->
            val activity = owner.get()
            activity.setTheme(R.style.Theme_MarkdownKeyboard)
            owner.setup()
            val manager = activity.supportFragmentManager
            val dialog = KeyboardPetDialog()
            dialog.showNow(manager, "pet")
            shadowOf(Looper.getMainLooper()).idle()
            val views = dialog.requireDialog().window!!.decorView.allViews
            for (kind in PetKind.entries) {
                val label = views.filterIsInstance<TextView>().single { it.text == activity.getString(kind.choiceRes) }
                assertEquals(kind.name, 2, label.lineCount)
                assertEquals(kind.name, 0, label.layout.getEllipsisCount(1))
                assertEquals(kind.name, label.text.length, label.layout.getLineEnd(1))
            }
            fun select(title: Int) {
                assertTrue(views.filterIsInstance<TextView>()
                    .single { it.text == activity.getString(title) }.performClick())
            }
            select(R.string.keyboard_pet_chameleon_choice)
            select(R.string.keyboard_pet_spots)
            assertTrue(views.single { it.contentDescription == "#729AAF" }.performClick())
            select(R.string.keyboard_pet_cat_choice)
            select(R.string.keyboard_pet_chameleon_choice)

            val state = requireNotNull(manager.saveFragmentInstanceState(dialog))
            dialog.dismissNow()
            assertEquals(PetSettings(), PetSettings.read(activity))
            val restored = KeyboardPetDialog()
            restored.setInitialSavedState(state)
            restored.showNow(manager, "pet")
            val apply = restored.requireDialog().findViewById<TextView>(android.R.id.button1)
            assertTrue(requireNotNull(apply).performClick())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                PetAppearance(PetKind.CHAMELEON, 0xff729aaf.toInt(), PetPattern.SPOTS),
                PetSettings.read(activity).appearance,
            )
        }
    }

    @Test fun scrollingToPatternsKeepsThePetInView() {
        Robolectric.buildActivity(FragmentActivity::class.java).use { owner ->
            val activity = owner.get()
            activity.setTheme(R.style.Theme_MarkdownKeyboard)
            owner.setup()
            val dialog = KeyboardPetDialog()
            dialog.showNow(activity.supportFragmentManager, "pet")
            shadowOf(Looper.getMainLooper()).idle()
            val views = dialog.requireDialog().window!!.decorView.allViews
            val pet = views.filterIsInstance<KeyboardPetView>().single()
            val pattern = views.filterIsInstance<TextView>()
                .single { it.text == activity.getString(R.string.keyboard_pet_patches) }
            val controls = pattern.ancestors.filterIsInstance<ScrollView>().first()
            val before = Rect()
            assertTrue(pet.getGlobalVisibleRect(before))
            controls.scrollTo(0, controls.getChildAt(0).height)
            assertTrue(pattern.getGlobalVisibleRect(Rect()))
            assertTrue(pattern.performClick())
            val after = Rect()
            assertTrue(pet.getGlobalVisibleRect(after))
            assertEquals(before, after)
        }
    }
}
