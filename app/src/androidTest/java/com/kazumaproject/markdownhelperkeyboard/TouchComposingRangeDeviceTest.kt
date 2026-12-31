package com.kazumaproject.markdownhelperkeyboard

import android.graphics.PointF
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.style.BackgroundColorSpan
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inspector.WindowInspector
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class TouchComposingRangeDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test
    fun tappingPreeditChangesThePrefixAndKeepsTheTailEditable() = withRomajiKeyboard { host ->
        host.onActivity {
            it.editText.setText("前後")
            it.restartEditorInput(clearText = false)
            it.editText.setSelection(1)
        }
        startRomajiInput(host)
        type("iue")
        awaitEditor(host, "前あいうえ後", 1, 5, 5, 1 until 5)

        tapEditorCaret(host, 3)
        awaitEditor(host, "前あいうえ後", 1, 5, 3, 1 until 3)

        tapKey("key_o")
        awaitEditor(host, "前あいおうえ後", 1, 6, 4, 1 until 4)

        tapEditorCaret(host, 6)
        awaitEditor(host, "前あいおうえ後", 1, 6, 6, 1 until 6)

        tapEditorCaret(host, 1)
        awaitEditor(host, "前あいおうえ後", 1, 6, 1, null)
        tapEditorCaret(host, 2)
        awaitEditor(host, "前あいおうえ後", 1, 6, 2, 1 until 2)

        tapEditorCaret(host, 6)
        awaitEditor(host, "前あいおうえ後", 1, 6, 6, 1 until 6)
        tapKey("key_return")
        awaitEditor(host, "前あいおうえ後", -1, -1, 6, null)
    }

    @Test
    fun holdingThenSlidingKeepsTheWholeReadingEditable() = withRomajiKeyboard { host ->
        startRomajiInput(host)
        type("shitahatoukyouniikimasu")
        val reading = "あしたはとうきょうにいきます"
        awaitEditor(host, reading, 0, reading.length, reading.length, reading.indices)

        // A word starting at the current split must not expand it when the finger goes down.
        tapEditorCaret(host, 6)
        awaitEditor(host, reading, 0, reading.length, 6, 0 until 6)
        holdAndSlide(host, 8, listOf(3, 7, 3)) { offset ->
            val boundary = offset ?: 6
            awaitEditor(host, reading, 0, reading.length, boundary, 0 until boundary)
        }
        awaitEditor(host, reading, 0, reading.length, 3, 0 until 3)

        tapKey("key_o")
        awaitEditor(host, "あしたおはとうきょうにいきます", 0, reading.length + 1, 4, 0 until 4)
    }

    @Test
    fun tappingAndDraggingDuringConversionKeepsTheFocusedBunsetsu() = withRomajiKeyboard(bunsetsu = true) { host ->
        startRomajiInput(host)
        type("shitahatoukyouniikimasu")
        awaitEditor(host, "あしたはとうきょうにいきます", 0, 14, 14, 0 until 14)
        awaitCandidates(readingLength = 14)
        tapKey("key_space")
        awaitEditor(host, "明日は東京に行きます", 0, 10, 10, 0 until 3)

        for (offset in listOf(4, 8)) {
            tapEditorCaret(host, offset)
            awaitEditor(host, "明日は東京に行きます", 0, 10, 10, 0 until 3)
        }
        holdAndSlide(host, 8, listOf(4, 8, 4)) {
            awaitEditor(host, "明日は東京に行きます", 0, 10, 10, 0 until 3)
        }
        awaitEditor(host, "明日は東京に行きます", 0, 10, 10, 0 until 3)
    }

    @Test
    fun tappingLiveConvertedTextKeepsOnlyTheSelectedPrefixConverted() = withRomajiKeyboard(liveConversion = true) { host ->
        startRomajiInput(host)
        type("shitahatoukyouniikimasu")
        val converted = "明日は東京に行きます"
        val firstWord = "明日はとうきょうにいきます"
        val firstTwoPhrases = "明日は東京にいきます"
        awaitEditor(host, converted, 0, converted.length, 10, 0 until 10)

        // A tap inside 明日 selects the complete dictionary unit with reading あした.
        tapEditorCaret(host, 1)
        awaitEditor(host, firstWord, 0, firstWord.length, 2, 0 until 2)

        tapEditorCaret(host, 9)
        awaitEditor(host, firstTwoPhrases, 0, firstTwoPhrases.length, 6, 0 until 6)

        tapEditorCaret(host, firstTwoPhrases.length)
        awaitEditor(host, converted, 0, converted.length, 10, 0 until 10)

        // This tap is already at a converted word boundary.
        tapEditorCaret(host, 6)
        awaitEditor(host, firstTwoPhrases, 0, firstTwoPhrases.length, 6, 0 until 6)
    }

    private fun type(romaji: String) = romaji.forEach { tapKey("key_$it") }

    private fun startRomajiInput(host: FastInputHostSession) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            tapKey("key_a")
            SystemClock.sleep(350)
            var composing = false
            host.onActivity { composing = BaseInputConnection.getComposingSpanStart(it.editText.text) >= 0 }
            if (composing) return
        } while (SystemClock.uptimeMillis() < deadline)
        error("Romaji keyboard did not start composition")
    }

    private fun awaitCandidates(readingLength: Int) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            var ready = false
            instrumentation.runOnMainSync {
                ready = WindowInspector.getGlobalWindowViews().any { root ->
                    val list = root.findViewById<RecyclerView>(R.id.suggestion_recycler_view)
                    val adapter = list?.adapter as? SuggestionAdapter
                    adapter?.suggestions?.any { it.length.toInt() == readingLength } == true
                }
            }
            if (ready) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Candidates for the composing reading are unavailable")
    }

    private fun tapKey(name: String) {
        val id = context.resources.getIdentifier(name, "id", context.packageName)
        var point: PointF? = null
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (point == null && SystemClock.uptimeMillis() < deadline) {
            instrumentation.runOnMainSync {
                val key = WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull { root ->
                    root.findViewById<View>(R.id.qwerty_view)
                        ?.findViewById<View>(id)
                        ?.takeIf { it.isShown && it.width > 0 }
                }
                if (key != null) {
                    val location = IntArray(2).also(key::getLocationOnScreen)
                    point = PointF(location[0] + key.width / 2f, location[1] + key.height / 2f)
                }
            }
            if (point == null) SystemClock.sleep(50)
        }
        tap(checkNotNull(point) { "Key $name is not visible" })
    }

    private fun tapEditorCaret(host: FastInputHostSession, offset: Int) {
        // Keep consecutive editor taps out of EditText's double-tap word selection.
        SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout().toLong() + 50)
        tap(editorPoint(host, offset))
    }

    private fun editorPoint(host: FastInputHostSession, offset: Int): PointF {
        lateinit var point: PointF
        host.onActivity { activity ->
            val editor = activity.editText
            val location = IntArray(2).also(editor::getLocationOnScreen)
            val layout = editor.layout
            val line = layout.getLineForOffset(offset)
            point = PointF(
                location[0] + editor.totalPaddingLeft - editor.scrollX + layout.getPrimaryHorizontal(offset),
                location[1] + editor.totalPaddingTop - editor.scrollY + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f,
            )
        }
        return point
    }

    private fun holdAndSlide(
        host: FastInputHostSession,
        start: Int,
        offsets: List<Int>,
        checkPosition: (Int?) -> Unit,
    ) {
        SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout().toLong() + 50)
        var from = editorPoint(host, start)
        val down = SystemClock.uptimeMillis()
        injectTouch(down, MotionEvent.ACTION_DOWN, from)
        try {
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 200)
            checkPosition(null)
            for (offset in offsets) {
                val to = editorPoint(host, offset)
                repeat(10) { step ->
                    SystemClock.sleep(25)
                    val fraction = (step + 1) / 10f
                    val point = PointF(
                        from.x + (to.x - from.x) * fraction,
                        from.y + (to.y - from.y) * fraction,
                    )
                    injectTouch(down, MotionEvent.ACTION_MOVE, point)
                }
                from = to
                checkPosition(offset)
            }
        } finally {
            injectTouch(down, MotionEvent.ACTION_UP, from)
        }
    }

    private fun tap(point: PointF) {
        val down = SystemClock.uptimeMillis()
        injectTouch(down, MotionEvent.ACTION_DOWN, point)
        SystemClock.sleep(40)
        injectTouch(down, MotionEvent.ACTION_UP, point)
    }

    private fun injectTouch(down: Long, action: Int, point: PointF) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private data class EditorState(
        val text: String,
        val composing: Pair<Int, Int>,
        val selection: Pair<Int, Int>,
        val highlight: IntRange?,
    )

    private fun awaitEditor(
        host: FastInputHostSession,
        text: String,
        composingStart: Int,
        composingEnd: Int,
        caret: Int,
        highlight: IntRange?,
    ) {
        val expected = EditorState(text, composingStart to composingEnd, caret to caret, highlight)
        val deadline = SystemClock.uptimeMillis() + 10_000
        lateinit var actual: EditorState
        do {
            host.onActivity {
                val editor = it.editText
                val value = editor.text
                val span = value.getSpans(0, value.length, BackgroundColorSpan::class.java).singleOrNull()
                actual = EditorState(
                    value.toString(),
                    BaseInputConnection.getComposingSpanStart(value) to BaseInputConnection.getComposingSpanEnd(value),
                    editor.selectionStart to editor.selectionEnd,
                    span?.let { value.getSpanStart(it) until value.getSpanEnd(it) },
                )
            }
            if (actual == expected) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        assertEquals(expected, actual)
    }

    private fun withRomajiKeyboard(
        bunsetsu: Boolean = false,
        liveConversion: Boolean = false,
        block: (FastInputHostSession) -> Unit,
    ) {
        val ime = "${context.packageName}/${IMEService::class.java.name}"
        val originalIme = shell("settings get secure default_input_method")
        val wasEnabled = shell("ime list -s").lines().contains(ime)
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val settings = mapOf(
            "keyboard_order_preference" to "[\"ROMAJI\"]",
            "save_last_used_keyboard" to false,
            "keyboard_floating_preference" to false,
            "allow_fullscreen_mode_preference" to false,
            "learn_dictionary_preference" to false,
            "live_conversion_preference" to liveConversion,
            "live_conversion_start_length_preference" to 1,
            "live_conversion_candidate_yomi_preference" to false,
            "conversion_bunsetsu_separation_preference" to bunsetsu,
            "conversion_bunsetsu_cursor_move_preference" to bunsetsu,
        )
        val previous = settings.keys.associateWith { prefs.all[it] }
        fun save(values: Map<String, Any?>) {
            assertTrue(prefs.edit().apply {
                for ((key, value) in values) {
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                        is Int -> putInt(key, value)
                        null -> remove(key)
                        else -> error("Unexpected preference type for $key")
                    }
                }
            }.commit())
        }
        try {
            save(settings)
            shell("ime enable $ime")
            shell("ime set $ime")
            assertEquals(ime, shell("settings get secure default_input_method"))
            FastInputHostSession.launch(context).use(block)
        } finally {
            if (originalIme.isNotBlank() && originalIme != "null") shell("ime set $originalIme")
            if (!wasEnabled) shell("ime disable $ime")
            save(previous)
        }
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)
    ).bufferedReader().use { it.readText().trim() }
}
