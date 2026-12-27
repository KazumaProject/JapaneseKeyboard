package com.kazumaproject.custom_keyboard.view

import com.kazumaproject.custom_keyboard.data.KeyboardLayoutOrigin
import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import com.kazumaproject.core.data.popup.FlickPopupViewStyleSet
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.custom_keyboard.data.*
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlickKeyboardViewLifecycleTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val host = FrameLayout(activity).also { activity.setContentView(it) }
    private val events = mutableListOf<KeyAction>()
    private val holds = mutableListOf<KeyAction>()
    private val holdReleases = mutableListOf<KeyAction>()
    private val holdCancels = mutableListOf<KeyAction>()
    private val keyboard = FlickKeyboardView(ContextThemeWrapper(activity,
        com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)).apply {
        setLongPressTimeout(100)
        setOnKeyboardActionListener(object : FlickKeyboardView.OnKeyboardActionListener {
            override fun onPress(action: KeyAction) = Unit
            override fun onAction(action: KeyAction, isFlick: Boolean) { events += action }
            override fun onActionLongPress(action: KeyAction) { holds += action }
            override fun onActionUpAfterLongPress(action: KeyAction) { holdReleases += action }
            override fun onFlickDirectionChanged(direction: FlickDirection) = Unit
            override fun onFlickActionLongPress(action: KeyAction) { holds += action }
            override fun onFlickActionUpAfterLongPress(action: KeyAction, isFlick: Boolean) { holdReleases += action }
            override fun onLongPressActionCanceled(action: KeyAction) { holdCancels += action }
        })
    }.also { host.addView(it) }

    @Test fun all54SumireLayoutsKeepEveryKeysTapAfterHideAndReuse() {
        for (mode in KeyboardInputMode.entries) {
            for (method in listOf("toggle", "flick", "switch-mode-effective")) {
                for (style in listOf("default", "circle", "second-flick", "center-guide-flick", "sumire")) {
                    val scenario = "$mode/$method/$style"
                    val layout = KeyboardDefaultLayouts.createFinalLayout(mode, emptyMap(), method, style)
                    install(layout)
                    tapAllKeys()
                    val expected = events.toList()
                    assertTrue("$scenario has no working keys", expected.isNotEmpty())
                    events.clear()
                    val children = (0 until keyboard.childCount).map(keyboard::getChildAt)
                    keyboard.visibility = View.GONE
                    idle(500)
                    assertTrue("$scenario emitted input while hidden", events.isEmpty())
                    keyboard.visibility = View.VISIBLE
                    keyboard.setKeyboard(layout, origin = KeyboardLayoutOrigin.BUILT_IN)
                    children.forEachIndexed { index, key -> assertSame(scenario, key, keyboard.getChildAt(index)) }
                    tapAllKeys()
                    assertEquals(scenario, expected, events)
                    events.clear()
                }
            }
        }
    }

    @Test fun normalAndCrossFlickLongPressWorkAfterRepeatedHideShowWithoutDuplicateHandlers() {
        for (type in listOf(KeyType.NORMAL, KeyType.CROSS_FLICK)) {
            install(actionLayout(type))
            repeat(3) {
                keyboard.visibility = View.INVISIBLE
                keyboard.visibility = View.VISIBLE
                hold(0)
                assertEquals(listOf(KeyAction.Paste), holds)
                holds.clear()
                tap(0)
                assertEquals(listOf(KeyAction.Paste), events)
                events.clear()
            }
        }
    }

    @Test fun all54SumireLayoutsKeepEveryKeysLongPressAfterHide() {
        for (mode in KeyboardInputMode.entries) {
            for (method in listOf("toggle", "flick", "switch-mode-effective")) {
                for (style in listOf("default", "circle", "second-flick", "center-guide-flick", "sumire")) {
                    val scenario = "$mode/$method/$style"
                    install(KeyboardDefaultLayouts.createFinalLayout(mode, emptyMap(), method, style))
                    holdAllKeys()
                    val expectedActions = events.toList()
                    val expectedHolds = holds.toList()
                    assertTrue("$scenario has no long-press output", expectedActions.isNotEmpty() || expectedHolds.isNotEmpty())
                    events.clear()
                    holds.clear()
                    keyboard.visibility = View.GONE
                    idle(500)
                    assertTrue("$scenario emitted input while hidden", events.isEmpty() && holds.isEmpty())
                    keyboard.visibility = View.VISIBLE
                    holdAllKeys()
                    assertEquals("$scenario committed actions", expectedActions, events)
                    assertEquals("$scenario long-press actions", expectedHolds, holds)
                }
            }
        }
    }

    @Test fun detachReattachRestoresTheFirstTapWithoutReplacingKeys() {
        install(actionLayout(KeyType.NORMAL))
        val key = keyboard.getChildAt(0)
        host.removeView(keyboard)
        host.addView(keyboard)
        measure()
        tap(0)
        assertSame(key, keyboard.getChildAt(0))
        assertEquals(listOf(KeyAction.Paste), events)
    }

    @Test fun changingPopupSkinRestoresTapAndLongPressImmediately() {
        install(actionLayout(KeyType.NORMAL))
        val key = keyboard.getChildAt(0)
        val style = PopupViewStyle(100, 20f, skinId = KeyboardSkinId.CUPERTINO_CLASSIC)
        keyboard.applyPopupViewStyleSet(FlickPopupViewStyleSet(style, style, style, style))
        tap(0)
        hold(0)
        assertSame(key, keyboard.getChildAt(0))
        assertEquals(listOf(KeyAction.Paste), events)
        assertEquals(listOf(KeyAction.Paste), holds)
    }

    @Test fun hidingPressedKeyCancelsInputAndPendingLongPress() {
        for (type in listOf(KeyType.NORMAL, KeyType.CROSS_FLICK)) {
            install(actionLayout(type))
            val key = keyboard.getChildAt(0)
            touch(MotionEvent.ACTION_DOWN, key)
            keyboard.visibility = View.GONE
            idle(500)
            keyboard.visibility = View.VISIBLE
            touch(MotionEvent.ACTION_UP, key)
            assertTrue(events.isEmpty())
            assertTrue(holds.isEmpty())
            tap(0)
            assertEquals(listOf(KeyAction.Paste), events)
            events.clear()
        }
    }

    @Test fun specialKeyLongPressUsesConfiguredTimeoutAndConsumesRelease() {
        val shortcut = KeyAction.MoveToCustomKeyboard("target")
        for (type in listOf(KeyType.NORMAL, KeyType.CROSS_FLICK)) {
            val layout = actionLayout(type)
            val keyData = layout.keys.single().copy(
                isSpecialKey = true,
                longPressAction = shortcut
            )
            install(layout.copyWithKeys(listOf(keyData)), KeyboardLayoutOrigin.CUSTOM)
            val key = keyboard.getChildAt(0)

            touch(MotionEvent.ACTION_DOWN, key)
            idle(99)
            assertTrue(events.isEmpty())
            idle(1)
            assertEquals(listOf(shortcut), events)
            idle(200)
            touch(MotionEvent.ACTION_UP, key)
            assertEquals(listOf(shortcut), events)
            assertTrue(holds.isEmpty())

            tap(0)
            assertEquals(listOf(shortcut, KeyAction.Paste), events)
        }
    }

    @Test fun normalKeysKeepTextOutputWithAnOldLongPressAction() {
        for (type in listOf(KeyType.QWERTY, KeyType.PETAL_FLICK)) {
            val keyData = KeyData(
                label = "あ",
                row = 0,
                column = 0,
                isFlickable = type == KeyType.PETAL_FLICK,
                action = KeyAction.Text("あ"),
                keyId = "character",
                keyType = type,
                longPressAction = KeyAction.MoveCustomKeyboardTab
            )
            val layout = KeyboardLayout(
                keys = listOf(keyData),
                flickKeyMaps = mapOf("character" to listOf(mapOf(FlickDirection.TAP to FlickAction.Input("あ")))),
                columnCount = 1,
                rowCount = 1,
                longPressFlickKeyMaps = mapOf("character" to mapOf(FlickDirection.TAP to "ぁ"))
            )
            install(layout, KeyboardLayoutOrigin.CUSTOM)

            hold(0)

            val expectedOutput = if (type == KeyType.PETAL_FLICK) "ぁ" else "あ"
            assertEquals(type.name, listOf(KeyAction.Text(expectedOutput)), events)
        }
    }

    @Test fun movingBeforeTimeoutAndCancelingDoNotDispatchAssignedLongPress() {
        val layout = actionLayout(KeyType.CROSS_FLICK)
        val keyData = layout.keys.single().copy(
            isSpecialKey = true,
            longPressAction = KeyAction.MoveCustomKeyboardTab
        )
        val flicks = mapOf(
            FlickDirection.TAP to FlickAction.Action(KeyAction.Paste),
            FlickDirection.UP to FlickAction.Action(KeyAction.Copy)
        )
        install(
            layout.copyWithKeys(listOf(keyData)).copy(flickKeyMaps = mapOf("paste" to listOf(flicks))),
            KeyboardLayoutOrigin.CUSTOM
        )
        val key = keyboard.getChildAt(0)

        touch(MotionEvent.ACTION_DOWN, key)
        touch(MotionEvent.ACTION_MOVE, key, dy = -200f)
        touch(MotionEvent.ACTION_UP, key, dy = -200f)
        idle(150)
        assertEquals(listOf(KeyAction.Copy), events)

        touch(MotionEvent.ACTION_DOWN, key)
        touch(MotionEvent.ACTION_MOVE, key, dy = -200f)
        idle(150)
        assertEquals(listOf(KeyAction.Copy), events)
        touch(MotionEvent.ACTION_CANCEL, key)

        touch(MotionEvent.ACTION_DOWN, key)
        touch(MotionEvent.ACTION_CANCEL, key)
        idle(150)
        assertEquals(listOf(KeyAction.Copy), events)

        touch(MotionEvent.ACTION_DOWN, key)
        keyboard.visibility = View.GONE
        idle(150)
        assertEquals(listOf(KeyAction.Copy), events)
    }

    @Test fun circularLongPressScopeIsRestoredAfterHideShow() {
        install(KeyboardDefaultLayouts.createFinalLayout(KeyboardInputMode.HIRAGANA,
            emptyMap(), "toggle", "sumire"))
        keyboard.visibility = View.GONE
        keyboard.visibility = View.VISIBLE
        val controller = field<List<Any>>(keyboard, "flickControllers").first()
        val info = field<List<Any>>(keyboard, "keyInfos").first { field<Any?>(it, "controller") === controller }
        touch(MotionEvent.ACTION_DOWN, field(info, "view"))
        idle(150)
        assertTrue(field(controller, "isLongPressModeActive"))
        touch(MotionEvent.ACTION_UP, field(info, "view"))
    }

    @Test fun customStickyAndFlickLongPressKeysRecoverAfterHide() {
        for (type in listOf(KeyType.STICKY_TWO_STEP_FLICK, KeyType.FLICK_LONG_PRESS)) {
            val key = KeyData("a", 0, 0, true, action = KeyAction.Text("a"), keyId = "a", keyType = type)
            install(KeyboardLayout(listOf(key), emptyMap(), 1, 1,
                twoStepFlickKeyMaps = mapOf("a" to mapOf(TfbiFlickDirection.TAP to mapOf(TfbiFlickDirection.TAP to "a")))))
            keyboard.visibility = View.GONE
            keyboard.visibility = View.VISIBLE
            tap(0)
            assertEquals(type.name, listOf(KeyAction.Text("a")), events)
            events.clear()
        }
    }

    @Test fun dynamicKeyUpdateWhileHiddenKeepsLatestActionAndDoesNotDuplicateControllers() {
        val layout = actionLayout(KeyType.CROSS_FLICK).copyWithKeys(listOf(
            KeyData("paste", 0, 0, false, KeyAction.Paste, keyId = "dynamic", isSpecialKey = true,
                keyType = KeyType.CROSS_FLICK, dynamicStates = listOf(
                    FlickAction.Action(KeyAction.Paste, "paste"), FlickAction.Action(KeyAction.Copy, "copy")))))
        install(layout.copy(flickKeyMaps = mapOf("dynamic" to listOf(mapOf(FlickDirection.TAP to FlickAction.Action(KeyAction.Paste))))))
        keyboard.visibility = View.GONE
        keyboard.updateDynamicKey("dynamic", 1)
        keyboard.visibility = View.VISIBLE
        tap(0)
        assertEquals(listOf(KeyAction.Copy), events)
        assertEquals(1, field<List<Any>>(keyboard, "crossFlickControllers").size)
    }

    @Test fun repeatableAssignedLongPressStartsContinuousHoldAndCleansUpOnReleaseCancelHideAndDetach() {
        val repeatableActions = listOf(
            KeyAction.MoveCursorLeft,
            KeyAction.MoveCursorRight,
            KeyAction.Delete
        )
        for (independent in listOf(false, true)) {
            keyboard.setIndependentMultiTouchEnabled(independent)
            for (type in listOf(KeyType.NORMAL, KeyType.CROSS_FLICK)) {
                for (assigned in repeatableActions) {
                    val base = actionLayout(type)
                    val keyData = base.keys.single().copy(
                        isSpecialKey = true,
                        longPressAction = assigned
                    )
                    val flicks = mapOf(
                        FlickDirection.TAP to FlickAction.Action(KeyAction.MoveCursorLeft),
                        FlickDirection.UP_RIGHT to FlickAction.Action(KeyAction.End)
                    )
                    install(
                        base.copyWithKeys(listOf(keyData)).copy(flickKeyMaps = mapOf("paste" to listOf(flicks))),
                        KeyboardLayoutOrigin.CUSTOM
                    )
                    val key = keyboard.getChildAt(0)

                    // 1) Normal hold -> move -> release: dispatches continuous hold + up, never one-shot onAction.
                    touch(MotionEvent.ACTION_DOWN, key)
                    idle(100)
                    assertTrue("independent=$independent type=$type assigned=$assigned", events.isEmpty())
                    assertEquals(listOf(assigned), holds)
                    assertTrue(key.isPressed)
                    touch(MotionEvent.ACTION_MOVE, key, dy = -200f)
                    touch(MotionEvent.ACTION_UP, key, dy = -200f)
                    assertTrue(events.isEmpty())
                    assertEquals(listOf(assigned), holdReleases)
                    assertFalse(key.isPressed)
                    assertNull(field<Any?>(keyboard, "longPressOwnerKeyData"))
                    assertTrue(field<Map<*, *>>(keyboard, "motionTargets").isEmpty())

                    // 2) Hold -> ACTION_CANCEL: dispatches cancel and leaves no tracked targets or owner ref.
                    holds.clear(); holdReleases.clear(); holdCancels.clear()
                    touch(MotionEvent.ACTION_DOWN, key)
                    idle(100)
                    assertTrue(key.isPressed)
                    touch(MotionEvent.ACTION_CANCEL, key)
                    assertTrue(holdCancels.contains(assigned))
                    assertFalse(key.isPressed)
                    assertNull(field<Any?>(keyboard, "longPressOwnerKeyData"))
                    assertTrue(field<Map<*, *>>(keyboard, "motionTargets").isEmpty())

                    // 3) Hold -> visibility GONE: cancels active repeat and leaves no leaked owner ref.
                    holds.clear(); holdReleases.clear(); holdCancels.clear()
                    touch(MotionEvent.ACTION_DOWN, key)
                    idle(100)
                    keyboard.visibility = View.GONE
                    assertTrue(holdCancels.contains(assigned))
                    assertFalse(key.isPressed)
                    assertNull(field<Any?>(keyboard, "longPressOwnerKeyData"))
                    assertTrue(field<Map<*, *>>(keyboard, "motionTargets").isEmpty())
                    keyboard.visibility = View.VISIBLE

                    // 4) Hold -> detach from window: cancels active repeat cleanly without leaking references.
                    holds.clear(); holdReleases.clear(); holdCancels.clear()
                    touch(MotionEvent.ACTION_DOWN, key)
                    idle(100)
                    host.removeView(keyboard)
                    assertTrue(holdCancels.contains(assigned))
                    assertFalse(key.isPressed)
                    assertNull(field<Any?>(keyboard, "longPressOwnerKeyData"))
                    assertTrue(field<Map<*, *>>(keyboard, "motionTargets").isEmpty())
                    host.addView(keyboard)
                    measure()

                    // 5) Hold -> setCursorMode(true): cancels active repeat cleanly even in non-independent mode.
                    holds.clear(); holdReleases.clear(); holdCancels.clear()
                    touch(MotionEvent.ACTION_DOWN, key)
                    idle(100)
                    keyboard.setCursorMode(true)
                    assertTrue(holdCancels.contains(assigned))
                    assertFalse(key.isPressed)
                    assertNull(field<Any?>(keyboard, "longPressOwnerKeyData"))
                    keyboard.setCursorMode(false)
                    touch(MotionEvent.ACTION_UP, key)
                }
            }
        }
        keyboard.setIndependentMultiTouchEnabled(false)
    }

    @Test fun hidingParentStopsAssignedRepeatWithoutWaitingForFingerUp() {
        val base = actionLayout(KeyType.NORMAL)
        val key = base.keys.single().copy(isSpecialKey = true, longPressAction = KeyAction.Delete)
        install(base.copyWithKeys(listOf(key)), KeyboardLayoutOrigin.CUSTOM)
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 90f, 100f, 0)
        try {
            assertTrue(host.dispatchTouchEvent(down))
        } finally {
            down.recycle()
        }
        idle(100)
        assertEquals(listOf(KeyAction.Delete), holds)
        host.visibility = View.GONE
        assertEquals(listOf(KeyAction.Delete), holdCancels)
        assertFalse(keyboard.getChildAt(0).isPressed)
        assertTrue(field<Map<*, *>>(keyboard, "motionTargets").isEmpty())
        host.visibility = View.VISIBLE
        tap(0)
        assertEquals(listOf(KeyAction.Paste), events)
    }

    @Test fun hidingParentBeforeTimeoutCancelsBothAssignedAndDefaultHolds() {
        val base = actionLayout(KeyType.NORMAL)
        val key = base.keys.single().copy(isSpecialKey = true, longPressAction = KeyAction.Delete)
        for (showBeforeTimeout in listOf(true, false)) {
            host.visibility = View.GONE
            install(base.copyWithKeys(listOf(key)), KeyboardLayoutOrigin.CUSTOM)
            host.visibility = View.VISIBLE
            val view = keyboard.getChildAt(0)
            touch(MotionEvent.ACTION_DOWN, view)
            assertTrue(view.isPressed)
            idle(50)
            host.visibility = View.GONE
            if (showBeforeTimeout) host.visibility = View.VISIBLE
            idle(100)
            assertEquals("Reopened before timeout = $showBeforeTimeout", emptyList<KeyAction>(), holds)
            assertTrue(field<Map<*, *>>(keyboard, "motionTargets").isEmpty())
            assertFalse(view.isPressed)
        }
    }

    @Test fun initiallyHiddenKeyboardCanBeAttachedAndShown() {
        val attrs = Robolectric.buildAttributeSet().addAttribute(android.R.attr.visibility, "gone").build()
        val view = FlickKeyboardView(keyboard.context, attrs)
        host.addView(view)
        assertEquals(View.GONE, view.visibility)
        view.setKeyboard(actionLayout(KeyType.NORMAL), origin = KeyboardLayoutOrigin.CUSTOM)
        view.visibility = View.VISIBLE
        assertEquals(1, view.childCount)
        assertTrue(field<Map<*, *>>(view, "motionTargets").isEmpty())
    }

    @Test fun flexibleCrossFlickCursorLeftRepeatsWhenLongPressUnassignedAndOverridesOnlyWhenAssigned() {
        val baseKey = KeyData(
            label = "MoveCursorLeft",
            row = 0,
            column = 0,
            isFlickable = true,
            action = KeyAction.MoveCursorLeft,
            keyId = "cursor-left",
            isSpecialKey = true,
            keyType = KeyType.CROSS_FLICK,
            specialKeyColorStyle = SpecialKeyColorStyle.SPECIAL
        )
        val flicks = mapOf(
            FlickDirection.TAP to FlickAction.Action(KeyAction.MoveCursorLeft),
            FlickDirection.UP to FlickAction.Action(KeyAction.MoveCursorUp),
            FlickDirection.DOWN to FlickAction.Action(KeyAction.MoveCursorDown),
            FlickDirection.UP_LEFT to FlickAction.Action(KeyAction.Home),
            FlickDirection.UP_RIGHT to FlickAction.Action(KeyAction.End)
        )
        val flexibleUnassigned = KeyboardLayout(
            keys = listOf(baseKey),
            flickKeyMaps = mapOf("cursor-left" to listOf(flicks)),
            columnCount = 1,
            rowCount = 1,
            isFlexiblePlacementLayout = true
        )
        install(flexibleUnassigned, KeyboardLayoutOrigin.CUSTOM)
        hold(0)
        assertEquals(listOf(KeyAction.MoveCursorLeft), holds)
        assertEquals(listOf(KeyAction.MoveCursorLeft), holdReleases)
        assertTrue(events.isEmpty())

        val flexibleWithEndLongPress = flexibleUnassigned.copyWithKeys(
            listOf(baseKey.copy(longPressAction = KeyAction.End))
        ).copy(isFlexiblePlacementLayout = true)
        install(flexibleWithEndLongPress, KeyboardLayoutOrigin.CUSTOM)
        hold(0)
        assertEquals(listOf(KeyAction.End), events)
        assertTrue(holds.isEmpty())
    }

    private fun actionLayout(type: KeyType) = KeyboardLayout(
        listOf(KeyData("paste", 0, 0, false, KeyAction.Paste, keyId = "paste", keyType = type)),
        mapOf("paste" to listOf(mapOf(FlickDirection.TAP to FlickAction.Action(KeyAction.Paste)))), 1, 1)
    private fun install(layout: KeyboardLayout, origin: KeyboardLayoutOrigin = KeyboardLayoutOrigin.BUILT_IN) {
        keyboard.setKeyboard(layout, origin = origin)
        measure()
        events.clear()
        holds.clear()
        holdReleases.clear()
        holdCancels.clear()
    }
    private fun measure() {
        keyboard.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        keyboard.layout(0, 0, 1000, 800)
    }
    private fun tapAllKeys() { repeat(keyboard.childCount) { tap(it) }; idle(400) }
    private fun holdAllKeys() { repeat(keyboard.childCount) { hold(it); idle(400) } }
    private fun tap(index: Int) { val key = keyboard.getChildAt(index); touch(MotionEvent.ACTION_DOWN, key); touch(MotionEvent.ACTION_UP, key) }
    private fun hold(index: Int) { val key = keyboard.getChildAt(index); touch(MotionEvent.ACTION_DOWN, key); idle(150); touch(MotionEvent.ACTION_UP, key) }
    private fun touch(action: Int, key: View, dy: Float = 0f) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, key.left + key.width / 2f, key.top + key.height / 2f + dy, 0)
        keyboard.onTouchEvent(event)
        event.recycle()
    }
    private fun idle(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)
    @Suppress("UNCHECKED_CAST") private fun <T> field(target: Any, name: String): T =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target) as T
}
