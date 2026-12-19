package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.kazumaproject.core.domain.extensions.toZenkaku
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.CustomRomajiScreenConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.RomajiKanaConverter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CustomKeyboardRomajiSymbolRegressionTest {
    private val defaultHalfWidthRules: Map<String, Pair<String, Int>> =
        JsonParser.parseString(javaClass.getResource("/romaji/default-312.json")!!.readText())
            .asJsonObject
            .entrySet()
            .associate { (key, value) ->
                key to (value.asJsonArray[0].asString to value.asJsonArray[1].asInt)
            }

    private val defaultZenkakuRules: Map<String, Pair<String, Int>> =
        defaultHalfWidthRules.mapKeys { (key, _) ->
            buildString(key.length) { for (ch in key) append(ch.toZenkaku()) }
        }

    private val servicesToCleanup = mutableListOf<IMEService>()

    @After
    fun tearDown() {
        servicesToCleanup.forEach { svc ->
            listOf("scope", "ioScope").forEach { field ->
                runCatching { ReflectionHelpers.getField<CoroutineScope>(svc, field).cancel() }
            }
        }
        servicesToCleanup.clear()
    }

    private fun createService(isDefaultMap: Boolean = true): IMEService {
        val context: Context = ApplicationProvider.getApplicationContext()
        return IMEService().also { svc ->
            ReflectionHelpers.callInstanceMethod<Unit>(
                svc,
                "attachBaseContext",
                ClassParameter.from(Context::class.java, context),
            )
            servicesToCleanup.add(svc)
            ReflectionHelpers.getField<MutableStateFlow<TenKeyQWERTYMode>>(svc, "_tenKeyQWERTYMode").value =
                TenKeyQWERTYMode.Custom
            ReflectionHelpers.setField(svc, "isCustomLayoutRomajiMode", true)
            ReflectionHelpers.setField(svc, "isDefaultRomajiHenkanMap", isDefaultMap)
            ReflectionHelpers.setField(svc, "romajiConverter", RomajiKanaConverter(defaultZenkakuRules))
            ReflectionHelpers.setField(
                svc,
                "customRomajiScreenConverter",
                if (isDefaultMap) null else CustomRomajiScreenConverter(defaultHalfWidthRules),
            )
        }
    }

    private fun inputFlow(service: IMEService): MutableStateFlow<String> =
        ReflectionHelpers.getField(service, "_inputString")

    @Test
    fun singleCharSymbols_remainIntactAsComposingTextInDefaultRomajiMode() {
        val service = createService(isDefaultMap = true)
        for (symbol in listOf("…", "：", "！", "？", "ｰ", "‥")) {
            inputFlow(service).value = ""
            service.applyCustomLayoutRomajiInput(text = symbol, shiftedText = symbol, isMultiChar = false)
            assertEquals("Symbol [$symbol] must not be corrupted", symbol, inputFlow(service).value)
        }
    }

    @Test
    fun multiCharMarkdownAndBracketKeys_remainIntactAndSurviveSubsequentRomajiInput() {
        for (isDefaultMap in listOf(true, false)) {
            val service = createService(isDefaultMap = isDefaultMap)
            for (multiChar in listOf("- ", "ｰ ", "* ", "+ ", "……", "（）", "「」")) {
                inputFlow(service).value = ""
                service.applyCustomLayoutRomajiInput(
                    text = multiChar,
                    shiftedText = multiChar,
                    isMultiChar = true,
                )
                assertEquals(
                    "defaultMap=$isDefaultMap: [$multiChar] must stay literal",
                    multiChar,
                    inputFlow(service).value,
                )

                // Subsequent romaji keystrokes must not retroactively rewrite the preceding symbol
                service.applyCustomLayoutRomajiInput(text = "k", shiftedText = "k", isMultiChar = false)
                service.applyCustomLayoutRomajiInput(text = "a", shiftedText = "a", isMultiChar = false)
                assertEquals(
                    "defaultMap=$isDefaultMap: [$multiChar] followed by ka",
                    "${multiChar}か",
                    inputFlow(service).value,
                )
            }
        }
    }

    @Test
    fun shiftedHyphenFollowedByUnshiftedRomaji_preservesLiteralHyphen() {
        val service = createService(isDefaultMap = true)
        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.ONE_SHOT)
        service.applyCustomLayoutRomajiInput(text = "-", shiftedText = "-", isMultiChar = false)
        assertEquals("-", inputFlow(service).value)

        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.OFF)
        service.applyCustomLayoutRomajiInput(text = "a", shiftedText = "a", isMultiChar = false)
        assertEquals("-あ", inputFlow(service).value)
    }

    @Test
    fun multiCharLowercaseRomajiKey_convertsWhenUnshiftedAndStaysLiteralWhenShifted() {
        val service = createService(isDefaultMap = true)
        service.applyCustomLayoutRomajiInput(text = "shi", shiftedText = "shi", isMultiChar = true)
        assertEquals("し", inputFlow(service).value)

        inputFlow(service).value = ""
        ReflectionHelpers.setField(service, "customKeyboardShiftState", CustomKeyboardShiftState.ONE_SHOT)
        service.applyCustomLayoutRomajiInput(text = "shi", shiftedText = "SHI", isMultiChar = true)
        assertEquals("SHI", inputFlow(service).value)
    }
}
