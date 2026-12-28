package com.kazumaproject.adaptive_keyboard

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.kazumaproject.adaptive_keyboard.geometry.AdaptiveHitTest
import com.kazumaproject.adaptive_keyboard.geometry.AdaptivePresets
import com.kazumaproject.adaptive_keyboard.geometry.CapsuleVoronoiField
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfileCodec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveSettings
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVisualStyle
import com.kazumaproject.adaptive_keyboard.render.AdaptiveKeyAppearance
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

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun disablingSwapSavesOnlyTheDraggedAnchorAtTheReleasePosition() {
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        editor.keyAppearance = AdaptiveKeyAppearance(useThreeStateKeyboard = false)
        editor.swapOnDropEnabled = false

        fun checkDrop(profile: AdaptiveProfile, fromId: String, targetId: String, anchorId: String = fromId) {
            editor.bind(profile, AdaptiveSettings.defaultFor(profile.layoutKind))
            val from = editor.keyAppearance.previewKeys(profile).single { it.id == fromId }
            val target = requireNotNull(profile.keyById(targetId))
            val offsetX = from.x - requireNotNull(profile.keyById(anchorId)).x
            // Release just inside the swap radius, after passing over the target's center.
            val dy = if (profile.layoutKind == AdaptiveLayoutKind.TENKEY) 24f else 16f
            val drop = target.copy(x = target.x - 6f / width, y = target.y + dy / height)
            var saved = ""
            editor.onProfileChanged = { saved = AdaptiveProfileCodec.encodeProfile(it) }
            editor.touch(MotionEvent.ACTION_DOWN, from)
            editor.touch(MotionEvent.ACTION_MOVE, target)
            editor.touch(MotionEvent.ACTION_UP, drop)

            val restored = requireNotNull(AdaptiveProfileCodec.decodeProfile(saved))
            val moved = requireNotNull(restored.keyById(anchorId))
            assertEquals(fromId, drop.x - offsetX, moved.x, 0.0001f)
            assertEquals(fromId, drop.y, moved.y, 0.0001f)
            assertEquals(fromId, moved.x, moved.baseX, 0.0001f)
            assertEquals(fromId, moved.y, moved.baseY, 0.0001f)
            assertEquals(
                fromId,
                profile.keys.filterNot { it.id == anchorId },
                restored.keys.filterNot { it.id == anchorId },
            )
        }

        checkDrop(original, "a", "k")
        val tenKey = AdaptivePresets.builtInProfiles(AdaptiveLayoutKind.TENKEY)
            .single { it.id == "builtin_tenkey_standard" }
        checkDrop(tenKey, AdaptivePresets.KEY_ID_NUMBER, "ma", AdaptivePresets.KEY_ID_SYM)
        checkDrop(tenKey, AdaptivePresets.KEY_ID_SYM, "ma")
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
        editor.touch(MotionEvent.ACTION_DOWN, f)
        editor.touch(MotionEvent.ACTION_MOVE, g)
        val preview = requireNotNull(editor.currentProfile().keyById("f"))
        editor.touch(MotionEvent.ACTION_UP, g)

        val saved = editor.currentProfile()
        val moved = requireNotNull(saved.keyById("f"))
        assertEquals(g, saved.keyById("g"))
        assertEquals(preview.x, moved.x, 0.0001f)
        assertEquals(preview.y, moved.y, 0.0001f)
        assertTrue(moved.x > f.x)
        assertTrue(hypot((g.x - moved.x) * width, (g.y - moved.y) * height) > settings.gutterDp)
        for (key in listOf(moved, g)) {
            editor.touch(MotionEvent.ACTION_DOWN, key)
            assertEquals(key.id, editor.selectedKeyId)
            editor.touch(MotionEvent.ACTION_UP, key)
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun draggingAcrossAnotherKeyMovesAroundItWithoutJumpingToTheFarSide() {
        val profile = original.copy(keys = AdaptivePresets.createQwertyBase())
        val editor = AdaptiveLayoutEditorView(RuntimeEnvironment.getApplication())
        editor.layout(0, 0, width, height)
        editor.bind(profile, settings)
        editor.swapOnDropEnabled = false
        val f = requireNotNull(profile.keyById("f"))
        val g = requireNotNull(profile.keyById("g"))
        editor.touch(MotionEvent.ACTION_DOWN, f)
        var previous = f
        for (offset in -52..30 step 2) {
            // Crossing the center line by a pixel must not switch sides mid-drag.
            val jitter = if (offset < 0) -1f else 1f
            val finger = g.copy(x = g.x + offset.toFloat() / width, y = g.y + jitter / height)
            editor.touch(MotionEvent.ACTION_MOVE, finger)
            val moved = requireNotNull(editor.currentProfile().keyById("f"))
            val step = hypot((moved.x - previous.x) * width, (moved.y - previous.y) * height)
            assertTrue("jump at $offset: $step", step < 10f)
            assertTrue(hypot((g.x - moved.x) * width, (g.y - moved.y) * height) > settings.gutterDp)
            assertEquals(g, editor.currentProfile().keyById("g"))
            previous = moved
        }
        assertTrue(previous.x > g.x)
        editor.touch(MotionEvent.ACTION_CANCEL, previous)
        assertEquals(profile.keys, editor.currentProfile().keys)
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
