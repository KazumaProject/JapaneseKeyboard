package com.kazumaproject.custom_keyboard.view

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.widget.AppCompatImageButton
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.ui.skin.PopupDirection
import com.kazumaproject.core.ui.skin.SkinGuidePopup
import com.kazumaproject.custom_keyboard.controller.CrossFlickInputController
import com.kazumaproject.custom_keyboard.controller.CustomAngleFlickController
import com.kazumaproject.custom_keyboard.controller.PopupMapInputController
import com.kazumaproject.custom_keyboard.controller.StandardFlickInputController
import com.kazumaproject.custom_keyboard.data.CircularFlickDirection
import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.PopupAction
import com.kazumaproject.custom_keyboard.data.PopupActionType
import com.kazumaproject.custom_keyboard.data.PopupBounds
import com.kazumaproject.custom_keyboard.data.PopupKeyConfig
import com.kazumaproject.custom_keyboard.data.PopupMap
import com.kazumaproject.custom_keyboard.data.PopupMapInputOptions
import com.kazumaproject.custom_keyboard.data.PopupMapPresentation
import com.kazumaproject.custom_keyboard.data.PopupRegion
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.custom_keyboard.layout.SegmentedBackgroundDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.IdentityHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeyboardControllerLeakRegressionTest {

    private fun createThemedContext(): Pair<Activity, ContextThemeWrapper> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val themed = ContextThemeWrapper(
            activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
        )
        return activity to themed
    }

    private fun getOnTouchListener(view: View): Any? {
        val listenerInfo = ReflectionHelpers.callInstanceMethod<Any?>(view, "getListenerInfo")
            ?: return null
        return ReflectionHelpers.getField<Any?>(listenerInfo, "mOnTouchListener")
    }

    @Test
    fun fourCustomKeyboardControllersDetachTouchListenersOnCancel() {
        val (activity, themed) = createThemedContext()
        val host = FrameLayout(themed).also { activity.setContentView(it) }

        val standardView = View(themed).also { host.addView(it) }
        val standard = StandardFlickInputController(themed)
        standard.attach(
            standardView,
            mapOf(FlickDirection.TAP to "あ"),
            SegmentedBackgroundDrawable("あ", 0, 0, 0, 0f),
        )
        assertNotNull(getOnTouchListener(standardView))
        standard.cancel()
        assertNull("StandardFlickInputController.cancel() must clear OnTouchListener", getOnTouchListener(standardView))

        val crossView = View(themed).also { host.addView(it) }
        val cross = CrossFlickInputController(themed)
        cross.attachText(crossView, mapOf(FlickDirection.TAP to "あ"))
        assertNotNull(getOnTouchListener(crossView))
        cross.cancel()
        assertNull("CrossFlickInputController.cancel() must clear OnTouchListener", getOnTouchListener(crossView))

        val angleView = View(themed).also { host.addView(it) }
        val angle = CustomAngleFlickController(themed, 100)
        angle.attach(
            angleView,
            listOf(mapOf(CircularFlickDirection.TAP to FlickAction.Input("あ"))),
            listOf(null),
        )
        assertNotNull(getOnTouchListener(angleView))
        angle.cancel()
        assertNull("CustomAngleFlickController.cancel() must clear OnTouchListener", getOnTouchListener(angleView))

        val popupView = View(themed).also { host.addView(it) }
        val config = PopupKeyConfig(
            keyId = "a",
            startMapId = "root",
            maps = listOf(
                PopupMap(
                    id = "root",
                    name = "root",
                    tapText = "あ",
                    regions = listOf(
                        PopupRegion(
                            id = "r1",
                            bounds = PopupBounds(-0.5f, -1.5f, 0.5f, -0.5f),
                            action = PopupAction(PopupActionType.TEXT, "い"),
                            label = "い",
                        ),
                    ),
                ),
            ),
        )
        val popupController = PopupMapInputController(
            config = config,
            windowAnchor = { host },
            transform = { it },
            onPress = {},
            onSelection = { _, _ -> },
            onCommit = { _, _ -> },
            onCancel = {},
            options = PopupMapInputOptions(presentation = PopupMapPresentation.AROUND_KEY),
        )
        popupController.attach(popupView)
        assertNotNull(getOnTouchListener(popupView))
        // setOptions must NOT detach the touch listener.
        popupController.setOptions(PopupMapInputOptions(presentation = PopupMapPresentation.GUIDE_ABOVE_KEY))
        assertNotNull("PopupMapInputController.setOptions() must keep touch listener attached", getOnTouchListener(popupView))
        popupController.cancel()
        assertNull("PopupMapInputController.cancel() must clear OnTouchListener", getOnTouchListener(popupView))
        assertNull(ReflectionHelpers.getField<Any?>(popupController, "anchor"))
    }

    @Test
    fun standardFlickInputControllerRemovesSkinGuideFromOverlayEvenWhenDetached() {
        val (activity, themed) = createThemedContext()
        val host = FrameLayout(themed).also { activity.setContentView(it) }
        val keyView = View(themed)
        val lp = FrameLayout.LayoutParams(60, 60).apply {
            leftMargin = 100
            topMargin = 140
        }
        host.addView(keyView, lp)
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
        val decorRoot = keyView.rootView as ViewGroup
        decorRoot.measure(
            View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(470, View.MeasureSpec.EXACTLY),
        )
        decorRoot.layout(0, 0, 320, 470)

        val controller = StandardFlickInputController(themed).apply {
            applyPopupViewStyle(
                PopupViewStyle(
                    sizeScalePercent = 100,
                    textSizeSp = 19f,
                    skinId = KeyboardSkinId.CUPERTINO_LIGHT,
                ),
            )
            attach(
                keyView,
                mapOf(
                    FlickDirection.TAP to "あ",
                    FlickDirection.UP_LEFT_FAR to "い",
                    FlickDirection.UP to "う",
                    FlickDirection.UP_RIGHT_FAR to "え",
                    FlickDirection.DOWN to "お",
                ),
                SegmentedBackgroundDrawable("あ", 0, 0, 0, 0f),
            )
        }

        val skin = KeyboardSkinRegistry.find(KeyboardSkinId.CUPERTINO_LIGHT)!!
        val guide = SkinGuidePopup(themed)
        guide.show(
            anchor = keyView,
            skin = skin,
            labels = mapOf(
                PopupDirection.CENTER to "あ",
                PopupDirection.LEFT to "い",
                PopupDirection.TOP to "う",
                PopupDirection.RIGHT to "え",
                PopupDirection.BOTTOM to "お",
            ),
            textSizeSp = 19f,
        )
        ReflectionHelpers.setField(controller, "skinGuidePopup", guide)
        ReflectionHelpers.setField(controller, "anchorView", keyView)
        assertNotNull(ReflectionHelpers.getField<ViewGroup?>(guide, "owner"))

        // Simulate detach before controller.cancel() (the old leak path where content.isAttachedToWindow becomes false).
        host.removeView(keyView)
        controller.cancel()
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertNull(
            "SkinGuidePopup.owner must be cleared even if cancel() runs after detach",
            ReflectionHelpers.getField<ViewGroup?>(guide, "owner"),
        )
        assertFalse(guide.isShowing)
    }

    @Test
    fun flickKeyboardViewUpdateDynamicKeyRemovesReplacedViewFromDynamicKeyMap() {
        val (activity, themed) = createThemedContext()
        val host = FrameLayout(themed).also { activity.setContentView(it) }
        val keyboard = FlickKeyboardView(themed).also { host.addView(it) }

        val layout = KeyboardDefaultLayouts.createFinalLayout(
            KeyboardInputMode.entries.first(),
            emptyMap(),
            "flick",
            "sumire",
        )
        keyboard.setKeyboard(layout)

        val map = ReflectionHelpers.getField<IdentityHashMap<View, Any>>(keyboard, "viewToDynamicKeyInfo")
        val dynamicKeyMap = ReflectionHelpers.getField<MutableMap<String, Any>>(keyboard, "dynamicKeyMap")
        // Find a dynamic key whose states toggle between AppCompatImageButton and text button.
        var matchedKeyId: String? = null
        var firstStateIdx = -1
        var secondStateIdx = -1
        for ((keyId, info) in dynamicKeyMap) {
            val keyData = ReflectionHelpers.getField<KeyData>(info, "keyData")
            val states = keyData.dynamicStates.orEmpty()
            var imageIdx = -1
            var textIdx = -1
            states.indices.forEach { idx ->
                keyboard.updateDynamicKey(keyId, idx)
                val v = ReflectionHelpers.getField<View>(info, "view")
                if (v is AppCompatImageButton) imageIdx = idx else textIdx = idx
            }
            if (imageIdx >= 0 && textIdx >= 0) {
                matchedKeyId = keyId
                firstStateIdx = imageIdx
                secondStateIdx = textIdx
                break
            }
        }
        assertNotNull("Expected Sumire layout to contain a dynamic key toggling image and text views", matchedKeyId)
        val keyId = matchedKeyId!!
        val info = dynamicKeyMap[keyId]!!

        keyboard.updateDynamicKey(keyId, firstStateIdx)
        val sizeBefore = map.size
        val iconView = ReflectionHelpers.getField<View>(info, "view")
        assertTrue(map.containsKey(iconView))

        keyboard.updateDynamicKey(keyId, secondStateIdx)
        val textView = ReflectionHelpers.getField<View>(info, "view")
        assertTrue("Expected View replacement when switching icon -> text", textView !== iconView)
        assertEquals("Replaced view must not accumulate in viewToDynamicKeyInfo", sizeBefore, map.size)
        assertFalse("Old detached view must be removed from viewToDynamicKeyInfo", map.containsKey(iconView))
        assertTrue("New view must be registered in viewToDynamicKeyInfo", map.containsKey(textView))
        assertNull("Old detached view must have its OnTouchListener cleared", getOnTouchListener(iconView))
        org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun flickKeyboardViewCancelsControllersWhenAncestorContainerIsHidden() {
        val (activity, themed) = createThemedContext()
        val host = FrameLayout(themed).also { activity.setContentView(it) }
        val keyboard = FlickKeyboardView(themed).also { host.addView(it) }

        val layout = KeyboardDefaultLayouts.createFinalLayout(
            KeyboardInputMode.entries.first(),
            emptyMap(),
            "flick",
            "sumire",
        )
        keyboard.setKeyboard(layout)

        val controllers = ReflectionHelpers.getField<MutableList<*>>(keyboard, "crossFlickControllers")
        assertTrue(controllers.isNotEmpty())

        // Hiding ancestor container (changedView != keyboard) must also dispose controllers.
        host.visibility = View.GONE
        assertTrue("Hiding ancestor must clear active controllers", controllers.isEmpty())

        // Showing ancestor again must restore controllers cleanly.
        host.visibility = View.VISIBLE
        assertTrue("Showing ancestor must restore controllers", controllers.isNotEmpty())
    }
}
