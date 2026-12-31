package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.app.Application
import android.app.Activity
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.TextView
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.data.popup.FlickPopupViewStyleSet
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberListener
import com.kazumaproject.core.ui.delete_scrubber.DeleteScrubberStartInfo
import com.kazumaproject.core.ui.skin.SkinGuidePopup
import com.kazumaproject.core.ui.skin.PopupDirection
import com.kazumaproject.core.ui.key_window.KeyWindowLayout
import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.listener.FlickListener
import com.kazumaproject.core.domain.listener.LongPressListener
import com.kazumaproject.core.domain.listener.QWERTYKeyListener
import com.kazumaproject.core.domain.qwerty.QWERTYKey
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.custom_keyboard.data.*
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.gojuon_keyboard.GojuonKeyboardView
import com.kazumaproject.qwerty_keyboard.ui.QWERTYKeyboardView
import com.kazumaproject.tenkey.TenKey
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** Runs the same pointer streams through every actual keyboard recognizer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IndependentKeyboardTouchTest {
    private enum class Kind { TENKEY, GOJUON, QWERTY, CUSTOM }
    private data class Point(val x: Float, val y: Float)
    private data class Pointer(val id: Int, val point: Point)
    private class Keyboard(
        val view: View,
        val keys: List<View>,
        val names: List<String>,
        val committed: MutableList<String>,
        val longPresses: MutableList<String>,
        val enable: (Boolean) -> Unit,
        val dispatch: (MotionEvent) -> Unit
    )

    @Test fun legacyGojuonAcceptsANonzeroFirstPointerId() = checkNonzeroFirstPointer(Kind.GOJUON)
    @Test fun legacyTenKeyAcceptsANonzeroFirstPointerId() = checkNonzeroFirstPointer(Kind.TENKEY)

    private fun checkNonzeroFirstPointer(kind: Kind) {
        val k = keyboard(kind, enabled = false)
        val a = pointer(3, k.keys[0])
        send(k, MotionEvent.ACTION_DOWN, 0, a, realDispatch = true)
        send(k, MotionEvent.ACTION_UP, 0, a, realDispatch = true)
        assertEquals(k.names.take(1), k.committed)
    }

    @Test fun legacyGojuonTracksSparsePointerIdsWhenIndicesAndReleaseOrderChange() =
        checkSparsePointerIds(Kind.GOJUON)

    @Test fun legacyTenKeyTracksSparsePointerIdsWhenIndicesAndReleaseOrderChange() =
        checkSparsePointerIds(Kind.TENKEY)

    private fun checkSparsePointerIds(kind: Kind) {
        for (secondFirst in listOf(false, true)) {
            val k = keyboard(kind, enabled = false)
            val a = pointer(3, k.keys[0])
            val ka = pointer(9, k.keys[1])
            send(k, MotionEvent.ACTION_DOWN, 0, a, realDispatch = true)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, ka, realDispatch = true)
            assertEquals(k.names.take(1), k.committed)
            send(k, MotionEvent.ACTION_MOVE, 0, ka, a, realDispatch = true)
            send(k, MotionEvent.ACTION_POINTER_UP, if (secondFirst) 0 else 1, ka, a, realDispatch = true)
            send(k, MotionEvent.ACTION_UP, 0, if (secondFirst) a else ka, realDispatch = true)
            assertEquals(k.names.take(2), k.committed)
        }
    }

    @Test fun disabledAndDefaultKeepEagerCommitOnSecondFingerDown() {
        Kind.entries.forEach { kind ->
            for (explicitOff in listOf(false, true)) {
                val k = keyboard(kind, enabled = false, applySetting = explicitOff)
                val a = pointer(0, k.keys[0]); val b = pointer(1, k.keys[1])
                send(k, MotionEvent.ACTION_DOWN, 0, a)
                send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
                assertEquals("$kind default/off eagerly commits first", listOf(k.names[0]), k.committed)
                send(k, MotionEvent.ACTION_POINTER_UP, 1, a, b)
                send(k, MotionEvent.ACTION_UP, 0, a)
                assertEquals("$kind has no duplicate release", k.names.take(2), k.committed)
            }
        }
    }

    @Test fun enabledCommitsInEitherReleaseOrderAndKeepsOtherKeyPressed() {
        Kind.entries.forEach { kind ->
            for (newerFirst in listOf(false, true)) {
                val k = keyboard(kind)
                val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
                send(k, MotionEvent.ACTION_DOWN, 0, a)
                send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
                assertEquals("$kind no eager commit", emptyList<String>(), k.committed)
                assertTrue("$kind first key pressed", k.keys[0].isPressed)
                assertTrue("$kind second key pressed", k.keys[1].isPressed)
                send(k, MotionEvent.ACTION_POINTER_UP, if (newerFirst) 1 else 0, a, b)
                val remaining = if (newerFirst) a else b
                assertTrue("$kind remaining key pressed", k.keys[if (newerFirst) 0 else 1].isPressed)
                send(k, MotionEvent.ACTION_UP, 0, remaining)
                val expected = if (newerFirst) k.names.take(2).reversed() else k.names.take(2)
                assertEquals("$kind release order", expected, k.committed)
                assertFalse(k.keys[0].isPressed)
                assertFalse(k.keys[1].isPressed)
            }
        }
    }

    @Test fun sameKeySecondTouchIsIgnoredUntilItLifts() {
        Kind.entries.forEach { kind ->
            val k = keyboard(kind)
            val a = pointer(2, k.keys[0]); val duplicate = a.copy(id = 9)
            send(k, MotionEvent.ACTION_DOWN, 0, a)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, duplicate)
            send(k, MotionEvent.ACTION_POINTER_UP, 0, a, duplicate)
            assertEquals("$kind one commit", listOf(k.names[0]), k.committed)
            send(k, MotionEvent.ACTION_MOVE, 0, duplicate)
            send(k, MotionEvent.ACTION_UP, 0, duplicate)
            assertEquals("$kind ignored finger never commits", listOf(k.names[0]), k.committed)
        }
    }

    @Test fun threePointersRemainIndependentAfterIndicesChange() {
        Kind.entries.forEach { kind ->
            val k = keyboard(kind)
            val a = pointer(3, k.keys[0]); val b = pointer(7, k.keys[1]); val c = pointer(21, k.keys[2])
            send(k, MotionEvent.ACTION_DOWN, 0, a)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 2, a, b, c)
            send(k, MotionEvent.ACTION_POINTER_UP, 1, a, b, c)
            send(k, MotionEvent.ACTION_POINTER_UP, 1, a, c)
            send(k, MotionEvent.ACTION_UP, 0, a)
            assertEquals("$kind three pointers", listOf(k.names[1], k.names[2], k.names[0]), k.committed)
        }
    }

    @Test fun cancellationReleasesEveryKeyAndLongPressTimerWithoutCommitting() {
        Kind.entries.forEach { kind ->
            val k = keyboard(kind)
            val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
            send(k, MotionEvent.ACTION_DOWN, 0, a)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
            send(k, MotionEvent.ACTION_CANCEL, 0, a, b)
            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
            assertEquals("$kind canceled input", emptyList<String>(), k.committed)
            assertEquals("$kind canceled timers", emptyList<String>(), k.longPresses)
            assertTrue("$kind released visuals", k.keys.none { it.isPressed })
        }
    }

    @Test fun changingSettingMidStreamTakesEffectOnNextDown() {
        Kind.entries.forEach { kind ->
            val k = keyboard(kind)
            val a = pointer(0, k.keys[0]); val b = pointer(1, k.keys[1])
            send(k, MotionEvent.ACTION_DOWN, 0, a)
            k.enable(false)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
            assertTrue("$kind stream remains independent", k.committed.isEmpty())
            send(k, MotionEvent.ACTION_POINTER_UP, 1, a, b)
            send(k, MotionEvent.ACTION_UP, 0, a)
            assertEquals(k.names.take(2).reversed(), k.committed)
            k.committed.clear()
            send(k, MotionEvent.ACTION_DOWN, 0, a)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
            assertEquals("$kind next stream is legacy", listOf(k.names[0]), k.committed)
            send(k, MotionEvent.ACTION_CANCEL, 0, a, b)
        }
    }

    @Test fun heldFirstFingerCanStillFlickAfterSecondFingerStarts() {
        Kind.entries.forEach { kind ->
            val k = keyboard(kind)
            val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
            val flickA = a.copy(point = a.point.copy(y = a.point.y - 160))
            send(k, MotionEvent.ACTION_DOWN, 0, a)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
            send(k, MotionEvent.ACTION_MOVE, 0, flickA, b)
            assertTrue("$kind MOVE doesn't commit", k.committed.isEmpty())
            send(k, MotionEvent.ACTION_POINTER_UP, 1, flickA, b)
            send(k, MotionEvent.ACTION_UP, 0, flickA)
            assertEquals("$kind preserves first flick", listOf(k.names[1], k.names[0] + "↑"), k.committed)
        }
    }

    @Test fun releasingAnotherKeyDoesNotCancelTheHeldFingerLongPress() {
        val mainLooper = shadowOf(Looper.getMainLooper())
        listOf(Kind.TENKEY, Kind.GOJUON, Kind.QWERTY).forEach { kind ->
            val k = keyboard(kind)
            val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
            send(k, MotionEvent.ACTION_DOWN, 0, a)
            // Let Dispatchers.Main schedule the first finger's delay before measuring elapsed time.
            mainLooper.idle()
            mainLooper.idleFor(100, TimeUnit.MILLISECONDS)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
            send(k, MotionEvent.ACTION_POINTER_UP, 1, a, b)
            assertTrue("$kind no premature long press", k.longPresses.isEmpty())
            mainLooper.idleFor(901, TimeUnit.MILLISECONDS)
            assertEquals("$kind first timer still belongs to first finger",
                listOf(k.names[0]), k.longPresses.map { it.removePrefix("QWERTY") })
            assertTrue(k.keys[0].isPressed)
            send(k, MotionEvent.ACTION_CANCEL, 0, a)
        }
    }

    @Test fun realViewDispatchRoutesBothPointersToTheIndependentRecognizer() {
        Kind.entries.forEach { kind ->
            val k = keyboard(kind)
            val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
            send(k, MotionEvent.ACTION_DOWN, 0, a, realDispatch = true)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b, realDispatch = true)
            assertTrue("$kind real dispatch holds both", k.committed.isEmpty())
            send(k, MotionEvent.ACTION_POINTER_UP, 1, a, b, realDispatch = true)
            send(k, MotionEvent.ACTION_UP, 0, a, realDispatch = true)
            assertEquals("$kind real dispatch release order", k.names.take(2).reversed(), k.committed)
        }
    }

    @Test fun hidingKeyboardCancelsBothPointersAndTheirTimers() {
        Kind.entries.forEach { kind ->
            val k = keyboard(kind)
            val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
            send(k, MotionEvent.ACTION_DOWN, 0, a)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
            k.view.visibility = View.GONE
            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
            send(k, MotionEvent.ACTION_POINTER_UP, 1, a, b)
            send(k, MotionEvent.ACTION_UP, 0, a)
            assertTrue("$kind hidden keyboard has no commits", k.committed.isEmpty())
            assertTrue("$kind hidden keyboard has no long presses", k.longPresses.isEmpty())
            assertTrue("$kind hidden keyboard has no held keys", k.keys.none { it.isPressed })
        }
    }

    @Test fun qwertyCursorModeFollowsTheSpaceOwnerWhenItIsTheSecondPointer() {
        val k = keyboard(Kind.QWERTY)
        val keyboard = k.view as QWERTYKeyboardView
        val a = pointer(3, k.keys[0])
        val space = pointer(19, keyboard.findViewById(com.kazumaproject.qwerty_keyboard.R.id.key_space))
        send(k, MotionEvent.ACTION_DOWN, 0, a)
        send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, space)
        keyboard.setCursorMode(true)
        assertFalse("Cursor mode cancels the unrelated letter", k.keys[0].isPressed)
        val movedLetter = a.copy(point = a.point.copy(x = a.point.x + 60))
        send(k, MotionEvent.ACTION_MOVE, 0, movedLetter, space)
        assertTrue("The unrelated pointer cannot move the cursor", k.committed.isEmpty())
        val movedSpace = space.copy(point = space.point.copy(x = space.point.x + 60))
        send(k, MotionEvent.ACTION_MOVE, 0, movedLetter, movedSpace)
        assertEquals(listOf("KeyCursorRight"), k.committed)
        send(k, MotionEvent.ACTION_POINTER_UP, 1, movedLetter, movedSpace)
        send(k, MotionEvent.ACTION_UP, 0, movedLetter)
        assertEquals("Neither pointer adds a text tap", listOf("KeyCursorRight"), k.committed)
    }

    @Test fun generatedSumireLayoutAlsoCommitsThroughRealViewDispatchInReleaseOrder() {
        val layout = KeyboardDefaultLayouts.createFinalLayout(
            KeyboardInputMode.HIRAGANA, emptyMap(), "toggle", "default"
        )
        for (enabled in listOf(false, true)) {
            val k = keyboard(Kind.CUSTOM, enabled = enabled, customLayout = layout)
            val a = pointer(3, k.keys[0]); val ka = pointer(19, k.keys[1])
            send(k, MotionEvent.ACTION_DOWN, 0, a, realDispatch = true)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, ka, realDispatch = true)
            assertEquals(if (enabled) emptyList<String>() else listOf("あ"), k.committed)
            send(k, MotionEvent.ACTION_POINTER_UP, 1, a, ka, realDispatch = true)
            send(k, MotionEvent.ACTION_UP, 0, a, realDispatch = true)
            assertEquals(if (enabled) listOf("か", "あ") else listOf("あ", "か"), k.committed)
        }
    }

    private fun field(owner: Any, name: String): Any? =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)

    @Suppress("UNCHECKED_CAST")
    private fun popups(k: Keyboard): Map<Int, Any> = field(k.view, "pointerPopups") as Map<Int, Any>

    @Test fun flickPopupsKeepTheirOwnAnchorsAndOtherFingerSurvivesEitherReleaseOrder() {
        for (kind in listOf(Kind.TENKEY, Kind.GOJUON)) for (firstReleased in listOf(0, 1)) {
            val k = keyboard(kind, gojuonVowels = true)
            val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
            val upA = a.copy(point = a.point.copy(y = a.point.y - 80))
            val upB = b.copy(point = b.point.copy(y = b.point.y - 80))
            send(k, MotionEvent.ACTION_DOWN, 0, a)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
            send(k, MotionEvent.ACTION_MOVE, 0, upA, upB)
            val windows = listOf(3, 19).map { field(popups(k).getValue(it), "popupWindowActive") as PopupWindow }
            assertNotSame(windows[0], windows[1])
            windows.forEachIndexed { index, window ->
                assertTrue("$kind popup $index visible", window.isShowing)
                val anchor = field(window, "mAnchor") as java.lang.ref.WeakReference<*>
                assertSame("$kind popup $index anchor", k.keys[index], anchor.get())
            }
            val survivor = 1 - firstReleased
            val survivorText = (field(popups(k).getValue(listOf(3, 19)[survivor]), "popTextActive") as TextView).text.toString()
            send(k, MotionEvent.ACTION_POINTER_UP, firstReleased, upA, upB)
            assertFalse(windows[firstReleased].isShowing)
            assertTrue(windows[survivor].isShowing)
            assertEquals(survivorText, (field(popups(k).values.single(), "popTextActive") as TextView).text.toString())
            send(k, MotionEvent.ACTION_UP, 0, if (survivor == 0) upA else upB)
            assertTrue(popups(k).isEmpty())
            assertTrue(windows.none { it.isShowing })
            assertEquals(listOf(k.names[firstReleased] + "↑", k.names[survivor] + "↑"), k.committed)
        }
    }

    @Test fun cupertinoLongPressGuidesAreIndependentAndDoNotRestartWhenAnotherFingerLifts() {
        for (kind in listOf(Kind.TENKEY, Kind.GOJUON)) for (skin in listOf(
            KeyboardSkinId.CUPERTINO_LIGHT, KeyboardSkinId.CUPERTINO_DARK, KeyboardSkinId.CUPERTINO_CLASSIC)) {
            val k = keyboard(kind, skin = skin)
            val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
            send(k, MotionEvent.ACTION_DOWN, 0, a)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
            shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)
            val states = listOf(3, 19).map { popups(k).getValue(it) }
            fun visible(state: Any): Boolean = (field(state, "guide") as? SkinGuidePopup)?.isShowing
                ?: (field(state, "popupWindowActive") as PopupWindow).isShowing
            fun text(state: Any): String {
                val guide = field(state, "guide") as? SkinGuidePopup
                if (guide == null) return (field(state, "popTextActive") as TextView).text.toString()
                @Suppress("UNCHECKED_CAST")
                val cells = field(guide, "cells") as Map<PopupDirection, KeyWindowLayout>
                return (cells.getValue(PopupDirection.CENTER).getChildAt(0) as TextView).text.toString()
            }
            assertEquals(listOf("あ", "か"), states.map(::text))
            assertTrue("$kind $skin guides visible", states.all(::visible))
            assertNotSame(field(states[0], "popupWindowActive"), field(states[1], "popupWindowActive"))
            assertEquals(2, k.longPresses.size)
            send(k, MotionEvent.ACTION_POINTER_UP, 1, a, b)
            shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
            assertTrue(visible(states[0]))
            assertFalse(visible(states[1]))
            assertEquals("No repeated long-press callback", 2, k.longPresses.size)
            assertEquals("$kind $skin remaining long press retains label presentation",
                kind == Kind.TENKEY || skin == KeyboardSkinId.CUPERTINO_CLASSIC,
                field(k.view, "longPressPresentationShown"))
            send(k, MotionEvent.ACTION_CANCEL, 0, a)
            shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
            assertTrue(popups(k).isEmpty())
            assertTrue(states.none(::visible))
            assertEquals(false, field(k.view, "longPressPresentationShown"))
        }
    }

    @Test fun qwertyPreviewsRemainVisibleForBothPointersAndOnlyOwnerIsDismissed() {
        val k = keyboard(Kind.QWERTY)
        (k.view as QWERTYKeyboardView).setPopUpViewState(true)
        val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
        send(k, MotionEvent.ACTION_DOWN, 0, a)
        send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
        @Suppress("UNCHECKED_CAST")
        val previews = field(k.view, "keyPreviewPopups") as Map<Int, PopupWindow>
        val overlays = field(k.view, "keyPreviewOverlays") as Map<*, *>
        fun visiblePreviews(): Map<Int, View> {
            val views = previews.mapValues { (_, popup) ->
                assertTrue(popup.isShowing)
                popup.contentView
            }.toMutableMap()
            for ((pointer, overlay) in overlays) {
                val view = field(requireNotNull(overlay), "view") as View
                // An overlay's parent chain ends at the overlay container, not ViewRoot.
                assertTrue(view.isAttachedToWindow)
                assertEquals(View.VISIBLE, view.visibility)
                assertTrue(view.width > 0 && view.height > 0)
                assertNull(views.put(pointer as Int, view))
            }
            return views
        }

        val both = visiblePreviews()
        assertEquals(setOf(3, 19), both.keys)
        val first = both.getValue(3)
        val second = both.getValue(19)
        assertNotSame(first, second)
        send(k, MotionEvent.ACTION_POINTER_UP, 1, a, b)
        assertEquals(mapOf(3 to first), visiblePreviews())
        assertFalse(second.isAttachedToWindow)
        send(k, MotionEvent.ACTION_CANCEL, 0, a)
        assertTrue(visiblePreviews().isEmpty())
        assertFalse(first.isAttachedToWindow)
    }

    @Test fun customCupertinoGuidesRemainIndependentThroughEitherReleaseOrder() {
        for (skin in listOf(KeyboardSkinId.CUPERTINO_LIGHT, KeyboardSkinId.CUPERTINO_DARK,
            KeyboardSkinId.CUPERTINO_CLASSIC)) for (released in listOf(0, 1)) {
            val k = keyboard(Kind.CUSTOM, skin = skin)
            val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
            send(k, MotionEvent.ACTION_DOWN, 0, a, realDispatch = true)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b, realDispatch = true)
            val controllers = field(k.view, "standardFlickControllers") as List<*>
            val guides = controllers.take(2).map { field(it!!, "skinGuidePopup") as SkinGuidePopup }
            assertTrue("$skin both custom guides visible", guides.all { it.isShowing })
            assertNotSame(guides[0], guides[1])
            send(k, MotionEvent.ACTION_POINTER_UP, released, a, b, realDispatch = true)
            shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
            assertFalse(guides[released].isShowing)
            assertTrue(guides[1 - released].isShowing)
            send(k, MotionEvent.ACTION_CANCEL, 0, if (released == 0) b else a, realDispatch = true)
            assertTrue(guides.none { it.isShowing })
            assertEquals(listOf(k.names[released]), k.committed)
        }
    }

    @Test fun sumireLongPressPopupsStayWithTheirKeysWhenTheOtherFingerMovesOrLifts() {
        val layout = KeyboardDefaultLayouts.createFinalLayout(
            KeyboardInputMode.HIRAGANA, emptyMap(), "toggle", "default")
        for (released in listOf(0, 1)) {
            val k = keyboard(Kind.CUSTOM, customLayout = layout)
            val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
            send(k, MotionEvent.ACTION_DOWN, 0, a, realDispatch = true)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b, realDispatch = true)
            shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)
            val controllers = field(k.view, "crossFlickControllers") as List<*>
            val owners = k.keys.take(2).map { key -> controllers.single { field(it!!, "anchorView") === key }!! }
            val overlays = owners.map { field(it, "popupOverlay")!! }
            fun visible(overlay: Any) = (field(overlay, "visibleViews") as Set<*>).isNotEmpty()
            assertNotSame(overlays[0], overlays[1])
            assertTrue(overlays.all(::visible))
            val movedA = a.copy(point = a.point.copy(y = a.point.y - 80))
            val remainingViews = (field(overlays[1], "visibleViews") as Set<*>).toList()
            send(k, MotionEvent.ACTION_MOVE, 0, movedA, b, realDispatch = true)
            assertEquals(remainingViews, (field(overlays[1], "visibleViews") as Set<*>).toList())
            send(k, MotionEvent.ACTION_POINTER_UP, released, movedA, b, realDispatch = true)
            assertFalse(visible(overlays[released]))
            assertTrue(visible(overlays[1 - released]))
            send(k, MotionEvent.ACTION_CANCEL, 0, if (released == 0) b else movedA, realDispatch = true)
            assertTrue(overlays.none(::visible))
        }
    }

    @Test fun hidingOrDetachingDismissesBothLongPressPopupSets() {
        for (kind in listOf(Kind.TENKEY, Kind.GOJUON)) for (detach in listOf(false, true)) {
            val k = keyboard(kind, skin = KeyboardSkinId.CUPERTINO_CLASSIC)
            val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
            send(k, MotionEvent.ACTION_DOWN, 0, a)
            send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b)
            shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)
            val guides = popups(k).values.map { field(it, "guide") as SkinGuidePopup }
            assertTrue(guides.all { it.isShowing })
            if (detach) (k.view.parent as ViewGroup).removeView(k.view) else k.view.visibility = View.GONE
            shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)
            assertTrue(popups(k).isEmpty())
            assertTrue(guides.none { it.isShowing })
            assertEquals(false, field(k.view, "longPressPresentationShown"))
            assertTrue(k.keys.none { it.isPressed })
            assertTrue(k.committed.isEmpty())
            assertEquals(2, k.longPresses.size)
        }
    }

    @Test fun customSkinSwitchCancelsBothGuidesAndPendingInputs() {
        val k = keyboard(Kind.CUSTOM, skin = KeyboardSkinId.CUPERTINO_LIGHT)
        val a = pointer(3, k.keys[0]); val b = pointer(19, k.keys[1])
        send(k, MotionEvent.ACTION_DOWN, 0, a, realDispatch = true)
        send(k, MotionEvent.ACTION_POINTER_DOWN, 1, a, b, realDispatch = true)
        val controllers = field(k.view, "standardFlickControllers") as List<*>
        val guides = controllers.take(2).map { field(it!!, "skinGuidePopup") as SkinGuidePopup }
        assertTrue(guides.all { it.isShowing })
        val style = PopupViewStyle(100, 19f, skinId = KeyboardSkinId.CUPERTINO_DARK)
        (k.view as FlickKeyboardView).applyPopupViewStyleSet(FlickPopupViewStyleSet(style, style, style, style))
        shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS)
        assertTrue(guides.none { it.isShowing })
        assertTrue(k.keys.none { it.isPressed })
        send(k, MotionEvent.ACTION_POINTER_UP, 1, a, b, realDispatch = true)
        send(k, MotionEvent.ACTION_UP, 0, a, realDispatch = true)
        assertTrue(k.committed.isEmpty())
        assertTrue(k.longPresses.isEmpty())
    }

    @Test
    fun gojuonScrubberDoesNotAutoScrollWhenHeldInTheMiddleOfTheRow() {
        for (independent in listOf(false, true)) {
            val k = keyboard(Kind.GOJUON, enabled = independent)
            val host = k.view as GojuonKeyboardView
            val delete = host.findViewById<View>(com.kazumaproject.gojuon_keyboard.R.id.key_delete)
            var deleted = -1
            host.setDeleteScrubberListener(object : DeleteScrubberListener {
                override fun onDeleteScrubberStart() = DeleteScrubberStartInfo(20, unitStepPx = 50f)
                override fun onDeleteScrubberUpdate(deleteCount: Int) = Unit
                override fun onDeleteScrubberCommit(deleteCount: Int) { deleted = deleteCount }
                override fun onDeleteScrubberCancel() = Unit
            })
            val down = pointer(0, delete)
            val drag = down.copy(point = down.point.copy(x = down.point.x - 225f))
            send(k, MotionEvent.ACTION_DOWN, 0, down, realDispatch = true)
            assertTrue(host.enterDeleteScrubberMode())
            send(k, MotionEvent.ACTION_MOVE, 0, drag, realDispatch = true)
            shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
            send(k, MotionEvent.ACTION_UP, 0, drag, realDispatch = true)
            assertEquals("independent=$independent", 4, deleted)
        }
    }

    @Test
    fun deleteScrubberCommitsOnlyWhenItsOwnPointerIsReleasedNormally() {
        val layout = KeyboardDefaultLayouts.createFinalLayout(
            KeyboardInputMode.HIRAGANA, emptyMap(), "toggle", "default"
        )
        for (kind in Kind.entries) for (independent in listOf(false, true)) {
            val label = "$kind independent=$independent"
            val k = keyboard(kind, enabled = independent, customLayout = layout.takeIf { kind == Kind.CUSTOM })
            val results = mutableListOf<String>()
            var preview = 0
            val listener = object : DeleteScrubberListener {
                override fun onDeleteScrubberStart() = DeleteScrubberStartInfo(20, unitStepPx = 50f)
                override fun onDeleteScrubberUpdate(deleteCount: Int) { preview = deleteCount }
                override fun onDeleteScrubberCommit(deleteCount: Int) { results += "delete $deleteCount" }
                override fun onDeleteScrubberCancel() { results += "cancel" }
            }
            val enterScrubber: () -> Boolean
            val delete: View = when (val host = k.view) {
                is TenKey -> {
                    host.setDeleteScrubberListener(listener)
                    enterScrubber = host::enterDeleteScrubberMode
                    host.findViewById(com.kazumaproject.tenkey.R.id.key_delete)
                }
                is GojuonKeyboardView -> {
                    host.setDeleteScrubberListener(listener)
                    enterScrubber = host::enterDeleteScrubberMode
                    host.findViewById(com.kazumaproject.gojuon_keyboard.R.id.key_delete)
                }
                is QWERTYKeyboardView -> {
                    host.setDeleteScrubberListener(listener)
                    enterScrubber = host::enterDeleteScrubberMode
                    host.findViewById(com.kazumaproject.qwerty_keyboard.R.id.key_delete)
                }
                is FlickKeyboardView -> {
                    host.setDeleteScrubberListener(listener)
                    enterScrubber = host::enterDeleteScrubberMode
                    host.getChildAt(layout.items.indexOfFirst { it is KeyItem && it.keyData.action == KeyAction.Delete })
                }
                else -> error(label)
            }
            val down = pointer(3, delete)
            val drag = down.copy(point = down.point.copy(x = down.point.x - 225f))
            val other = pointer(9, k.keys[0])
            fun startDrag() {
                results.clear()
                preview = 0
                send(k, MotionEvent.ACTION_DOWN, 0, down, realDispatch = true)
                assertTrue(label, enterScrubber())
                send(k, MotionEvent.ACTION_MOVE, 0, drag, realDispatch = true)
                assertEquals(label, 4, preview)
                send(k, MotionEvent.ACTION_POINTER_DOWN, 1, drag, other, realDispatch = true)
            }

            startDrag()
            send(k, MotionEvent.ACTION_POINTER_UP, 0, drag, other, realDispatch = true, flags = MotionEvent.FLAG_CANCELED)
            send(k, MotionEvent.ACTION_UP, 0, other, realDispatch = true)
            assertEquals(label, listOf("cancel"), results)

            startDrag()
            send(k, MotionEvent.ACTION_POINTER_UP, 1, drag, other, realDispatch = true, flags = MotionEvent.FLAG_CANCELED)
            assertTrue(label, results.isEmpty())
            send(k, MotionEvent.ACTION_UP, 0, drag, realDispatch = true)
            assertEquals(label, listOf("delete 4"), results)

            startDrag()
            send(k, MotionEvent.ACTION_CANCEL, 0, drag, other, realDispatch = true)
            assertEquals(label, listOf("cancel"), results)

            startDrag()
            send(k, MotionEvent.ACTION_POINTER_UP, 0, drag, other, realDispatch = true)
            send(k, MotionEvent.ACTION_UP, 0, other, realDispatch = true)
            assertEquals(label, listOf("delete 4"), results)
            assertTrue(label, k.committed.isEmpty())
        }
    }

    private fun keyboard(kind: Kind, enabled: Boolean = true, applySetting: Boolean = true, customLayout: KeyboardLayout? = null, skin: KeyboardSkinId = KeyboardSkinId.DEFAULT, gojuonVowels: Boolean = false): Keyboard {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val context = ContextThemeWrapper(activity,
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
        val committed = mutableListOf<String>()
        val longPresses = mutableListOf<String>()
        val listener = object : FlickListener {
            override fun onFlick(gestureType: GestureType, key: Key, char: Char?) {
                if (gestureType != GestureType.Down && gestureType != GestureType.Null) {
                    committed += key.toString() + if (gestureType == GestureType.FlickTop) "↑" else ""
                }
            }
        }
        val longListener = object : LongPressListener {
            override fun onLongPress(key: Key) { longPresses += key.toString() }
        }
        lateinit var view: View
        lateinit var enable: (Boolean) -> Unit
        lateinit var dispatch: (MotionEvent) -> Unit
        val ids: List<Int>
        val names: List<String>
        when (kind) {
            Kind.TENKEY -> {
                val keyboard = TenKey(context, Robolectric.buildAttributeSet().build())
                keyboard.applyKeyboardTheme(
                    themeMode = "default", currentNightMode = 16, isDynamicColorEnabled = false,
                    customBgColor = -1, customKeyColor = -1, customSpecialKeyColor = -1,
                    customKeyTextColor = -16777216, customSpecialKeyTextColor = -16777216,
                    liquidGlassEnable = false, customBorderEnable = false, customBorderColor = 0,
                    liquidGlassKeyAlphaEnable = 255, borderWidth = 1, skinId = skin
                )
                keyboard.setOnFlickListener(listener)
                keyboard.setOnLongPressListener(longListener)
                keyboard.setLongPressTimeout(1000)
                view = keyboard; enable = keyboard::setIndependentMultiTouchEnabled
                dispatch = { keyboard.onTouch(keyboard, it) }
                ids = listOf(com.kazumaproject.tenkey.R.id.key_1, com.kazumaproject.tenkey.R.id.key_2, com.kazumaproject.tenkey.R.id.key_3)
                names = listOf("KeyA", "KeyKA", "KeySA")
            }
            Kind.GOJUON -> {
                val keyboard = GojuonKeyboardView(context)
                keyboard.applyKeyboardTheme(
                    themeMode = "default", currentNightMode = 16, isDynamicColorEnabled = false,
                    customBgColor = -1, customKeyColor = -1, customSpecialKeyColor = -1,
                    customKeyTextColor = -16777216, customSpecialKeyTextColor = -16777216,
                    liquidGlassEnable = false, customBorderEnable = false, customBorderColor = 0,
                    liquidGlassKeyAlphaEnable = 255, borderWidth = 1, skinId = skin
                )
                keyboard.setOnFlickListener(listener)
                keyboard.setOnLongPressListener(longListener)
                keyboard.setLongPressTimeout(1000)
                view = keyboard; enable = keyboard::setIndependentMultiTouchEnabled
                dispatch = { keyboard.onTouch(keyboard, it) }
                ids = if (gojuonVowels) listOf(com.kazumaproject.gojuon_keyboard.R.id.key_51,
                    com.kazumaproject.gojuon_keyboard.R.id.key_52, com.kazumaproject.gojuon_keyboard.R.id.key_53)
                    else listOf(com.kazumaproject.gojuon_keyboard.R.id.key_51, com.kazumaproject.gojuon_keyboard.R.id.key_46, com.kazumaproject.gojuon_keyboard.R.id.key_41)
                names = if (gojuonVowels) listOf("KeyA", "KeyI", "KeyU") else listOf("KeyA", "KeyKA", "KeySA")
            }
            Kind.QWERTY -> {
                val keyboard = QWERTYKeyboardView(context)
                keyboard.setPopUpViewState(false)
                keyboard.setFlickUpDetectionEnabled(true)
                keyboard.setLongPressTimeout(1000)
                keyboard.setOnQWERTYKeyListener(object : QWERTYKeyListener {
                    override fun onPressedQWERTYKey(qwertyKey: QWERTYKey) = Unit
                    override fun onReleasedQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) {
                        committed += qwertyKey.toString().removePrefix("QWERTY")
                    }
                    override fun onLongPressQWERTYKey(qwertyKey: QWERTYKey) { longPresses += qwertyKey.toString() }
                    override fun onFlickUPQWERTYKey(qwertyKey: QWERTYKey, tap: Char?, variations: List<Char>?) {
                        committed += qwertyKey.toString().removePrefix("QWERTY") + "↑"
                    }
                    override fun onFlickDownQWERTYKey(qwertyKey: QWERTYKey, character: Char) = Unit
                })
                view = keyboard; enable = keyboard::setIndependentMultiTouchEnabled
                dispatch = keyboard::onTouchEvent.let { method -> { event -> method(event); Unit } }
                ids = listOf(com.kazumaproject.qwerty_keyboard.R.id.key_a, com.kazumaproject.qwerty_keyboard.R.id.key_b, com.kazumaproject.qwerty_keyboard.R.id.key_c)
                names = listOf("KeyA", "KeyB", "KeyC")
            }
            Kind.CUSTOM -> {
                val keyboard = FlickKeyboardView(context)
                val style = PopupViewStyle(100, 19f, skinId = skin)
                keyboard.applyPopupViewStyleSet(FlickPopupViewStyleSet(style, style, style, style))
                val keys = listOf("a", "b", "c").mapIndexed { index, text ->
                    KeyData(label = text, row = 0, column = index, isFlickable = true,
                        action = KeyAction.Text(text), keyId = text, keyType = KeyType.STANDARD_FLICK)
                }
                keyboard.setKeyboard(customLayout ?: KeyboardLayout(keys, keys.associate { key -> key.label to listOf(mapOf(
                    FlickDirection.TAP to FlickAction.Input(key.label),
                    FlickDirection.UP to FlickAction.Input(key.label + "↑"))) }, 3, 1))
                keyboard.setLongPressTimeout(1000)
                keyboard.setOnKeyboardActionListener(object : FlickKeyboardView.OnKeyboardActionListener {
                    override fun onPress(action: KeyAction) = Unit
                    override fun onAction(action: KeyAction, isFlick: Boolean) { if (action is KeyAction.Text) committed += action.text }
                    override fun onActionLongPress(action: KeyAction) { longPresses += action.toString() }
                    override fun onActionUpAfterLongPress(action: KeyAction) = Unit
                    override fun onFlickDirectionChanged(direction: FlickDirection) = Unit
                    override fun onFlickActionLongPress(action: KeyAction) { longPresses += action.toString() }
                    override fun onFlickActionUpAfterLongPress(action: KeyAction, isFlick: Boolean) = Unit
                })
                view = keyboard; enable = keyboard::setIndependentMultiTouchEnabled
                dispatch = { keyboard.onTouchEvent(it) }
                ids = emptyList(); names = if (customLayout == null) listOf("a", "b", "c") else listOf("あ", "か", "た")
            }
        }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1080, 500)
        val keys = if (view is FlickKeyboardView) {
            if (customLayout == null) (0..2).map { view.getChildAt(it) }
            else names.map { label -> view.getChildAt(customLayout.items.indexOfFirst { it is KeyItem && it.keyData.label == label }) }
        } else ids.map { view.findViewById<View>(it) }
        assertTrue("$kind keys measured", keys.all { it.width > 0 && it.height > 0 })
        if (applySetting) enable(enabled)
        return Keyboard(view, keys, names, committed, longPresses, enable, dispatch)
    }

    private fun pointer(id: Int, key: View): Pointer {
        val location = IntArray(2).also(key::getLocationOnScreen)
        return Pointer(id, Point(location[0] + key.width / 2f, location[1] + key.height / 2f))
    }

    private fun send(k: Keyboard, action: Int, index: Int, vararg pointers: Pointer, realDispatch: Boolean = false, flags: Int = 0) {
        val props = Array(pointers.size) { i -> MotionEvent.PointerProperties().apply { id = pointers[i].id; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(pointers.size) { i -> MotionEvent.PointerCoords().apply { x = pointers[i].point.x; y = pointers[i].point.y; pressure = 1f; size = 1f } }
        val event = MotionEvent.obtain(100L, 120L, action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            pointers.size, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, flags)
        val location = IntArray(2).also(k.view::getLocationOnScreen)
        event.offsetLocation(-location[0].toFloat(), -location[1].toFloat())
        try { if (realDispatch) k.view.dispatchTouchEvent(event) else k.dispatch(event) } finally { event.recycle() }
    }
}
