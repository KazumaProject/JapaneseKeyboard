package com.kazumaproject.adaptive_keyboard

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveTenKeyView
import com.kazumaproject.core.domain.flick.FlickTextPreviewEvent
import com.kazumaproject.core.domain.flick.MutableRuntimeGestureSettingsSource
import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.listener.FlickListener
import com.kazumaproject.core.domain.listener.LongPressListener
import com.kazumaproject.core.domain.listener.QWERTYKeyListener
import com.kazumaproject.core.domain.qwerty.QWERTYKey
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.InputMode
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdaptiveOverlappingTouchTest {
    private val now = SystemClock.uptimeMillis()
    private val qwertyProfile = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.QWERTY).first()
    private val released = mutableListOf<QWERTYKey>()
    private val held = mutableListOf<QWERTYKey>()
    private val text = StringBuilder()

    private fun View.touch(action: Int, vararg pointers: Pair<Int, AdaptiveKeySpec>, index: Int = 0) {
        val event = MotionEvent.obtain(
            now, SystemClock.uptimeMillis(), action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            pointers.size,
            pointers.map { (pointer, _) ->
                MotionEvent.PointerProperties().apply {
                    id = pointer
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }.toTypedArray(),
            pointers.map { (_, key) ->
                MotionEvent.PointerCoords().apply {
                    x = width * key.x
                    y = height * key.y
                }
            }.toTypedArray(),
            0, 0, 1f, 1f, 0, 0, 0, 0,
        )
        try {
            dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun qwerty() = AdaptiveQwertyView(RuntimeEnvironment.getApplication()).apply {
        layout(0, 0, 600, 320)
        setOnQWERTYKeyListener(object : QWERTYKeyListener {
            override fun onPressedQWERTYKey(qwertyKey: QWERTYKey) = Unit
            override fun onLongPressQWERTYKey(qwertyKey: QWERTYKey) { held += qwertyKey }
            override fun onFlickUPQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) = Unit
            override fun onFlickDownQWERTYKey(qwertyKey: QWERTYKey, character: Char) = Unit
            override fun onReleasedQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) {
                released += qwertyKey
                if (tap != null) text.append(tap)
            }
        })
    }

    private fun View.hold(key: AdaptiveKeySpec) {
        val finger = 4 to key
        touch(MotionEvent.ACTION_DOWN, finger)
        shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
        touch(MotionEvent.ACTION_UP, finger)
    }

    @Test
    fun qwertyOnlyConsumesLongPressesWithAnAction() {
        with(qwerty()) {
            bindRuntimeGestureSettings(MutableRuntimeGestureSettingsSource().apply {
                update(longPressTimeoutMillis = 100)
            })
            hold(qwertyProfile.keyById(AdaptivePresets.KEY_ID_SYM)!!)
            hold(qwertyProfile.keyById(AdaptivePresets.KEY_ID_ENTER)!!)
            hold(qwertyProfile.keyById(AdaptivePresets.KEY_ID_SPACE)!!)
            hold(qwertyProfile.keyById(AdaptivePresets.KEY_ID_DELETE)!!)
            hold(qwertyProfile.keyById(AdaptivePresets.KEY_ID_GLOBE)!!)
        }
        assertEquals(
            listOf(QWERTYKey.QWERTYKeySwitchMode, QWERTYKey.QWERTYKeyReturn, QWERTYKey.QWERTYKeySpace),
            released,
        )
        assertEquals(listOf(QWERTYKey.QWERTYKeyDelete, QWERTYKey.QWERTYKeySwitchDefaultLayout), held)
    }

    @Test
    fun tenkeyOnlyConsumesLongPressesWithAnAction() {
        val profile = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY).first()
        val keys = AdaptivePresets.tenkeyLayout(profile.keys, useThreeStateKeyboard = false)
        val taps = mutableListOf<Key>()
        val longPresses = mutableListOf<Key>()
        with(AdaptiveTenKeyView(RuntimeEnvironment.getApplication())) {
            layout(0, 0, 600, 320)
            keyAppearance = keyAppearance.copy(useThreeStateKeyboard = false)
            bindRuntimeGestureSettings(MutableRuntimeGestureSettingsSource().apply {
                update(longPressTimeoutMillis = 100)
            })
            setOnFlickListener(object : FlickListener {
                override fun onFlick(gestureType: GestureType, key: Key, char: Char?) {
                    if (gestureType == GestureType.Tap) taps += key
                }
            })
            setOnLongPressListener(object : LongPressListener {
                override fun onLongPress(key: Key) { longPresses += key }
            })
            fun hold(id: String) = hold(keys.single { it.id == id })
            hold(AdaptivePresets.KEY_ID_NUMBER)
            assertEquals(InputMode.ModeNumber, inputMode)
            hold(AdaptivePresets.KEY_ID_MODE)
            assertEquals(InputMode.ModeJapanese, inputMode)
            hold(AdaptivePresets.KEY_ID_ENTER)
            hold(AdaptivePresets.KEY_ID_SYM)
            hold(AdaptivePresets.KEY_ID_PREV)
            hold(AdaptivePresets.KEY_ID_CURSOR_LEFT)
            hold(AdaptivePresets.KEY_ID_CURSOR_RIGHT)
            hold(AdaptivePresets.KEY_ID_DELETE)
            hold(AdaptivePresets.KEY_ID_SPACE)
            hold(AdaptivePresets.KEY_ID_DAKUTEN)
            showImeSwitchIcon = false
            hold(AdaptivePresets.KEY_ID_DAKUTEN)
        }
        assertEquals(
            listOf(Key.SideKeyNumberMode, Key.SideKeyInputMode, Key.SideKeyEnter,
                Key.SideKeySymbol, Key.SideKeyPreviousChar, Key.KeyDakutenSmall),
            taps,
        )
        assertEquals(
            listOf(Key.SideKeyCursorLeft, Key.SideKeyCursorRight, Key.SideKeyDelete,
                Key.SideKeySpace, Key.KeyDakutenSmall),
            longPresses,
        )
    }

    @Test
    fun tenkeyShiftKeepsPreviewCaseThroughCommitPendingWithoutChangingRawInput() {
        val key = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY).first().keyById("ka")!!
        val selections = mutableListOf<String?>()
        with(AdaptiveTenKeyView(RuntimeEnvironment.getApplication())) {
            layout(0, 0, 600, 320)
            inputMode = InputMode.ModeEnglish
            setOnFlickTextPreviewListener { event ->
                when (event) {
                    is FlickTextPreviewEvent.Started -> selections += event.selection.text
                    is FlickTextPreviewEvent.Changed -> selections += event.selection.text
                    is FlickTextPreviewEvent.CommitPending -> selections += event.selection.text
                    else -> Unit
                }
            }
            setOnFlickListener(object : FlickListener {
                override fun onFlick(gestureType: GestureType, key: Key, char: Char?) {
                    if (char != null) text.append(char)
                }
            })
            for (shift in listOf("⬆", "⇪", "⇧")) {
                englishShiftLabel = shift
                val left = 4 to key.copy(x = key.x - 0.15f)
                touch(MotionEvent.ACTION_DOWN, 4 to key)
                touch(MotionEvent.ACTION_MOVE, left)
                touch(MotionEvent.ACTION_UP, left)
            }
        }
        assertEquals(listOf("A", "B", "B", "A", "B", "B", "a", "b", "b"), selections)
        // IMEService applies Shift to the raw character from the flick listener.
        assertEquals("bbb", text.toString())
    }

    @Test
    fun qwertyDeleteFlicksDoNotAlsoSendDeleteTaps() {
        val delete = qwertyProfile.keyById(AdaptivePresets.KEY_ID_DELETE)!!
        val actions = mutableListOf<String>()
        with(qwerty()) {
            setDeleteLeftFlickEnabled(true)
            setDeleteUpFlickEnabled(true)
            setDeleteDownFlickEnabled(true)
            setOnDeleteLeftFlickListener { actions += "left" }
            setOnDeleteUpFlickListener { actions += "up" }
            setOnDeleteDownFlickListener { actions += "down" }
            for ((dx, dy) in listOf(-0.14f to 0f, 0f to -0.25f, 0f to 0.25f)) {
                touch(MotionEvent.ACTION_DOWN, 4 to delete)
                val end = 4 to delete.copy(x = delete.x + dx, y = delete.y + dy)
                touch(MotionEvent.ACTION_MOVE, end)
                touch(MotionEvent.ACTION_UP, end)
            }
        }
        assertEquals(listOf("left", "up", "down"), actions)
        assertEquals(emptyList<QWERTYKey>(), released)
    }

    @Test
    fun qwertySpaceFlickHonorsEachModeEvenWithoutMoveEvents() {
        val space = qwertyProfile.keyById(AdaptivePresets.KEY_ID_SPACE)!!
        val modes = mutableListOf<Boolean>()
        with(qwerty()) {
            setOnSpaceUpFlickListener { modes += romajiMode }
            for (romajiEnabled in listOf(true, false)) {
                setSpaceUpFlickEnabled(romajiEnabled)
                setEnglishSpaceUpFlickEnabled(!romajiEnabled)
                for (romaji in listOf(true, false)) {
                    romajiMode = romaji
                    touch(MotionEvent.ACTION_DOWN, 4 to space)
                    touch(MotionEvent.ACTION_UP, 4 to space.copy(y = space.y - 0.25f))
                }
            }
        }
        assertEquals(listOf(true, false), modes)
        assertEquals(List(2) { QWERTYKey.QWERTYKeySpace }, released)
    }

    @Test
    fun qwertyIndependentDeleteFlickCanBeCanceledAndDisabled() {
        val delete = qwertyProfile.keyById(AdaptivePresets.KEY_ID_DELETE)!!
        val left = 4 to delete.copy(x = delete.x - 0.14f)
        var flicks = 0
        with(qwerty()) {
            bindRuntimeGestureSettings(MutableRuntimeGestureSettingsSource().apply {
                update(independentMultiTouchEnabled = true)
            })
            setDeleteLeftFlickEnabled(true)
            setOnDeleteLeftFlickListener { flicks++ }
            touch(MotionEvent.ACTION_DOWN, 4 to delete)
            touch(MotionEvent.ACTION_MOVE, left)
            touch(MotionEvent.ACTION_CANCEL, left)
            assertEquals(0, flicks)
            touch(MotionEvent.ACTION_DOWN, 4 to delete)
            touch(MotionEvent.ACTION_UP, left)
            assertEquals(1, flicks)
            setDeleteLeftFlickEnabled(false)
            touch(MotionEvent.ACTION_DOWN, 4 to delete)
            touch(MotionEvent.ACTION_UP, left)
        }
        assertEquals(1, flicks)
        assertEquals(listOf(QWERTYKey.QWERTYKeyDelete), released)
    }

    @Test
    fun overlappingQwertyLettersAreEmittedOnceInPressOrder() {
        val k = 4 to qwertyProfile.keyById("k")!!
        val a = 8 to qwertyProfile.keyById("a")!!
        with(qwerty()) {
            touch(MotionEvent.ACTION_DOWN, k)
            touch(MotionEvent.ACTION_POINTER_DOWN, k, a, index = 1)
            touch(MotionEvent.ACTION_POINTER_UP, k, a)
            touch(MotionEvent.ACTION_UP, a)
        }
        assertEquals("ka", text.toString())
    }

    @Test
    fun overlappingShiftAndLetterConsumeShiftOnceEvenIfLetterIsReleasedFirst() {
        val shift = 4 to qwertyProfile.keyById(AdaptivePresets.KEY_ID_SHIFT)!!
        val a = 8 to qwertyProfile.keyById("a")!!
        with(qwerty()) {
            touch(MotionEvent.ACTION_DOWN, shift)
            touch(MotionEvent.ACTION_POINTER_DOWN, shift, a, index = 1)
            touch(MotionEvent.ACTION_POINTER_UP, shift, a, index = 1)
            touch(MotionEvent.ACTION_UP, shift)
            touch(MotionEvent.ACTION_DOWN, a)
            touch(MotionEvent.ACTION_UP, a)
        }
        assertEquals("Aa", text.toString())
    }

    @Test
    fun overlappingFlickAndTapUseTheirOwnPointerCoordinates() {
        val profile = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY).first()
        val ka = profile.keyById("ka")!!
        val start = 7 to ka
        val flick = 7 to ka.copy(x = ka.x - 0.14f)
        val a = 2 to profile.keyById("a")!!
        with(AdaptiveTenKeyView(RuntimeEnvironment.getApplication())) {
            layout(0, 0, 600, 320)
            setOnFlickListener(object : FlickListener {
                override fun onFlick(gestureType: GestureType, key: Key, char: Char?) {
                    if (char != null) text.append(char)
                }
            })
            touch(MotionEvent.ACTION_DOWN, start)
            touch(MotionEvent.ACTION_POINTER_DOWN, a, flick)
            touch(MotionEvent.ACTION_POINTER_UP, a, flick, index = 1)
            touch(MotionEvent.ACTION_UP, a)
        }
        assertEquals("きあ", text.toString())
    }

    @Test
    fun cancellationOnlyDropsTheFingerStillBeingTracked() {
        val k = 4 to qwertyProfile.keyById("k")!!
        val a = 8 to qwertyProfile.keyById("a")!!
        with(qwerty()) {
            touch(MotionEvent.ACTION_DOWN, k)
            touch(MotionEvent.ACTION_POINTER_DOWN, k, a, index = 1)
            touch(MotionEvent.ACTION_CANCEL, k, a)
            touch(MotionEvent.ACTION_DOWN, k)
            touch(MotionEvent.ACTION_UP, k)
        }
        assertEquals("kk", text.toString())
    }

    @Test
    fun keyboardSwitchKeepsExclusiveControlOfTheGesture() {
        val globe = 4 to qwertyProfile.keyById(AdaptivePresets.KEY_ID_GLOBE)!!
        val a = 8 to qwertyProfile.keyById("a")!!
        with(qwerty()) {
            touch(MotionEvent.ACTION_DOWN, globe)
            touch(MotionEvent.ACTION_POINTER_DOWN, globe, a, index = 1)
            touch(MotionEvent.ACTION_POINTER_UP, globe, a)
            touch(MotionEvent.ACTION_UP, a)
        }
        assertEquals(listOf(QWERTYKey.QWERTYKeySwitchDefaultLayout), released)
    }

    @Test
    fun tenkeyModeKeyCyclesOrReturnsToTheLanguageThatOpenedNumbers() {
        val profile = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY).first()
        val sideKeys = AdaptivePresets.tenkeyLayout(profile.keys, useThreeStateKeyboard = false)
        val mode = sideKeys.single { it.id == AdaptivePresets.KEY_ID_MODE }
        val numbers = sideKeys.single { it.id == AdaptivePresets.KEY_ID_NUMBER }
        with(AdaptiveTenKeyView(RuntimeEnvironment.getApplication())) {
            layout(0, 0, 600, 320)
            fun tap(key: AdaptiveKeySpec, expected: InputMode) {
                touch(MotionEvent.ACTION_DOWN, 0 to key)
                touch(MotionEvent.ACTION_UP, 0 to key)
                assertEquals(expected, inputMode)
            }
            tap(mode, InputMode.ModeEnglish)
            tap(mode, InputMode.ModeNumber)
            tap(mode, InputMode.ModeJapanese)
            keyAppearance = keyAppearance.copy(useThreeStateKeyboard = false)
            tap(numbers, InputMode.ModeNumber)
            tap(mode, InputMode.ModeJapanese)
            tap(mode, InputMode.ModeEnglish)
            tap(numbers, InputMode.ModeNumber)
            tap(mode, InputMode.ModeEnglish)
            tap(mode, InputMode.ModeJapanese)
            var openedQwerty = 0
            onQwertyNumberRequested = { openedQwerty++ }
            tap(numbers, InputMode.ModeJapanese)
            assertEquals(1, openedQwerty)
        }
    }

    @Test
    fun tenkeySpecialFlicksReachTheImeWithTheirDirection() {
        val profile = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY).first()
        val gestures = mutableListOf<Pair<Key, GestureType>>()
        with(AdaptiveTenKeyView(RuntimeEnvironment.getApplication())) {
            layout(0, 0, 600, 320)
            setOnFlickListener(object : FlickListener {
                override fun onFlick(gestureType: GestureType, key: Key, char: Char?) {
                    if (gestureType != GestureType.Down) gestures += key to gestureType
                }
            })
            fun flick(id: String, dx: Float, dy: Float) {
                val origin = profile.keyById(id)!!
                val end = origin.copy(x = origin.x + dx, y = origin.y + dy)
                touch(MotionEvent.ACTION_DOWN, 0 to origin)
                touch(MotionEvent.ACTION_MOVE, 0 to end)
                touch(MotionEvent.ACTION_UP, 0 to end)
            }
            flick(AdaptivePresets.KEY_ID_DELETE, -0.15f, 0f)
            flick(AdaptivePresets.KEY_ID_SPACE, -0.15f, 0f)
            flick(AdaptivePresets.KEY_ID_CURSOR_LEFT, 0f, -0.25f)
            flick(AdaptivePresets.KEY_ID_CURSOR_RIGHT, 0f, 0.25f)
            flick(AdaptivePresets.KEY_ID_DAKUTEN, 0.15f, 0f)
        }
        assertEquals(
            listOf(
                Key.SideKeyDelete to GestureType.FlickLeft,
                Key.SideKeySpace to GestureType.FlickLeft,
                Key.SideKeyCursorLeft to GestureType.FlickTop,
                Key.SideKeyCursorRight to GestureType.FlickBottom,
                Key.KeyDakutenSmall to GestureType.FlickRight,
            ),
            gestures,
        )
    }
}
