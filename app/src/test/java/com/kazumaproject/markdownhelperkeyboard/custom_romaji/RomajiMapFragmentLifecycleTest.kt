package com.kazumaproject.markdownhelperkeyboard.custom_romaji

import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.custom_romaji.database.RomajiMapEntity
import com.kazumaproject.markdownhelperkeyboard.custom_romaji.ui.RomajiMapFragment
import com.kazumaproject.markdownhelperkeyboard.repository.RomajiMapRepository
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomajiMapFragmentLifecycleTest {
    @Test
    fun mapCollectionFollowsViewAcrossBackStackRoundTrips() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_MarkdownKeyboard)
        val host = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(host)
        val maps = MutableStateFlow(emptyList<RomajiMapEntity>())
        val repository = mock<RomajiMapRepository>()
        whenever(repository.getAllMaps()).thenReturn(maps)
        val fragment = RomajiMapFragment()
        // Supply the observable repository in place of Hilt injection in this test host.
        ReflectionHelpers.setField(fragment, "injected", true)
        fragment.repository = repository

        fun assertCollectors(expected: Int) {
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(expected, maps.subscriptionCount.value)
        }

        val manager = activity.supportFragmentManager
        manager.beginTransaction().add(host.id, fragment).commitNow()
        assertCollectors(1)
        repeat(5) {
            manager.beginTransaction().replace(host.id, Fragment()).addToBackStack(null).commit()
            manager.executePendingTransactions()
            assertCollectors(0)
            manager.popBackStackImmediate()
            assertCollectors(1)
        }
        manager.beginTransaction().remove(fragment).commitNow()
        assertCollectors(0)
    }
}
