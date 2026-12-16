package com.kazumaproject.markdownhelperkeyboard.util

import android.app.Activity
import android.app.Dialog
import android.view.View
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SelectedKeyboardPreviewPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingPagerAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UiLifecycleMemoryLeakRegressionTest {

    class StubHostFragment : Fragment() {
        override fun onCreateView(
            inflater: android.view.LayoutInflater,
            container: android.view.ViewGroup?,
            savedInstanceState: android.os.Bundle?,
        ): View = View(requireContext())
    }

    @Test
    fun dismissOnDestroyDismissesDialogAndRemovesObserver() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val lifecycle: Lifecycle get() = registry
        }

        val dialog = Dialog(activity).apply {
            setContentView(View(activity))
            show()
        }.dismissOnDestroy(owner)

        assertTrue(dialog.isShowing)
        assertEquals(1, owner.registry.observerCount)

        owner.registry.currentState = Lifecycle.State.DESTROYED

        assertFalse("Dialog must be dismissed when LifecycleOwner hits ON_DESTROY", dialog.isShowing)
        assertEquals("Observer must be removed on ON_DESTROY", 0, owner.registry.observerCount)
    }

    @Test
    fun dismissOnDetachDismissesDialogWhenHostViewDetaches() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity).also { activity.setContentView(it) }
        val child = View(activity).also { root.addView(it) }

        val dialog = Dialog(activity).apply {
            setContentView(View(activity))
            show()
        }.dismissOnDetach(child)

        assertTrue(dialog.isShowing)
        root.removeView(child)
        assertFalse("Dialog must be dismissed when host view detaches", dialog.isShowing)
    }

    @Test
    fun settingPagerAdapterBindsToViewLifecycleOwnerInsteadOfFragmentLifecycle() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val containerId = View.generateViewId()
        val container = FrameLayout(activity).apply { id = containerId }
        activity.setContentView(container)

        val fragment = StubHostFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(containerId, fragment)
            .commitNow()

        val adapter = SettingPagerAdapter(fragment)
        val adapterLifecycle = ReflectionHelpers.getField<Lifecycle>(adapter, "mLifecycle")
        assertSame(
            "SettingPagerAdapter must bind to viewLifecycleOwner.lifecycle, not fragment.lifecycle",
            fragment.viewLifecycleOwner.lifecycle,
            adapterLifecycle,
        )
    }

    @Test
    fun selectedKeyboardPreviewPreferenceClearsCarouselOnDetach() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val pref = SelectedKeyboardPreviewPreference(
            context = activity,
            owner = activity,
            manager = activity.supportFragmentManager,
            onEdit = {},
        )
        ReflectionHelpers.setField(pref, "carousel", null)
        pref.releaseView()
        assertNull(ReflectionHelpers.getField<Any?>(pref, "carousel"))
    }
}
