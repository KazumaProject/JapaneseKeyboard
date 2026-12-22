package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.kazumaproject.core.domain.extensions.toZenkaku
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_romaji.database.RomajiMapEntity
import com.kazumaproject.markdownhelperkeyboard.databinding.FloatingKeyboardLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.SymbolKeyboardState
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.CustomRomajiScreenConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.RomajiKanaConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitKeyboardSelection
import com.kazumaproject.markdownhelperkeyboard.ime_service.split_keyboard.SplitSlot
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CustomKeyboardPerLayoutRomajiServiceTest {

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

    private fun createService(globalIsDefaultMap: Boolean = true): IMEService {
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
            ReflectionHelpers.setField(svc, "currentInputModeForSession", InputMode.ModeJapanese)
            ReflectionHelpers.setField(svc, "isCustomLayoutRomajiMode", true)
            ReflectionHelpers.setField(svc, "isDefaultRomajiHenkanMap", globalIsDefaultMap)
            ReflectionHelpers.setField(svc, "romajiConverter", RomajiKanaConverter(defaultZenkakuRules))
            ReflectionHelpers.setField(
                svc,
                "customRomajiScreenConverter",
                if (globalIsDefaultMap) {
                    null
                } else {
                    CustomRomajiScreenConverter(
                        rules = mapOf("xa" to ("GLOBAL" to 2)),
                        autoSokuon = false,
                        autoN = false
                    )
                },
            )
        }
    }

    private fun inputFlow(service: IMEService): MutableStateFlow<String> =
        ReflectionHelpers.getField(service, "_inputString")

    private fun tailRef(service: IMEService): AtomicReference<String> =
        ReflectionHelpers.getField(service, "stringInTail")

    @Test
    fun perLayoutRomajiMap_overridesGlobalDefaultAndSwitchesCleanlyAcrossLayoutsAndTailState() {
        val service = createService(globalIsDefaultMap = true)

        val defaultEntity = RomajiMapEntity(
            id = 1L,
            name = "デフォルト",
            mapData = defaultHalfWidthRules,
            isActive = true,
            isDeletable = false
        )
        val azikEntity = RomajiMapEntity(
            id = 2L,
            name = "AZIK",
            mapData = mapOf(
                ";" to ("ん" to 1),
                "kz" to ("かん" to 2),
                "ka" to ("か" to 2)
            ),
            isActive = false,
            isDeletable = true,
            autoSokuon = false,
            autoN = false
        )
        val skyEntity = RomajiMapEntity(
            id = 3L,
            name = "CustomAutoN",
            mapData = mapOf(
                "q" to ("きゅ" to 1),
                "ka" to ("か" to 2)
            ),
            isActive = false,
            isDeletable = true,
            autoSokuon = true,
            autoN = true
        )
        service.updateRomajiEnginesCache(listOf(defaultEntity, azikEntity, skyEntity))

        val layoutGlobal = CustomKeyboardLayout(
            layoutId = 10L,
            name = "FollowGlobal",
            columnCount = 5,
            rowCount = 4,
            isRomaji = true,
            stableId = "stable-global",
            romajiMapId = null
        )
        val layoutAzik = CustomKeyboardLayout(
            layoutId = 11L,
            name = "AzikLayout",
            columnCount = 5,
            rowCount = 4,
            isRomaji = true,
            stableId = "stable-azik",
            romajiMapId = 2L
        )
        val layoutSky = CustomKeyboardLayout(
            layoutId = 12L,
            name = "SkyLayout",
            columnCount = 5,
            rowCount = 4,
            isRomaji = true,
            stableId = "stable-sky",
            romajiMapId = 3L
        )
        ReflectionHelpers.setField(service, "customLayouts", listOf(layoutGlobal, layoutAzik, layoutSky))

        // 1) Select AZIK layout while global is Default -> ";", "kz" and autoN=false take effect
        ReflectionHelpers.setField(service, "currentCustomKeyboardStableId", "stable-azik")
        tailRef(service).set("です")
        service.applyCustomLayoutRomajiInput("k", "k", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("z", "z", isMultiChar = false)
        service.applyCustomLayoutRomajiInput(";", ";", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("n", "n", isMultiChar = false)
        assertEquals("かんんn", inputFlow(service).value)
        assertEquals("です", tailRef(service).get())

        // Flush on AZIK respects autoN = false (keeps trailing 'n') and preserves tail
        val flushedAzik = ReflectionHelpers.callInstanceMethod<String?>(
            service,
            "flushCustomLayoutRomaji",
            ClassParameter.from(String::class.java, inputFlow(service).value)
        )
        assertEquals("かんんn", flushedAzik)
        assertEquals("です", tailRef(service).get())

        // 2) Switch to SkyLayout (autoN = true, "q" -> "きゅ")
        inputFlow(service).value = ""
        ReflectionHelpers.setField(service, "currentCustomKeyboardStableId", "stable-sky")
        service.applyCustomLayoutRomajiInput("q", "q", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("n", "n", isMultiChar = false)
        assertEquals("きゅn", inputFlow(service).value)
        val flushedSky = ReflectionHelpers.callInstanceMethod<String?>(
            service,
            "flushCustomLayoutRomaji",
            ClassParameter.from(String::class.java, inputFlow(service).value)
        )
        assertEquals("きゅん", flushedSky)

        // 3) Switch to FollowGlobal (null -> uses global Default map: ";" stays ";", "ka" -> "か")
        inputFlow(service).value = ""
        ReflectionHelpers.setField(service, "currentCustomKeyboardStableId", "stable-global")
        service.applyCustomLayoutRomajiInput(";", ";", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("k", "k", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("a", "a", isMultiChar = false)
        assertEquals(";か", inputFlow(service).value)
    }

    @Test
    fun perLayoutBuiltInDefault_overridesGlobalCustomMap() {
        // Global is a custom map where "xa" -> "GLOBAL" and autoSokuon = false
        val service = createService(globalIsDefaultMap = false)

        val defaultEntity = RomajiMapEntity(
            id = 1L,
            name = "デフォルト",
            mapData = defaultHalfWidthRules,
            isActive = false,
            isDeletable = false
        )
        val activeCustomEntity = RomajiMapEntity(
            id = 5L,
            name = "ActiveCustom",
            mapData = mapOf("xa" to ("GLOBAL" to 2)),
            isActive = true,
            isDeletable = true,
            autoSokuon = false,
            autoN = false
        )
        service.updateRomajiEnginesCache(listOf(defaultEntity, activeCustomEntity))

        val pinnedDefaultLayout = CustomKeyboardLayout(
            layoutId = 20L,
            name = "PinnedBuiltInDefault",
            columnCount = 5,
            rowCount = 4,
            isRomaji = true,
            stableId = "pinned-default",
            romajiMapId = 1L
        )
        val followGlobalLayout = CustomKeyboardLayout(
            layoutId = 21L,
            name = "FollowGlobalCustom",
            columnCount = 5,
            rowCount = 4,
            isRomaji = true,
            stableId = "follow-global-custom",
            romajiMapId = null
        )
        ReflectionHelpers.setField(service, "customLayouts", listOf(pinnedDefaultLayout, followGlobalLayout))

        // Pinned built-in default uses standard romaji ("xa" -> "ぁ", trailing "n" flushes to "ん")
        ReflectionHelpers.setField(service, "currentCustomKeyboardStableId", "pinned-default")
        service.applyCustomLayoutRomajiInput("x", "x", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("a", "a", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("n", "n", isMultiChar = false)
        assertEquals("ぁn", inputFlow(service).value)
        val flushedDefault = ReflectionHelpers.callInstanceMethod<String?>(
            service,
            "flushCustomLayoutRomaji",
            ClassParameter.from(String::class.java, inputFlow(service).value)
        )
        assertEquals("ぁん", flushedDefault)

        // Follow-global layout uses the active custom map ("xa" -> "GLOBAL", autoN = false)
        inputFlow(service).value = ""
        ReflectionHelpers.setField(service, "currentCustomKeyboardStableId", "follow-global-custom")
        service.applyCustomLayoutRomajiInput("x", "x", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("a", "a", isMultiChar = false)
        service.applyCustomLayoutRomajiInput("n", "n", isMultiChar = false)
        assertEquals("GLOBALn", inputFlow(service).value)
        val flushedCustom = ReflectionHelpers.callInstanceMethod<String?>(
            service,
            "flushCustomLayoutRomaji",
            ClassParameter.from(String::class.java, inputFlow(service).value)
        )
        assertEquals("GLOBALn", flushedCustom)
    }

    @Test
    fun splitKeyboardPanes_resolveDistinctRomajiMapsPerActivePane() {
        val service = createService(globalIsDefaultMap = true)
        val themed = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_MarkdownKeyboard)

        val mapLeft = RomajiMapEntity(
            id = 101L,
            name = "LeftMap",
            mapData = mapOf("a" to ("左" to 1)),
            isActive = false,
            isDeletable = true
        )
        val mapRight = RomajiMapEntity(
            id = 102L,
            name = "RightMap",
            mapData = mapOf("a" to ("右" to 1)),
            isActive = false,
            isDeletable = true
        )
        service.updateRomajiEnginesCache(listOf(mapLeft, mapRight))

        val leftLayout = CustomKeyboardLayout(
            layoutId = 1L,
            name = "LeftCustom",
            columnCount = 5,
            rowCount = 4,
            isRomaji = true,
            stableId = "left-stable",
            romajiMapId = 101L
        )
        val rightLayout = CustomKeyboardLayout(
            layoutId = 2L,
            name = "RightCustom",
            columnCount = 5,
            rowCount = 4,
            isRomaji = true,
            stableId = "right-stable",
            romajiMapId = 102L
        )
        ReflectionHelpers.setField(service, "customLayouts", listOf(leftLayout, rightLayout))

        val splitStateClass = Class.forName(
            "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService\$SplitInputState"
        )
        val primaryCtor = splitStateClass.declaredConstructors
            .first { c ->
                val types = c.parameterTypes
                types.isNotEmpty() && types[0] == SplitSlot::class.java && !c.isSynthetic
            }
            .apply { isAccessible = true }

        fun newSplitState(slot: SplitSlot, stableId: String): Any {
            val binding = FloatingKeyboardLayoutBinding.inflate(LayoutInflater.from(themed))
            val selection = SplitKeyboardSelection(KeyboardType.CUSTOM, stableId)
            val params = arrayOfNulls<Any>(primaryCtor.parameterCount)
            params[0] = slot
            params[1] = selection
            params[2] = binding
            params[3] = SuggestionAdapter()
            params[4] = TenKeyQWERTYMode.Custom
            params[5] = InputMode.ModeJapanese
            params[6] = false
            params[7] = KeyboardInputMode.HIRAGANA
            params[8] = CustomKeyboardShiftState.OFF
            params[9] = CustomKeyboardShiftState.OFF
            params[10] = CustomKeyboardShiftState.OFF
            params[11] = true
            params[12] = false
            params[13] = null
            params[14] = RestartInputModeQwertyReturnSource.None
            params[15] = false
            params[16] = false
            params[17] = false
            params[18] = false
            params[19] = SymbolKeyboardState()
            params[20] = null
            params[21] = null
            params[22] = TenKeyQWERTYMode.Custom
            params[23] = false
            params[24] = null
            params[25] = null
            params[26] = null
            params[27] = null
            params[28] = null
            return primaryCtor.newInstance(*params)
        }

        val splitInputs = ReflectionHelpers.getField<LinkedHashMap<SplitSlot, Any>>(service, "splitInputs")
        splitInputs[SplitSlot.MAIN] = newSplitState(SplitSlot.MAIN, "left-stable")
        splitInputs[SplitSlot.SUB] = newSplitState(SplitSlot.SUB, "right-stable")

        ReflectionHelpers.setField(service, "activeSplitSlot", SplitSlot.MAIN)
        service.applyCustomLayoutRomajiInput("a", "a", isMultiChar = false)
        assertEquals("左", inputFlow(service).value)

        ReflectionHelpers.setField(service, "activeSplitSlot", SplitSlot.SUB)
        service.applyCustomLayoutRomajiInput("a", "a", isMultiChar = false)
        assertEquals("左右", inputFlow(service).value)
    }

    @Test
    fun engineCache_reusesUnchangedConverterInstancesAndReleasesAllOnDestroyCleanup() {
        val service = createService(globalIsDefaultMap = true)
        val mapA = RomajiMapEntity(
            id = 50L,
            name = "MapA",
            mapData = mapOf("a" to ("あ" to 1)),
            isActive = false,
            isDeletable = true,
            autoSokuon = true,
            autoN = true
        )
        service.updateRomajiEnginesCache(listOf(mapA))
        val layout = CustomKeyboardLayout(
            layoutId = 1L,
            name = "L",
            columnCount = 5,
            rowCount = 4,
            isRomaji = true,
            stableId = "s1",
            romajiMapId = 50L
        )
        ReflectionHelpers.setField(service, "customLayouts", listOf(layout))
        ReflectionHelpers.setField(service, "currentCustomKeyboardStableId", "s1")

        val firstConverter = service.resolveActiveCustomLayoutRomajiEngine().customScreenConverter!!
        // Unchanged emission keeps exact same converter reference (required by Space guard !== check)
        service.updateRomajiEnginesCache(listOf(mapA.copy()))
        val secondConverter = service.resolveActiveCustomLayoutRomajiEngine().customScreenConverter!!
        assertSame(firstConverter, secondConverter)

        // Setting mutation replaces converter reference
        service.updateRomajiEnginesCache(listOf(mapA.copy(autoN = false)))
        val thirdConverter = service.resolveActiveCustomLayoutRomajiEngine().customScreenConverter!!
        assertNotSame(firstConverter, thirdConverter)

        // Removing the map falls back cleanly to global default engine
        service.updateRomajiEnginesCache(emptyList())
        val fallbackEngine = service.resolveActiveCustomLayoutRomajiEngine()
        assertTrue(fallbackEngine.isDefaultMap)
        assertNull(fallbackEngine.customScreenConverter)
        val enginesMap = ReflectionHelpers.getField<Map<Long, Any>>(service, "romajiEnginesByMapId")
        val snapshotsMap = ReflectionHelpers.getField<Map<Long, Any>>(service, "romajiMapSnapshotsById")
        assertTrue(enginesMap.isEmpty())
        assertTrue(snapshotsMap.isEmpty())
    }

    @Test
    fun syncSnapshotReverseCandidatesAndTabSwitchToNonRomaji_respectAssignedRomajiMap() {
        val service = createService(globalIsDefaultMap = false)
        service.appPreference = org.mockito.kotlin.mock()

        val activeAzik = RomajiMapEntity(
            id = 70L,
            name = "ActiveAzik",
            mapData = mapOf("kz" to ("かん" to 2), "ka" to ("か" to 2)),
            isActive = true,
            isDeletable = true,
            autoSokuon = true,
            autoN = false
        )
        val altAutoN = RomajiMapEntity(
            id = 71L,
            name = "AltAutoN",
            mapData = mapOf("ky" to ("き" to 2), "ka" to ("か" to 2)),
            isActive = false,
            isDeletable = true,
            autoSokuon = true,
            autoN = true
        )

        // 1) Atomic snapshot sync shares exact converter instance between global and per-layout cache
        val syncedActive = service.syncRomajiMapsSnapshot(listOf(activeAzik, altAutoN))
        assertEquals(activeAzik, syncedActive)
        val globalScreenConverter = ReflectionHelpers.getField<CustomRomajiScreenConverter?>(
            service,
            "customRomajiScreenConverter"
        )

        val azikRomajiLayout = CustomKeyboardLayout(
            layoutId = 1L,
            name = "AzikRomaji",
            columnCount = 5,
            rowCount = 4,
            isRomaji = true,
            stableId = "azik-romaji",
            romajiMapId = 70L
        )
        val autoNRomajiLayout = CustomKeyboardLayout(
            layoutId = 2L,
            name = "AutoNRomaji",
            columnCount = 5,
            rowCount = 4,
            isRomaji = true,
            stableId = "auton-romaji",
            romajiMapId = 71L
        )
        val kanaFlickLayout = CustomKeyboardLayout(
            layoutId = 3L,
            name = "KanaFlick",
            columnCount = 5,
            rowCount = 4,
            isRomaji = false,
            stableId = "kana-flick",
            romajiMapId = null
        )
        ReflectionHelpers.setField(
            service,
            "customLayouts",
            listOf(azikRomajiLayout, autoNRomajiLayout, kanaFlickLayout)
        )

        ReflectionHelpers.setField(service, "currentCustomKeyboardStableId", "azik-romaji")
        assertSame(
            globalScreenConverter,
            service.resolveActiveCustomLayoutRomajiEngine().customScreenConverter
        )

        // 2) Reverse kana -> romaji candidates use the active layout's assigned map ("き" -> "ky")
        ReflectionHelpers.setField(service, "currentCustomKeyboardStableId", "auton-romaji")
        val candidates = ReflectionHelpers.callInstanceMethod<List<com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate>>(
            service,
            "getRomajiCandidates",
            ClassParameter.from(String::class.java, "き")
        )
        assertTrue(candidates.any { it.string == "ky" })

        // 3) Switching from autoN=true romaji layout ("かn") to non-romaji flick layout flushes "n" -> "ん"
        //    using the departing layout's map before changing selection
        inputFlow(service).value = "かn"
        ReflectionHelpers.setField(service, "currentCustomKeyboardPosition", 1)
        ReflectionHelpers.setField(service, "currentCustomKeyboardStableId", "auton-romaji")
        ReflectionHelpers.setField(service, "keyboardRepository", org.mockito.kotlin.mock<com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository>())
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "selectCustomKeyboardTab",
            ClassParameter.from(Int::class.javaPrimitiveType, 2),
            ClassParameter.from(CustomKeyboardSelectionReason::class.java, CustomKeyboardSelectionReason.UserNextTab)
        )
        assertEquals("かん", inputFlow(service).value)

        // 4) Switching from autoN=false romaji layout ("かn") to non-romaji flick layout preserves "かn"
        ReflectionHelpers.setField(service, "isCustomLayoutRomajiMode", true)
        ReflectionHelpers.setField(service, "currentCustomKeyboardPosition", 0)
        ReflectionHelpers.setField(service, "currentCustomKeyboardStableId", "azik-romaji")
        inputFlow(service).value = "かn"
        ReflectionHelpers.callInstanceMethod<Unit>(
            service,
            "selectCustomKeyboardTab",
            ClassParameter.from(Int::class.javaPrimitiveType, 2),
            ClassParameter.from(CustomKeyboardSelectionReason::class.java, CustomKeyboardSelectionReason.UserNextTab)
        )
        assertEquals("かn", inputFlow(service).value)
    }
}
