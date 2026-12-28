package com.kazumaproject.adaptive_keyboard

import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfileCodec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyAppearance
import com.kazumaproject.adaptive_keyboard.render.AdaptiveSkinBridge
import com.kazumaproject.adaptive_keyboard.view.AdaptiveLayoutEditorView
import com.kazumaproject.adaptive_keyboard.view.AdaptiveQwertyView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.hypot

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdaptiveLayoutEditorTest {
    private val kind = AdaptiveLayoutKind.QWERTY
    private val settings = AdaptiveSettings.defaultFor(kind)
    private val original = AdaptivePresets.builtInProfiles(kind).first()
    private val width = 600
    private val height = 320

    private fun View.touch(action: Int, key: AdaptiveKeySpec) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, key.x * width, key.y * height, 0)
        try {
            dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun dragAndReload(destination: AdaptiveKeySpec): AdaptiveProfile {
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        editor.bind(original, settings)
        var saved = ""
        editor.onProfileChanged = { saved = AdaptiveProfileCodec.encodeProfiles(listOf(it)) }
        editor.touch(MotionEvent.ACTION_DOWN, original.keyById("a")!!)
        editor.touch(MotionEvent.ACTION_MOVE, destination)
        editor.touch(MotionEvent.ACTION_UP, destination)
        return AdaptiveProfileCodec.decodeProfiles(saved).single()
    }

    @Test
    fun bothHalvesOfTheTwoStateSideKeyMoveTheSameAnchor() {
        val tenKey = AdaptiveLayoutKind.TENKEY
        val profile = AdaptivePresets.builtInProfiles(tenKey).first().copy(keys = AdaptivePresets.createTenkeyBase())
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        editor.keyAppearance = AdaptiveKeyAppearance(useThreeStateKeyboard = false)
        val symbol = requireNotNull(profile.keyById(AdaptivePresets.KEY_ID_SYM))
        val buttons = editor.keyAppearance.previewKeys(profile)
        for (id in listOf(AdaptivePresets.KEY_ID_NUMBER, AdaptivePresets.KEY_ID_SYM)) {
            editor.bind(profile, AdaptiveSettings.defaultFor(tenKey))
            val key = buttons.single { it.id == id }
            val destination = key.copy(x = key.x + 0.04f)
            editor.touch(MotionEvent.ACTION_DOWN, key)
            assertEquals(symbol.id, editor.selectedKeyId)
            editor.touch(MotionEvent.ACTION_MOVE, destination)
            editor.touch(MotionEvent.ACTION_UP, destination)
            val edited = editor.currentProfile()
            assertEquals(profile.keys.map { it.id }, edited.keys.map { it.id })
            assertEquals(symbol.x + 0.04f, requireNotNull(edited.keyById(symbol.id)).x, 0.0001f)
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun droppingEitherHalfOfTheTwoStateKeyOnMaOrViceVersaSwapsTheSharedAnchor() {
        val tenKey = AdaptiveLayoutKind.TENKEY
        val profile = AdaptivePresets.builtInProfiles(tenKey).single { it.id == "builtin_tenkey_standard" }
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        editor.keyAppearance = AdaptiveKeyAppearance(useThreeStateKeyboard = false)
        val keys = editor.keyAppearance.previewKeys(profile).associateBy { it.id }
        val ma = keys.getValue("ma")
        val anchor = requireNotNull(profile.keyById(AdaptivePresets.KEY_ID_SYM))
        for (half in listOf(keys.getValue(AdaptivePresets.KEY_ID_NUMBER), keys.getValue(AdaptivePresets.KEY_ID_SYM))) {
            for ((from, to) in listOf(half to ma, ma to half)) {
                editor.bind(profile, AdaptiveSettings.defaultFor(tenKey))
                var saved = ""
                editor.onProfileChanged = { saved = AdaptiveProfileCodec.encodeProfile(it) }
                editor.touch(MotionEvent.ACTION_DOWN, from)
                editor.touch(MotionEvent.ACTION_MOVE, to)
                editor.touch(MotionEvent.ACTION_UP, to)
                val swapped = requireNotNull(AdaptiveProfileCodec.decodeProfile(saved))
                val message = "${from.id} to ${to.id}"
                assertEquals(message, ma.x, requireNotNull(swapped.keyById(anchor.id)).x, 0.0001f)
                assertEquals(message, anchor.x, requireNotNull(swapped.keyById(ma.id)).x, 0.0001f)
                val displayed = editor.keyAppearance.previewKeys(swapped)
                for (key in displayed) {
                    val hit = AdaptiveHitTest.resolve(key.x * width, key.y * height, displayed, width, height, tenKey)
                    assertEquals(message, key.id, hit?.key?.id)
                }
            }
        }
    }

    private fun AdaptiveLayoutEditorView.assertCentersHit(profile: AdaptiveProfile) {
        val keys = keyAppearance.previewKeys(profile)
        val prepared = CapsuleVoronoiField.prepare(keys, width, height, profile.layoutKind)
        for (key in prepared) {
            val hit = AdaptiveHitTest.resolvePrepared(key.cx, key.cy, prepared, width, profile.layoutKind)
            assertEquals("Center of ${key.spec.id}", key.spec.id, hit?.key?.id)
        }
    }

    private fun assertNotSwapped(origin: AdaptiveKeySpec, neighbor: AdaptiveKeySpec) {
        val distance = hypot((neighbor.x - origin.x) * width, (neighbor.y - origin.y) * height)
        assertTrue("${neighbor.id} swapped with ${origin.id}", distance > 1f)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun disablingSwapSavesTheDraggedAnchorAtTheReleasePosition() {
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        editor.keyAppearance = AdaptiveKeyAppearance(useThreeStateKeyboard = false)
        editor.swapOnDropEnabled = false

        fun checkDrop(profile: AdaptiveProfile, fromId: String, targetId: String, anchorId: String = fromId) {
            editor.bind(profile, AdaptiveSettings.defaultFor(profile.layoutKind))
            val from = editor.keyAppearance.previewKeys(profile).single { it.id == fromId }
            val target = requireNotNull(profile.keyById(targetId))
            val anchor = requireNotNull(profile.keyById(anchorId))
            val offsetX = from.x - anchor.x
            // Release just inside the swap radius, after passing over the target's center.
            val dy = if (profile.layoutKind == AdaptiveLayoutKind.TENKEY) 24f else 16f
            val drop = target.copy(x = target.x - 6f / width, y = target.y + dy / height)
            var saved = ""
            editor.onProfileChanged = { saved = AdaptiveProfileCodec.encodeProfile(it) }
            editor.draw(Canvas())
            editor.touch(MotionEvent.ACTION_DOWN, from)
            editor.touch(MotionEvent.ACTION_MOVE, target)
            editor.touch(MotionEvent.ACTION_UP, drop)

            val restored = requireNotNull(AdaptiveProfileCodec.decodeProfile(saved))
            val moved = requireNotNull(restored.keyById(anchorId))
            assertEquals(fromId, drop.x - offsetX, moved.x, 0.0001f)
            assertEquals(fromId, drop.y, moved.y, 0.0001f)
            assertEquals(fromId, moved.x, moved.baseX, 0.0001f)
            assertEquals(fromId, moved.y, moved.baseY, 0.0001f)
            assertNotSwapped(anchor, requireNotNull(restored.keyById(targetId)))
            editor.assertCentersHit(restored)
        }

        checkDrop(original, "a", "k")
        val tenKey = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY)
            .single { it.id == "builtin_tenkey_standard" }
        checkDrop(tenKey, AdaptivePresets.KEY_ID_NUMBER, "ma", AdaptivePresets.KEY_ID_SYM)
        checkDrop(tenKey, AdaptivePresets.KEY_ID_SYM, "ma")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun freeDropUsesTheDraggingFingerWhenAnotherFingerIsStillDown() {
        val profile = original.copy(keys = AdaptivePresets.createQwertyBase())
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        editor.bind(profile, settings)
        editor.swapOnDropEnabled = false
        editor.draw(Canvas())
        val saves = mutableListOf<AdaptiveProfile>()
        editor.onProfileChanged = { saves += it }
        val f = requireNotNull(profile.keyById("f"))
        val g = requireNotNull(profile.keyById("g"))
        val k = requireNotNull(profile.keyById("k"))
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, vararg pointers: Pair<Int, AdaptiveKeySpec>, flags: Int = 0) {
            val properties = pointers.map { (pointerId, _) ->
                MotionEvent.PointerProperties().apply { id = pointerId }
            }.toTypedArray()
            val coords = pointers.map { (_, key) ->
                MotionEvent.PointerCoords().apply {
                    x = key.x * width
                    y = key.y * height
                }
            }.toTypedArray()
            val event = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, pointers.size, properties, coords,
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, flags,
            )
            try {
                editor.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }

        send(MotionEvent.ACTION_DOWN, 0 to f)
        send(MotionEvent.ACTION_MOVE, 0 to g)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0 to g, 1 to k)
        send(MotionEvent.ACTION_POINTER_UP, 0 to g, 1 to k)
        assertEquals(1, saves.size)
        send(MotionEvent.ACTION_UP, 1 to k)

        val moved = requireNotNull(saves.single().keyById("f"))
        assertEquals(g.x, moved.x, 0.0001f)
        assertEquals(g.y, moved.y, 0.0001f)
        editor.assertCentersHit(saves.single())

        // A palm rejection on the dragging finger must revert the entire preview.
        editor.bind(profile, settings)
        editor.draw(Canvas())
        send(MotionEvent.ACTION_DOWN, 0 to f)
        send(MotionEvent.ACTION_MOVE, 0 to g)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0 to g, 1 to k)
        send(MotionEvent.ACTION_POINTER_UP, 0 to g, 1 to k, flags = MotionEvent.FLAG_CANCELED)
        send(MotionEvent.ACTION_UP, 1 to k)
        assertEquals(1, saves.size)
        assertEquals(profile.keys, editor.currentProfile().keys)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun droppingOnTheSameCenterWithoutSwappingKeepsBothKeysSelectable() {
        val profile = original.copy(keys = AdaptivePresets.createQwertyBase())
        val f = requireNotNull(profile.keyById("f"))
        val g = requireNotNull(profile.keyById("g"))
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        editor.bind(profile, settings)
        editor.swapOnDropEnabled = false
        editor.draw(Canvas())
        editor.touch(MotionEvent.ACTION_DOWN, f)
        editor.touch(MotionEvent.ACTION_MOVE, g)
        val preview = requireNotNull(editor.currentProfile().keyById("f"))
        editor.touch(MotionEvent.ACTION_UP, g)

        val saved = editor.currentProfile()
        val moved = requireNotNull(saved.keyById("f"))
        val neighbor = requireNotNull(saved.keyById("g"))
        assertEquals(g.x, moved.x, 0.0001f)
        assertEquals(g.y, moved.y, 0.0001f)
        assertEquals(preview.x, moved.x, 0.0001f)
        assertEquals(preview.y, moved.y, 0.0001f)
        assertNotSwapped(f, neighbor)
        editor.assertCentersHit(saved)
        for (key in listOf(moved, neighbor)) {
            editor.draw(Canvas())
            editor.touch(MotionEvent.ACTION_DOWN, key)
            assertEquals(key.id, editor.selectedKeyId)
            editor.touch(MotionEvent.ACTION_UP, key)
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun draggingAcrossAnotherKeyTracksTheFingerAndCancelRestoresAllKeys() {
        val profile = original.copy(keys = AdaptivePresets.createQwertyBase())
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        editor.bind(profile, settings)
        editor.swapOnDropEnabled = false
        val f = requireNotNull(profile.keyById("f"))
        val g = requireNotNull(profile.keyById("g"))
        editor.onProfileChanged = { error("A cancelled drag must not save the profile") }
        editor.draw(Canvas())
        editor.touch(MotionEvent.ACTION_DOWN, f)
        var previous = f
        for (offset in -52..30 step 2) {
            // Small jitter across the center line must not cause a jump.
            val jitter = if (offset < 0) -1f else 1f
            val finger = g.copy(x = g.x + offset.toFloat() / width, y = g.y + jitter / height)
            editor.touch(MotionEvent.ACTION_MOVE, finger)
            val moved = requireNotNull(editor.currentProfile().keyById("f"))
            val step = hypot((moved.x - previous.x) * width, (moved.y - previous.y) * height)
            assertTrue("jump at $offset: $step", step < 10f)
            assertEquals(finger.x, moved.x, 0.0001f)
            assertEquals(finger.y, moved.y, 0.0001f)
            assertNotSwapped(f, requireNotNull(editor.currentProfile().keyById("g")))
            editor.assertCentersHit(editor.currentProfile())
            previous = moved
        }
        assertTrue(previous.x > g.x)
        editor.touch(MotionEvent.ACTION_CANCEL, previous)
        assertEquals(profile.keys, editor.currentProfile().keys)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun draggedKeyKeepsItsRenderedSizeDuringMovementAndAfterFreeDropReload() {
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        val palette = AdaptiveSkinBridge.resolve(editor.context).fieldPalette
        val owners = ByteArray(width * height)
        val pixels = IntArray(owners.size)

        fun renderedBounds(profile: AdaptiveProfile, id: String): Rect {
            val layout = profile.layoutKind
            val style = AdaptiveSettings.defaultFor(layout)
            val keys = editor.keyAppearance.previewKeys(profile)
            val index = keys.indexOfFirst { it.id == id }
            require(index >= 0)
            CapsuleVoronoiField.renderToPixels(
                prepared = CapsuleVoronoiField.prepare(keys, width, height, layout),
                width = width,
                height = height,
                layoutKind = layout,
                palette = palette,
                gutterPx = style.gutterDp,
                cornerRadiusPx = style.cornerRadiusDp,
                padPx = 3f,
                pixels = pixels,
                ownerOut = owners,
            )
            val box = Rect()
            for (i in owners.indices) {
                if (owners[i].toInt() != index) continue
                val x = i % width
                val y = i / width
                box.union(x, y, x + 1, y + 1)
            }
            assertTrue("Missing key $id", !box.isEmpty)
            return box
        }

        fun checkDrag(profile: AdaptiveProfile, id: String, vararg stops: AdaptiveKeySpec) {
            val from = requireNotNull(profile.keyById(id))
            val initial = renderedBounds(profile, id)
            fun assertSizeAt(stage: String, current: AdaptiveProfile, stop: AdaptiveKeySpec) {
                val actual = renderedBounds(current, id)
                val message = "$id $stage swap=${editor.swapOnDropEnabled}"
                val moved = requireNotNull(current.keyById(id))
                assertEquals("$message x", stop.x, moved.x, 0.0001f)
                assertEquals("$message y", stop.y, moved.y, 0.0001f)
                assertEquals("$message width", initial.width().toDouble(), actual.width().toDouble(), 3.0)
                assertEquals("$message height", initial.height().toDouble(), actual.height().toDouble(), 3.0)
            }
            for (swap in listOf(true, false)) {
                editor.swapOnDropEnabled = swap
                editor.bind(profile, AdaptiveSettings.defaultFor(profile.layoutKind))
                var saved = ""
                editor.onProfileChanged = { saved = AdaptiveProfileCodec.encodeProfile(it) }
                editor.draw(Canvas())
                editor.touch(MotionEvent.ACTION_DOWN, from)
                for ((step, stop) in stops.withIndex()) {
                    editor.touch(MotionEvent.ACTION_MOVE, stop)
                    assertSizeAt("move $step", editor.currentProfile(), stop)
                }
                editor.touch(MotionEvent.ACTION_UP, stops.last())
                if (!swap) {
                    val restored = requireNotNull(AdaptiveProfileCodec.decodeProfile(saved))
                    assertSizeAt("reloaded", restored, stops.last())
                    editor.assertCentersHit(restored)
                }
            }
        }

        val qwerty = AdaptivePresets.builtInProfiles(kind).single { it.gripTag == AdaptiveGripTag.STANDARD }
        val g = requireNotNull(qwerty.keyById("g"))
        val h = requireNotNull(qwerty.keyById("h"))
        checkDrag(qwerty, "f", g, g.copy(x = (g.x + h.x) / 2f))
        val tenKey = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY)
            .single { it.gripTag == AdaptiveGripTag.STANDARD }
        val na = requireNotNull(tenKey.keyById("na"))
        checkDrag(tenKey, "ta", na, na.copy(x = na.x + 10f / width))
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun edgeAndRepeatedDropsLeaveEveryCenterSelectable() {
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        editor.swapOnDropEnabled = false
        fun checkDrops(layout: AdaptiveLayoutKind, vararg moves: Pair<String, String>) {
            val grid = AdaptivePresets.builtInProfiles(layout).single { it.gripTag == AdaptiveGripTag.STANDARD }
            editor.bind(grid, AdaptiveSettings.defaultFor(layout))
            for ((from, to) in moves) {
                editor.draw(Canvas())
                val source = requireNotNull(editor.currentProfile().keyById(from))
                val target = requireNotNull(editor.currentProfile().keyById(to))
                editor.touch(MotionEvent.ACTION_DOWN, source)
                assertEquals(from, editor.selectedKeyId)
                for (step in 1..10) {
                    editor.touch(MotionEvent.ACTION_MOVE, source.copy(
                        x = source.x + (target.x - source.x) * step / 10f,
                        y = source.y + (target.y - source.y) * step / 10f,
                    ))
                }
                editor.touch(MotionEvent.ACTION_UP, target)
                editor.assertCentersHit(editor.currentProfile())
            }
        }
        checkDrops(kind, "q" to "w")
        checkDrops(kind, "space" to "p")
        checkDrops(kind, "a" to "space", "space" to "z")
        checkDrops(AdaptiveLayoutKind.TENKEY, "na" to "ha", "ya" to "ha")
    }

    @Test
    fun swappedLabelsMatchTouchTargetsAfterReload() {
        val k = original.keyById("k")!!
        val swapped = dragAndReload(k)
        assertEquals(k.x, swapped.keyById("a")!!.x, 0.0001f)
        for (style in AdaptiveVisualStyle.entries) {
            val strength = settings.copy(visualStyle = style).effectiveVisualMorphStrength()
            val displayed = CapsuleVoronoiField.prepare(swapped.keys, width, height, kind, strength)
            for (key in displayed.filter { it.spec.id == "a" || it.spec.id == "k" }) {
                val hit = AdaptiveHitTest.resolve(key.cx, key.cy, swapped.keys, width, height, kind)
                assertEquals("Label at ${key.cx}, ${key.cy} in $style", key.spec.id, hit?.key?.id)
            }
        }
    }

    @Test
    fun firstKeystrokePreservesTheSavedPositionAfterSwapOrDrag() {
        val k = original.keyById("k")!!
        for (destination in listOf(k, k.copy(y = k.y + 0.12f))) {
            val moved = dragAndReload(destination)
            val a = moved.keyById("a")!!
            val keyboard = AdaptiveQwertyView(RuntimeEnvironment.getApplication())
            keyboard.layout(0, 0, width, height)
            keyboard.applyState(moved, settings)
            keyboard.romajiMode = false
            keyboard.touch(MotionEvent.ACTION_DOWN, a)
            keyboard.touch(MotionEvent.ACTION_UP, a)
            val after = keyboard.currentProfileForTesting().keyById("a")!!
            assertEquals(a.x, after.x, 0.0001f)
            assertEquals(a.y, after.y, 0.0001f)
        }
    }
}
