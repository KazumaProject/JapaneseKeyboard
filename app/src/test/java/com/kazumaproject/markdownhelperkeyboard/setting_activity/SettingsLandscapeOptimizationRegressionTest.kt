package com.kazumaproject.markdownhelperkeyboard.setting_activity

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.DragEvent
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigationrail.NavigationRailView
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.ActivityMainBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentCandidateHeightLandscapeSettingBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentCandidateViewHeightSettingBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentEnableKeyboardBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentKeyboardEditorBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentSettingHomeBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentSettingMainBinding
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentShortcutToolbarSizeSettingBinding
import com.kazumaproject.markdownhelperkeyboard.setting_activity.navigation.SettingsBottomDrag
import com.kazumaproject.markdownhelperkeyboard.setting_activity.navigation.SettingsNavigationConfig
import com.kazumaproject.markdownhelperkeyboard.setting_activity.navigation.SettingsNavigationStore
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.ResponsiveSettingsLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 35])
class SettingsLandscapeOptimizationRegressionTest {

    private fun themedContext(): Context =
        ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_MarkdownKeyboard,
        )

    private fun createThemedHostActivity(): ActivityController<AppCompatActivity> {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_MarkdownKeyboard)
        return controller.setup()
    }

    private fun measureAndLayout(view: View, widthPx: Int, heightPx: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, widthPx, heightPx)
        shadowOf(Looper.getMainLooper()).idle()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, widthPx, heightPx)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port")
    fun portraitAppShell_usesBottomNavigationContainerAndPreservesBasePadding() {
        val activityController = createThemedHostActivity()
        try {
            val activity = activityController.get()
            val binding = ActivityMainBinding.inflate(activity.layoutInflater)
            assertTrue(
                "Portrait nav_view_container must wrap bottom navigation height",
                binding.navViewContainer.layoutParams.height != 0,
            )
            val inflated = activity.layoutInflater.inflate(
                R.layout.view_legacy_bottom_navigation,
                binding.navViewContainer,
                false,
            )
            assertTrue(inflated is BottomNavigationView)

            val recycler = RecyclerView(activity).apply {
                setPadding(12, 8, 12, 16)
            }
            ResponsiveSettingsLayout.applyCenteredMaxWidth(recycler)
            measureAndLayout(recycler, widthPx = activity.dpToPx(411), heightPx = activity.dpToPx(800))
            assertEquals(12, recycler.paddingLeft)
            assertEquals(12, recycler.paddingRight)
            assertFalse(recycler.clipToPadding)
        } finally {
            activityController.destroy()
        }
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun landscapeAppShell_usesLeftNavigationRailAndSupportsVerticalDragReorder() {
        val activityController = createThemedHostActivity()
        try {
            val context = activityController.get()
            PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()

            val binding = ActivityMainBinding.inflate(context.layoutInflater)
            context.setContentView(binding.root)
            assertEquals(
                "Landscape nav_view_container must use 0dp match-constraint height for left rail",
                0,
                binding.navViewContainer.layoutParams.height,
            )

            val inflated = context.layoutInflater.inflate(
                R.layout.view_legacy_navigation_rail,
                binding.navViewContainer,
                false,
            )
            binding.navViewContainer.addView(inflated)
            val rail = (inflated as? NavigationBarView) ?: inflated.findViewById(R.id.nav_view)
            assertTrue("Landscape navigation view must be NavigationRailView", rail is NavigationRailView)
            assertEquals(context.dpToPx(98), rail.layoutParams.width)

            val drawer = com.kazumaproject.markdownhelperkeyboard.setting_activity.navigation
                .SettingsNavigationDrawer(context, SettingsNavigationStore(context)) {}
            drawer.findViewById<View>(R.id.settings_navigation_edit).performClick()
            measureAndLayout(drawer, widthPx = context.dpToPx(320), heightPx = context.dpToPx(315))
            val addBtn = drawer.findViewById<View>(R.id.settings_navigation_add)
            assertTrue("Drawer add button must sit in horizontal footer row in edit mode", addBtn.isVisible && addBtn.width < context.dpToPx(200))

            val store = SettingsNavigationStore(context)
            store.save(
                SettingsNavigationConfig(
                    drawer = SettingsNavigationStore.DEFAULT_DRAWER,
                    bottom = listOf("home", "learn", "user"),
                )
            )

            var refreshed = 0
            fun populateMenu() {
                rail.menu.clear()
                store.bottom().forEachIndexed { idx, item ->
                    rail.menu.add(Menu.NONE, item.destination, idx, item.title).setIcon(item.icon)
                }
            }
            populateMenu()
            val drag = SettingsBottomDrag(rail, store) {
                refreshed++
                populateMenu()
            }
            measureAndLayout(binding.root, widthPx = context.dpToPx(891), heightPx = context.dpToPx(411))
            drag.bind()

            assertTrue(
                "NavHost content must sit to the right of the left NavigationRail container",
                binding.navHostFragmentActivityMain.left >= binding.navViewContainer.right,
            )

            val firstView = rail.findViewById<View>(R.id.navigation_setting)
            val lastView = rail.findViewById<View>(R.id.navigation_user_dictionary)
            assertNotNull(firstView)
            assertNotNull(lastView)

            val lastRect = android.graphics.Rect()
            lastView!!.getDrawingRect(lastRect)
            (rail as NavigationRailView).offsetDescendantRectToMyCoords(lastView, lastRect)

            val draggedCtor = Class.forName(
                "com.kazumaproject.markdownhelperkeyboard.setting_activity.navigation.SettingsBottomDrag\$Dragged"
            ).getDeclaredConstructor(String::class.java, NavigationBarView::class.java).apply {
                isAccessible = true
            }
            val localState = draggedCtor.newInstance("home", rail)

            fun dispatchDrag(action: Int, x: Float, y: Float) {
                val event = DragEvent::class.java.getDeclaredConstructor().apply {
                    isAccessible = true
                }.newInstance()
                DragEvent::class.java.getDeclaredField("mAction").apply { isAccessible = true }.setInt(event, action)
                DragEvent::class.java.getDeclaredField("mX").apply { isAccessible = true }.setFloat(event, x)
                DragEvent::class.java.getDeclaredField("mY").apply { isAccessible = true }.setFloat(event, y)
                DragEvent::class.java.getDeclaredField("mLocalState").apply { isAccessible = true }.set(event, localState)
                rail.dispatchDragEvent(event)
            }

            dispatchDrag(DragEvent.ACTION_DRAG_STARTED, 20f, 10f)
            dispatchDrag(DragEvent.ACTION_DRAG_LOCATION, 20f, lastRect.exactCenterY() + 20f)
            dispatchDrag(DragEvent.ACTION_DROP, 20f, lastRect.exactCenterY() + 20f)
            dispatchDrag(DragEvent.ACTION_DRAG_ENDED, 20f, lastRect.exactCenterY() + 20f)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(listOf("learn", "user", "home"), store.bottom().map { it.key })
            assertTrue(refreshed >= 1)
            drag.release()
        } finally {
            activityController.destroy()
        }
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun landscapeHomeAndLegacyMain_inflateTwoPaneAndCompactTabsCleanly() {
        val context = themedContext()
        val widthPx = context.dpToPx(810)
        val heightPx = context.dpToPx(355)

        val homeBinding = FragmentSettingHomeBinding.inflate(LayoutInflater.from(context))
        assertEquals(LinearLayout.HORIZONTAL, homeBinding.settingHomeContent.orientation)
        measureAndLayout(homeBinding.root, widthPx = widthPx, heightPx = heightPx)

        val leftPaneRight = homeBinding.settingHomeScroll.right
        val rightCategoryParent = homeBinding.settingHomeCategoryList.parent.parent as View
        assertTrue("Left preview/frequent pane must have positive width", leftPaneRight > 0)
        assertTrue(
            "Right category pane (${rightCategoryParent.left}) must sit beside left pane ($leftPaneRight)",
            rightCategoryParent.left >= leftPaneRight,
        )

        val mainBinding = FragmentSettingMainBinding.inflate(LayoutInflater.from(context))
        measureAndLayout(mainBinding.root, widthPx = widthPx, heightPx = heightPx)
        assertEquals(context.dpToPx(40), mainBinding.settingTabLayout.height)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun landscapePreviewAndEditorLayouts_useSideInspectorAndTwoPaneWithoutBottomSheetCrash() {
        val context = themedContext()
        val widthPx = context.dpToPx(891)
        val heightPx = context.dpToPx(411)

        val candidateLand = FragmentCandidateHeightLandscapeSettingBinding.inflate(LayoutInflater.from(context))
        val coordinatorParamsLand =
            candidateLand.inspectorBottomSheet.layoutParams as? CoordinatorLayout.LayoutParams
        assertNull(
            "Landscape inspector must be a static right side-pane without BottomSheetBehavior",
            coordinatorParamsLand?.behavior as? BottomSheetBehavior<*>,
        )
        measureAndLayout(candidateLand.root, widthPx = widthPx, heightPx = heightPx)
        assertTrue(candidateLand.previewCanvas.width > 0)
        assertTrue(candidateLand.inspectorBottomSheet.left >= candidateLand.previewCanvas.right)
        assertFalse(candidateLand.toggleInspectorButton.isVisible)

        // Regression check: capping keyboardPreviewContainer height during large candidate-bar preview
        // must never overwrite the stored natural height when returning to a small candidate-bar height.
        val naturalHeight = com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.candidate_view_height_setting
            .candidateKeyboardPreviewHeightPx(candidateLand.keyboardPreviewContainer)
        assertEquals(context.dpToPx(150), naturalHeight)
        candidateLand.keyboardPreviewContainer.layoutParams =
            candidateLand.keyboardPreviewContainer.layoutParams.apply { height = context.dpToPx(68) }
        assertEquals(
            "Natural keyboard preview height must survive temporary landscape capping",
            naturalHeight,
            com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.candidate_view_height_setting
                .candidateKeyboardPreviewHeightPx(candidateLand.keyboardPreviewContainer),
        )

        val candidatePortInLand = FragmentCandidateViewHeightSettingBinding.inflate(LayoutInflater.from(context))
        measureAndLayout(candidatePortInLand.root, widthPx = widthPx, heightPx = heightPx)
        assertTrue(candidatePortInLand.inspectorBottomSheet.left >= candidatePortInLand.previewCanvas.right)

        val shortcutBinding = FragmentShortcutToolbarSizeSettingBinding.inflate(LayoutInflater.from(context))
        measureAndLayout(shortcutBinding.root, widthPx = widthPx, heightPx = heightPx)
        assertEquals(context.dpToPx(48), shortcutBinding.toolbar.height)
        assertTrue(shortcutBinding.shortcutToolbarPreviewContainer.width >= context.dpToPx(280))

        val enableBinding = FragmentEnableKeyboardBinding.inflate(LayoutInflater.from(context))
        measureAndLayout(enableBinding.root, widthPx = widthPx, heightPx = heightPx)
        assertTrue(
            "Enable button must stay beside icon in landscape 2-column layout",
            enableBinding.btnEnableKeyboard.left > enableBinding.iconKeyboard.right,
        )

        val editorBinding = FragmentKeyboardEditorBinding.inflate(LayoutInflater.from(context))
        measureAndLayout(editorBinding.root, widthPx = widthPx, heightPx = heightPx)
        assertTrue(editorBinding.flickKeyboardView.width > 0)
        assertTrue(editorBinding.keyboardNameEdittext.width > 0)
        assertTrue(
            "Landscape KeyboardEditor row and column controls must sit side-by-side so buttons are not clipped at the bottom fold",
            editorBinding.columnControlsGroup.left >= editorBinding.rowControlsGroup.right,
        )
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun landscapeKeyboardEditor_romajiMapSelectorStartsGoneAndExpandsBetweenInputSwitches() {
        val context = themedContext()
        val binding = FragmentKeyboardEditorBinding.inflate(LayoutInflater.from(context))
        val mapLayout = requireNotNull(binding.romajiMapLayout)
        val spinner = requireNotNull(binding.romajiMapSpinner)
        assertEquals(View.GONE, mapLayout.visibility)

        mapLayout.isVisible = true
        measureAndLayout(binding.root, widthPx = context.dpToPx(891), heightPx = context.dpToPx(411))
        assertEquals(context.getString(R.string.custom_keyboard_romaji_map_label), mapLayout.hint.toString())
        assertTrue(spinner.width > 0 && spinner.height > 0)
        assertTrue(mapLayout.top >= binding.switchRomaji.bottom)
        assertTrue(mapLayout.bottom <= binding.switchDirectMode.top)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun responsiveSettingsLayout_centersContentAt680dpAndReleasesWithoutMemoryLeaks() {
        val context = themedContext()
        val widthPx = context.dpToPx(840)
        val heightPx = context.dpToPx(360)
        val maxWidthPx = context.dpToPx(ResponsiveSettingsLayout.DEFAULT_MAX_WIDTH_DP)

        val recycler = RecyclerView(context).apply {
            setPadding(16, 10, 16, 20)
        }
        ResponsiveSettingsLayout.applyCenteredMaxWidth(recycler)
        measureAndLayout(recycler, widthPx = widthPx, heightPx = heightPx)

        val innerWidth = recycler.width - recycler.paddingLeft - recycler.paddingRight + 32
        assertTrue(
            "Inner content width ($innerWidth) must match 680dp ($maxWidthPx) within rounding",
            abs(innerWidth - maxWidthPx) <= 2,
        )
        assertEquals(recycler.paddingLeft, recycler.paddingRight)

        val weakView = createAttachAndDetachTransientResponsiveView(context)
        repeat(3) {
            Runtime.getRuntime().gc()
            System.runFinalization()
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertNull("Detached responsive settings view must be garbage-collected", weakView.get())
    }

    private fun createAttachAndDetachTransientResponsiveView(context: Context): WeakReference<View> {
        val host = FrameLayout(context)
        val transientRecycler = RecyclerView(context)
        host.addView(transientRecycler, FrameLayout.LayoutParams(-1, -1))
        ResponsiveSettingsLayout.applyCenteredMaxWidth(transientRecycler)
        measureAndLayout(host, widthPx = context.dpToPx(900), heightPx = context.dpToPx(400))
        ResponsiveSettingsLayout.detach(transientRecycler)
        host.removeAllViews()
        return WeakReference(transientRecycler)
    }
}
