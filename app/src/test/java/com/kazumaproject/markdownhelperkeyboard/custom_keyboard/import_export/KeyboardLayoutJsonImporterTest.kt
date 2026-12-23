package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.import_export

import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.KeyTextInputBehavior
import com.kazumaproject.custom_keyboard.data.KeyboardLayoutUsageMode
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.FlickMapping
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.FullKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.KeyDefinition
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.KeyWithFlicks
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.SpacerDefinition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [KeyboardLayoutJsonImporter] / [KeyboardLayoutJsonExporter] の互換性テスト。
 *
 * 主な観点:
 * - 旧 root array 形式 (spacers なし / null / 完全形)
 * - flick 系 List 欠損
 * - 新 schemaVersion object 形式
 * - export round-trip
 */
class KeyboardLayoutJsonImporterTest {

    /**
     * 共通: テストで使う最小レイアウト JSON。
     * 古いバージョン由来の JSON にあわせて spacers / 各 flick 系 list は意図的に省略する。
     */
    private val minimalLayoutJson = """
        {
            "layout": {
                "layoutId": 0,
                "name": "TestKeyboard",
                "columnCount": 5,
                "rowCount": 4,
                "isRomaji": false,
                "isDirectMode": false,
                "createdAt": 0,
                "sortOrder": 0,
                "stableId": "stable-1"
            },
            "keysWithFlicks": []
        }
    """.trimIndent()

    @Test
    fun missingOrMalformedRulesAreNotImportedAsAnEmptyCustomMap() {
        for (map in listOf(
            """{"name":"Custom"}""",
            """{"name":"Custom","mapData":null}""",
            """{"name":"Custom","mapData":{"a":null,"k":{}," ":{"kana":"あ"},"i":{"kana":" "}}}"""
        )) {
            val layout = JsonParser.parseString(minimalLayoutJson).asJsonObject
            layout["layout"].asJsonObject.add("romajiMap", JsonParser.parseString(map))
            val json = """{"schemaVersion":8,"layouts":[$layout]}"""
            assertNull(map, parseSuccessLayouts(json).single().assignedRomajiMap)
        }
    }

    // -----------------------------
    // A. 旧 root array で spacers が無くても import できる
    // -----------------------------
    @Test
    fun parse_legacyRootArray_withoutSpacers_doesNotCrash_andSpacersIsEmpty() {
        val json = "[$minimalLayoutJson]"

        val result = parseSuccessLayouts(json)

        assertEquals(1, result.size)
        val layout = result.single()
        assertEquals("TestKeyboard", layout.layout.name)
        assertEquals(emptyList<Any>(), layout.spacers)
        assertEquals(emptyList<Any>(), layout.keysWithFlicks)
    }

    // -----------------------------
    // B. spacers: null でも import できる
    // -----------------------------
    @Test
    fun parse_legacyRootArray_withNullSpacers_isNormalizedToEmpty() {
        val json = """
            [
              {
                "layout": {
                    "layoutId": 0,
                    "name": "TestKeyboard",
                    "columnCount": 5,
                    "rowCount": 4,
                    "isRomaji": false,
                    "isDirectMode": false,
                    "createdAt": 0,
                    "sortOrder": 0,
                    "stableId": "stable-1"
                },
                "keysWithFlicks": [],
                "spacers": null
              }
            ]
        """.trimIndent()

        val result = parseSuccessLayouts(json)

        assertEquals(1, result.size)
        assertEquals(emptyList<Any>(), result.single().spacers)
    }

    // -----------------------------
    // C. flick 系 List が無くても / null でも import できる
    // -----------------------------
    @Test
    fun parse_keysWithFlicks_missingFlickFields_isNormalizedToEmpty() {
        val json = """
            [
              {
                "layout": {
                    "layoutId": 0,
                    "name": "TestKeyboard",
                    "columnCount": 5,
                    "rowCount": 4,
                    "isRomaji": false,
                    "isDirectMode": false,
                    "createdAt": 0,
                    "sortOrder": 0,
                    "stableId": "stable-1"
                },
                "keysWithFlicks": [
                  {
                    "key": {
                      "keyId": 0,
                      "ownerLayoutId": 0,
                      "label": "あ",
                      "row": 0,
                      "column": 0,
                      "rowSpan": 1,
                      "colSpan": 1,
                      "keyType": "PETAL_FLICK",
                      "isSpecialKey": false,
                      "drawableResId": null,
                      "keyIdentifier": "key-1",
                      "action": null
                    }
                  },
                  {
                    "key": {
                      "keyId": 0,
                      "ownerLayoutId": 0,
                      "label": "い",
                      "row": 0,
                      "column": 1,
                      "rowSpan": 1,
                      "colSpan": 1,
                      "keyType": "PETAL_FLICK",
                      "isSpecialKey": false,
                      "drawableResId": null,
                      "keyIdentifier": "key-2",
                      "action": null
                    },
                    "flicks": null,
                    "circularFlicks": null,
                    "twoStepFlicks": null,
                    "longPressFlicks": null,
                    "twoStepLongPressFlicks": null
                  }
                ]
              }
            ]
        """.trimIndent()

        val result = parseSuccessLayouts(json)

        assertEquals(1, result.size)
        val layout = result.single()
        assertEquals(2, layout.keysWithFlicks.size)
        layout.keysWithFlicks.forEach { kw ->
            assertEquals(emptyList<Any>(), kw.flicks)
            assertEquals(emptyList<Any>(), kw.circularFlicks)
            assertEquals(emptyList<Any>(), kw.twoStepFlicks)
            assertEquals(emptyList<Any>(), kw.longPressFlicks)
            assertEquals(emptyList<Any>(), kw.twoStepLongPressFlicks)
        }
    }

    // -----------------------------
    // D. schemaVersion = 1 object 形式を import できる
    // -----------------------------
    @Test
    fun parse_schemaVersion1_objectFormat_isAccepted() {
        val json = """
            {
              "schemaVersion": 1,
              "layouts": [
                $minimalLayoutJson
              ]
            }
        """.trimIndent()

        val result = parseSuccessLayouts(json)

        assertEquals(1, result.size)
        assertEquals("TestKeyboard", result.single().layout.name)
    }

    @Test
    fun parse_versionedObject_withBlankLayoutName_generatesNameAndWarning() {
        val json = versionedBackupWithLayoutName("\"name\": \"\"")

        val result = KeyboardLayoutJsonImporter.parse(json)
        val success = result as KeyboardLayoutImportResult.Success

        assertEquals(1, success.layouts.size)
        assertEquals("Imported Keyboard 1", success.layouts.single().layout.name)
        assertTrue(
            success.warnings.any {
                it == KeyboardLayoutImportWarning.MissingLayoutNameGenerated(
                    layoutIndex = 0,
                    generatedName = "Imported Keyboard 1"
                )
            }
        )
    }

    @Test
    fun parse_versionedObject_withWhitespaceLayoutName_generatesNameAndWarning() {
        val json = versionedBackupWithLayoutName("\"name\": \"   \"")

        val result = KeyboardLayoutJsonImporter.parse(json)
        val success = result as KeyboardLayoutImportResult.Success

        assertEquals("Imported Keyboard 1", success.layouts.single().layout.name)
        assertTrue(success.warnings.any { it is KeyboardLayoutImportWarning.MissingLayoutNameGenerated })
    }

    @Test
    fun parse_legacyArrayAndObject_withMissingLayoutName_generatesNameAndWarning() {
        val layoutWithoutName = legacyLayoutWithoutNameJson()
        val cases = listOf(
            "[$layoutWithoutName]",
            """{ "layouts": [ $layoutWithoutName ] }""",
            layoutWithoutName
        )

        cases.forEach { json ->
            val result = KeyboardLayoutJsonImporter.parse(json)
            val success = result as KeyboardLayoutImportResult.Success

            assertEquals("Imported Keyboard 1", success.layouts.single().layout.name)
            assertTrue(success.warnings.any { it is KeyboardLayoutImportWarning.MissingLayoutNameGenerated })
        }
    }

    // -----------------------------
    // E. export は最新 schemaVersion の object 形式になる
    // -----------------------------
    @Test
    fun exporter_emitsSchemaVersionedObjectRoot() {
        // FullKeyboardLayout を経由しない簡易テスト:
        // export のフォーマット保証だけ確認するため、
        // exporter に空 list を渡して root 形 / schemaVersion を検証する。
        val json = KeyboardLayoutJsonExporter.toJson(emptyList())

        val root = JsonParser.parseString(json)
        assertTrue("root must be object", root.isJsonObject)

        val obj = root.asJsonObject
        assertEquals(KeyboardLayoutJsonImporter.LATEST_SCHEMA_VERSION, obj["schemaVersion"].asInt)
        assertNotNull(obj["layouts"])
        assertTrue("layouts must be array", obj["layouts"].isJsonArray)
        assertEquals(0, obj["layouts"].asJsonArray.size())
    }

    @Test
    fun parse_versionedToggleBehavior_restoresToggle() {
        val json = versionedBackupWithLayoutName("\"name\": \"Toggle\"")
            .replace("\"action\": null", "\"action\": null, \"textInputBehavior\": \"TOGGLE\"")

        val imported = parseSuccessLayouts(json).single()

        assertEquals(
            KeyTextInputBehavior.TOGGLE.dbValue,
            imported.keysWithFlicks.single().key.textInputBehavior
        )
    }

    @Test
    fun parse_backupWithoutToggleBehavior_defaultsToNormal() {
        val imported = parseSuccessLayouts(
            versionedBackupWithLayoutName("\"name\": \"Normal\"")
        ).single()

        assertEquals(
            KeyTextInputBehavior.NORMAL.dbValue,
            imported.keysWithFlicks.single().key.textInputBehavior
        )
    }

    @Test
    fun parse_legacyShift_addsPromoteCapsLockDoubleTapDefault() {
        val json = """
            [
              {
                "layout": {
                  "layoutId": 1,
                  "name": "Legacy Shift",
                  "columnCount": 1,
                  "rowCount": 1,
                  "stableId": "legacy-shift"
                },
                "keysWithFlicks": [
                  {
                    "key": {
                      "keyIdentifier": "shift",
                      "label": "",
                      "row": 0,
                      "column": 0,
                      "keyType": "NORMAL",
                      "isSpecialKey": true,
                      "action": "ShiftKeyPressed"
                    }
                  }
                ]
              }
            ]
        """.trimIndent()

        val key = KeyboardLayoutJsonImporter.parse(json)
            .layoutsOrThrow()
            .single()
            .keysWithFlicks
            .single()
            .key

        assertEquals("CapLockKey", key.doubleTapAction)
        assertEquals("PROMOTE", key.doubleTapPolicy)
    }

    @Test
    fun parse_schema3ShiftWithExplicitDisable_doesNotRestoreDefault() {
        val json = """
            {
              "schemaVersion": 3,
              "layouts": [
                {
                  "layout": {
                    "layoutId": 1,
                    "name": "Disabled Shift",
                    "columnCount": 1,
                    "rowCount": 1,
                    "stableId": "disabled-shift"
                  },
                  "keysWithFlicks": [
                    {
                      "key": {
                        "keyIdentifier": "shift",
                        "label": "",
                        "row": 0,
                        "column": 0,
                        "keyType": "NORMAL",
                        "isSpecialKey": true,
                        "action": "ShiftKeyPressed",
                        "doubleTapEnabled": false
                      }
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val key = KeyboardLayoutJsonImporter.parse(json)
            .layoutsOrThrow()
            .single()
            .keysWithFlicks
            .single()
            .key

        assertEquals(null, key.doubleTapAction)
        assertEquals(null, key.doubleTapPolicy)
    }

    @Test
    fun exportImport_roundTrip_preservesSpecialKeyActions() {
        val fullLayout = FullKeyboardLayout(
            layout = CustomKeyboardLayout(
                layoutId = 1,
                name = "Double Tap",
                columnCount = 2,
                rowCount = 1,
                stableId = "double-tap"
            ),
            keysWithFlicks = listOf(
                KeyWithFlicks(
                    key = KeyDefinition(
                        keyId = 1,
                        ownerLayoutId = 1,
                        label = "Cut",
                        row = 0,
                        column = 0,
                        keyType = KeyType.NORMAL,
                        isSpecialKey = true,
                        keyIdentifier = "cut",
                        action = "Cut",
                        doubleTapAction = "Copy",
                        doubleTapPolicy = "EXCLUSIVE",
                        longPressAction = "MoveToCustomKeyboard:alternate"
                    ),
                    flicks = emptyList(),
                    circularFlicks = emptyList(),
                    twoStepFlicks = emptyList(),
                    longPressFlicks = emptyList(),
                    twoStepLongPressFlicks = emptyList()
                ),
                KeyWithFlicks(
                    key = KeyDefinition(
                        keyId = 2,
                        ownerLayoutId = 1,
                        label = "Select all",
                        row = 0,
                        column = 1,
                        keyType = KeyType.NORMAL,
                        isSpecialKey = true,
                        keyIdentifier = "select-all",
                        action = "SelectAll"
                    ),
                    flicks = emptyList(),
                    circularFlicks = emptyList(),
                    twoStepFlicks = emptyList(),
                    longPressFlicks = emptyList(),
                    twoStepLongPressFlicks = emptyList()
                )
            )
        )

        val importedKeys = KeyboardLayoutJsonImporter.parse(
            KeyboardLayoutJsonExporter.toJson(listOf(fullLayout))
        ).layoutsOrThrow().single().keysWithFlicks.map { it.key }

        assertEquals("Cut", importedKeys[0].action)
        assertEquals("Copy", importedKeys[0].doubleTapAction)
        assertEquals("EXCLUSIVE", importedKeys[0].doubleTapPolicy)
        assertEquals("MoveToCustomKeyboard:alternate", importedKeys[0].longPressAction)
        assertEquals("SelectAll", importedKeys[1].action)
    }

    @Test
    fun exportImport_ignoresActionShortcutsOnNormalCharacterKey() {
        val oldLongPressAction = "MoveToCustomKeyboard:alternate"
        val fullLayout = FullKeyboardLayout(
            layout = CustomKeyboardLayout(
                layoutId = 1,
                name = "Normal Key",
                columnCount = 1,
                rowCount = 1,
                stableId = "normal-key"
            ),
            keysWithFlicks = listOf(
                KeyWithFlicks(
                    key = KeyDefinition(
                        keyId = 1,
                        ownerLayoutId = 1,
                        label = "a",
                        row = 0,
                        column = 0,
                        keyType = KeyType.NORMAL,
                        isSpecialKey = false,
                        keyIdentifier = "a",
                        action = "Text:a",
                        longPressAction = oldLongPressAction,
                        doubleTapAction = "Copy",
                        doubleTapPolicy = "PROMOTE"
                    ),
                    flicks = emptyList(),
                    circularFlicks = emptyList(),
                    twoStepFlicks = emptyList(),
                    longPressFlicks = emptyList(),
                    twoStepLongPressFlicks = emptyList()
                )
            )
        )

        val exportedJson = JsonParser.parseString(KeyboardLayoutJsonExporter.toJson(listOf(fullLayout))).asJsonObject
        val exportedKey = exportedJson["layouts"].asJsonArray[0]
            .asJsonObject["keysWithFlicks"].asJsonArray[0]
            .asJsonObject["key"].asJsonObject

        assertFalse(exportedKey["doubleTapEnabled"].asBoolean)
        assertTrue(exportedKey["doubleTapAction"].isJsonNull)
        assertTrue(exportedKey["doubleTapPolicy"].isJsonNull)
        assertTrue(exportedKey["longPressAction"].isJsonNull)

        exportedKey.addProperty("longPressAction", oldLongPressAction)
        val importedKey = KeyboardLayoutJsonImporter.parse(exportedJson.toString())
            .layoutsOrThrow().single().keysWithFlicks.single().key

        assertEquals("Text:a", importedKey.action)
        assertNull(importedKey.doubleTapAction)
        assertNull(importedKey.doubleTapPolicy)
        assertNull(importedKey.longPressAction)
    }

    @Test
    fun import_nonShiftSpecialKeyForcesExclusivePolicy() {
        val json = """
            {
              "schemaVersion": 3,
              "layouts": [
                {
                  "layout": {
                    "name": "Special Key",
                    "columnCount": 1,
                    "rowCount": 1,
                    "stableId": "special-key"
                  },
                  "keysWithFlicks": [
                    {
                      "key": {
                        "keyIdentifier": "select",
                        "label": "Select",
                        "row": 0,
                        "column": 0,
                        "keyType": "NORMAL",
                        "isSpecialKey": true,
                        "action": "SelectAll",
                        "doubleTapEnabled": true,
                        "doubleTapAction": "Copy",
                        "doubleTapPolicy": "PROMOTE"
                      }
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val key = KeyboardLayoutJsonImporter.parse(json)
            .layoutsOrThrow().single().keysWithFlicks.single().key

        assertEquals("Copy", key.doubleTapAction)
        assertEquals("EXCLUSIVE", key.doubleTapPolicy)
    }

    @Test
    fun exporter_withBlankLayoutName_writesFallbackName() {
        val exported = KeyboardLayoutJsonExporter.toJson(
            listOf(
                FullKeyboardLayout(
                    layout = CustomKeyboardLayout(
                        layoutId = 42,
                        name = "",
                        columnCount = 5,
                        rowCount = 4,
                        stableId = "stable-blank-export"
                    ),
                    keysWithFlicks = emptyList(),
                    spacers = emptyList()
                )
            )
        )

        assertFalse(exported.contains("\"name\":\"\""))

        val root = JsonParser.parseString(exported).asJsonObject
        val exportedName = root["layouts"].asJsonArray[0]
            .asJsonObject["layout"].asJsonObject["name"].asString
        assertEquals("Keyboard 42", exportedName)

        val importedLayout = parseSuccessLayouts(exported).single()
        assertTrue(importedLayout.layout.name.isNotBlank())
        assertEquals("Keyboard 42", importedLayout.layout.name)
    }

    @Test
    fun import_versionedBackupShapeWithBlankName_preservesKeysFlicksAndSpacers() {
        val result = KeyboardLayoutJsonImporter.parse(versionedBackupWithLayoutName("\"name\": \"\""))
        val success = result as KeyboardLayoutImportResult.Success
        val layout = success.layouts.single()

        assertEquals("Imported Keyboard 1", layout.layout.name)
        assertEquals(1, layout.keysWithFlicks.size)
        assertEquals("key-a", layout.keysWithFlicks.single().key.keyIdentifier)
        assertEquals("A", layout.keysWithFlicks.single().key.label)
        assertEquals(1, layout.keysWithFlicks.single().flicks.size)
        assertEquals("ok", layout.keysWithFlicks.single().flicks.single().actionValue)
        assertEquals(1, layout.spacers.size)
        assertEquals("spacer-a", layout.spacers.single().itemIdentifier)
        assertTrue(success.warnings.any { it is KeyboardLayoutImportWarning.MissingLayoutNameGenerated })
    }

    @Test
    fun exportImport_blankLayoutName_roundTripsWithNonBlankName() {
        val exported = KeyboardLayoutJsonExporter.toJson(
            listOf(
                FullKeyboardLayout(
                    layout = CustomKeyboardLayout(
                        layoutId = 7,
                        name = "   ",
                        columnCount = 1,
                        rowCount = 1,
                        stableId = "stable-round-trip"
                    ),
                    keysWithFlicks = listOf(
                        KeyWithFlicks(
                            key = KeyDefinition(
                                keyId = 70,
                                ownerLayoutId = 7,
                                label = "A",
                                row = 0,
                                column = 0,
                                keyType = KeyType.NORMAL,
                                keyIdentifier = "key-round-trip"
                            ),
                            flicks = listOf(
                                FlickMapping(
                                    ownerKeyId = 70,
                                    stateIndex = 0,
                                    flickDirection = FlickDirection.TAP,
                                    actionType = "INPUT_TEXT",
                                    actionValue = "A"
                                )
                            ),
                            circularFlicks = emptyList(),
                            twoStepFlicks = emptyList(),
                            longPressFlicks = emptyList(),
                            twoStepLongPressFlicks = emptyList()
                        )
                    ),
                    spacers = listOf(
                        SpacerDefinition(
                            spacerId = 8,
                            ownerLayoutId = 7,
                            itemIdentifier = "spacer-round-trip",
                            rowUnits = 0,
                            columnUnits = 0,
                            rowSpanUnits = 1,
                            columnSpanUnits = 1
                        )
                    )
                )
            )
        )

        val imported = parseSuccessLayouts(exported).single()

        assertEquals("Keyboard 7", imported.layout.name)
        assertEquals("key-round-trip", imported.keysWithFlicks.single().key.keyIdentifier)
        assertEquals("A", imported.keysWithFlicks.single().flicks.single().actionValue)
        assertEquals("spacer-round-trip", imported.spacers.single().itemIdentifier)
    }

    // -----------------------------
    // F. blank / 不正 JSON でも crash しない
    // -----------------------------
    @Test
    fun parse_blankString_returnsEmptyInputFailure() {
        assertTrue(KeyboardLayoutJsonImporter.parse("") is KeyboardLayoutImportResult.Failure)
        assertTrue(KeyboardLayoutJsonImporter.parse("   ") is KeyboardLayoutImportResult.Failure)
    }

    @Test
    fun parse_invalidJson_returnsInvalidJsonFailure() {
        val result = KeyboardLayoutJsonImporter.parse("{")
        assertTrue(result is KeyboardLayoutImportResult.Failure)
        assertTrue((result as KeyboardLayoutImportResult.Failure).error is KeyboardLayoutImportError.MalformedJson)
    }

    @Test
    fun parse_schemaVersion1_withMissingLayouts_returnsUnsupportedFormat() {
        val json = """{ "schemaVersion": 1 }"""
        val result = KeyboardLayoutJsonImporter.parse(json)
        assertTrue(result is KeyboardLayoutImportResult.Failure)
        assertEquals(
            KeyboardLayoutImportError.UnsupportedFormat,
            (result as KeyboardLayoutImportResult.Failure).error
        )
    }

    @Test
    fun parse_missingUsageMode_defaultsToNormal() {
        val result = parseSuccessLayouts("[$minimalLayoutJson]")

        assertEquals(KeyboardLayoutUsageMode.Normal, result.single().layout.usageMode)
    }

    @Test
    fun parse_numberUsageMode_isPreserved() {
        val json = """
            [
              {
                "layout": {
                  "layoutId": 1,
                  "name": "NumberKeyboard",
                  "columnCount": 5,
                  "rowCount": 4,
                  "usageMode": "Number"
                },
                "keysWithFlicks": []
              }
            ]
        """.trimIndent()

        val result = parseSuccessLayouts(json)

        assertEquals(KeyboardLayoutUsageMode.Number, result.single().layout.usageMode)
    }

    @Test
    fun exportImport_numberUsageMode_roundTrips() {
        val exported = KeyboardLayoutJsonExporter.toJson(
            listOf(
                FullKeyboardLayout(
                    layout = CustomKeyboardLayout(
                        layoutId = 10,
                        name = "Number Export",
                        columnCount = 5,
                        rowCount = 4,
                        stableId = "stable-number",
                        usageMode = KeyboardLayoutUsageMode.Number
                    ),
                    keysWithFlicks = emptyList(),
                    spacers = emptyList()
                )
            )
        )

        val result = parseSuccessLayouts(exported)

        assertEquals(KeyboardLayoutUsageMode.Number, result.single().layout.usageMode)
    }

    @Test
    fun parse_unknownUsageMode_fallsBackToNormal() {
        val json = """
            [
              {
                "layout": {
                  "layoutId": 1,
                  "name": "UnknownUsage",
                  "columnCount": 5,
                  "rowCount": 4,
                  "usageMode": "Calculator"
                },
                "keysWithFlicks": []
              }
            ]
        """.trimIndent()

        val result = parseSuccessLayouts(json)

        assertEquals(KeyboardLayoutUsageMode.Normal, result.single().layout.usageMode)
    }

    // -----------------------------
    // G. 旧形式 -> 正規化 round-trip 的に Repository 渡せるか
    // -----------------------------
    @Test
    fun parse_legacyArrayWithoutSpacers_producesNonNullSpacersForRepository() {
        val json = "[$minimalLayoutJson]"

        val result = parseSuccessLayouts(json)

        // Repository 側で spacers.map { ... } が呼ばれても落ちないことを保証するため、
        // 必ず non-null List<SpacerDefinition> が入っていることを確認する。
        val spacers = result.single().spacers
        // map() を呼べる = non-null
        spacers.map { it.itemIdentifier }
    }

    @Test
    fun backupImporter_sharedPreferencesXmlWrapper_extractsEscapedJsonPayload() {
        val escapedJson = "[$minimalLayoutJson]"
            .replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("'", "&apos;")
        val xml = """
            <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <map>
                <string name="keyboard_layouts_backup">$escapedJson</string>
            </map>
        """.trimIndent()

        val result = KeyboardLayoutBackupImporter.importText(xml)

        val layouts = result.layoutsOrThrow()
        assertEquals(1, layouts.size)
        assertEquals("TestKeyboard", layouts.single().layout.name)
    }

    @Test
    fun backupImporter_xmlWithMultipleStrings_prefersKnownKey() {
        val unrelatedLayout = minimalLayoutJson.replace("TestKeyboard", "WrongKeyboard")
        val xml = """
            <map>
                <string name="other">[$unrelatedLayout]</string>
                <string name="keyboard_layouts_backup">[$minimalLayoutJson]</string>
            </map>
        """.trimIndent()

        val result = KeyboardLayoutBackupImporter.importText(xml)

        assertEquals("TestKeyboard", result.layoutsOrThrow().single().layout.name)
    }

    @Test
    fun backupImporter_xmlWithoutKnownKey_usesLayoutLikeJsonString() {
        val xml = """
            <map>
                <string name="some_legacy_name">[$minimalLayoutJson]</string>
            </map>
        """.trimIndent()

        val result = KeyboardLayoutBackupImporter.importText(xml)

        assertEquals("TestKeyboard", result.layoutsOrThrow().single().layout.name)
    }

    @Test
    fun backupImporter_xmlWithoutPayload_returnsNoLayoutPayloadFound() {
        val result = KeyboardLayoutBackupImporter.importText(
            """<map><string name="not_keyboard">{"hello":"world"}</string></map>"""
        )

        assertFailure(result, KeyboardLayoutImportError.NoLayoutPayloadFound)
    }

    @Test
    fun backupImporter_invalidXml_returnsInvalidXml() {
        val result = KeyboardLayoutBackupImporter.importText("""<map><string name="keyboard_layouts_backup">[]""")

        assertTrue(result is KeyboardLayoutImportResult.Failure)
        assertTrue((result as KeyboardLayoutImportResult.Failure).error is KeyboardLayoutImportError.InvalidXml)
    }

    @Test
    fun backupImporter_unsupportedPlainText_returnsUnsupportedFormat() {
        assertFailure(
            KeyboardLayoutBackupImporter.importText("this is not json"),
            KeyboardLayoutImportError.UnsupportedFormat
        )
    }

    @Test
    fun backupImporter_emptyInput_returnsEmptyInput() {
        assertFailure(
            KeyboardLayoutBackupImporter.importText("\uFEFF\u0000   "),
            KeyboardLayoutImportError.EmptyInput
        )
    }

    @Test
    fun normalize_missingSpacersAndKeyIdentifier_generatesWarningsAndIds() {
        val json = """
            [
              {
                "layout": {
                    "layoutId": 14,
                    "name": "TestKeyboard",
                    "columnCount": 0,
                    "rowCount": 0,
                    "isRomaji": false,
                    "createdAt": 0
                },
                "keysWithFlicks": [
                  {
                    "key": {
                      "keyId": 90,
                      "ownerLayoutId": 14,
                      "label": "A",
                      "row": 0,
                      "column": 0,
                      "rowSpan": 1,
                      "colSpan": 1,
                      "keyType": "NORMAL",
                      "isSpecialKey": false,
                      "drawableResId": null,
                      "action": null
                    },
                    "flicks": []
                  }
                ]
              }
            ]
        """.trimIndent()

        val result = KeyboardLayoutBackupImporter.importText(json)
        val success = result as KeyboardLayoutImportResult.Success

        val layout = success.layouts.single()
        assertEquals(1, layout.layout.rowCount)
        assertEquals(1, layout.layout.columnCount)
        assertEquals(0L, layout.layout.layoutId)
        assertEquals(0L, layout.keysWithFlicks.single().key.keyId)
        assertEquals(0L, layout.keysWithFlicks.single().key.ownerLayoutId)
        assertFalse(layout.keysWithFlicks.single().key.keyIdentifier.isBlank())
        assertTrue(success.warnings.any { it is KeyboardLayoutImportWarning.MissingSpacerListTreatedAsEmpty })
        assertTrue(success.warnings.any { it is KeyboardLayoutImportWarning.MissingKeyIdentifierGenerated })
        assertTrue(success.warnings.any { it is KeyboardLayoutImportWarning.MissingLayoutIdentifierGenerated })
        assertTrue(success.warnings.any { it is KeyboardLayoutImportWarning.InvalidRowColumnCorrected })
    }

    @Test
    fun normalize_invalidSpan_isCorrectedWithWarning() {
        val json = """
            [
              {
                "layout": {
                    "layoutId": 14,
                    "name": "TestKeyboard",
                    "columnCount": 1,
                    "rowCount": 1,
                    "isRomaji": false,
                    "stableId": "stable-1"
                },
                "keysWithFlicks": [
                  {
                    "key": {
                      "keyId": 90,
                      "ownerLayoutId": 14,
                      "label": "A",
                      "row": 0,
                      "column": 0,
                      "rowSpan": 0,
                      "colSpan": -2,
                      "keyType": "NORMAL",
                      "isSpecialKey": false,
                      "drawableResId": null,
                      "keyIdentifier": "key-1",
                      "action": null
                    },
                    "flicks": []
                  }
                ],
                "spacers": []
              }
            ]
        """.trimIndent()

        val result = KeyboardLayoutBackupImporter.importText(json) as KeyboardLayoutImportResult.PartialSuccess

        assertEquals(1, result.layouts.size)
        assertEquals(emptyList<Any>(), result.layouts.single().keysWithFlicks)
        assertTrue(result.errors.any { it is KeyboardLayoutImportError.InvalidKeyPlacement })
    }

    @Test
    fun parse_legacyBackup_preservesActionsAndDirectionsAndEmptyFlicks() {
        val json = """
            [
              {
                "layout": {
                    "layoutId": 14,
                    "name": "ActionKeyboard",
                    "columnCount": 4,
                    "rowCount": 2,
                    "isRomaji": false,
                    "stableId": "stable-1"
                },
                "keysWithFlicks": [
                  {
                    "key": {
                      "keyId": 1,
                      "ownerLayoutId": 14,
                      "label": "",
                      "row": 0,
                      "column": 0,
                      "rowSpan": 1,
                      "colSpan": 1,
                      "keyType": "PETAL_FLICK",
                      "isSpecialKey": true,
                      "drawableResId": null,
                      "keyIdentifier": "left",
                      "action": "MoveCursorLeft"
                    },
                    "flicks": [
                      { "ownerKeyId": 1, "stateIndex": 0, "flickDirection": "TAP", "actionType": "DELETE", "actionValue": null },
                      { "ownerKeyId": 1, "stateIndex": 0, "flickDirection": "UP", "actionType": "MOVE_CURSOR_RIGHT", "actionValue": null },
                      { "ownerKeyId": 1, "stateIndex": 0, "flickDirection": "UP_LEFT_FAR", "actionType": "SWITCH_TO_NEXT_IME", "actionValue": null }
                    ]
                  },
                  {
                    "key": {
                      "keyId": 2,
                      "ownerLayoutId": 14,
                      "label": "",
                      "row": 0,
                      "column": 1,
                      "rowSpan": 1,
                      "colSpan": 1,
                      "keyType": "NORMAL",
                      "isSpecialKey": true,
                      "drawableResId": null,
                      "keyIdentifier": "right",
                      "action": "MoveCursorRight"
                    },
                    "flicks": []
                  }
                ]
              }
            ]
        """.trimIndent()

        val layout = KeyboardLayoutBackupImporter.importText(json).layoutsOrThrow().single()

        assertEquals(2, layout.keysWithFlicks.size)
        assertEquals("MoveCursorLeft", layout.keysWithFlicks[0].key.action)
        assertEquals("MoveCursorRight", layout.keysWithFlicks[1].key.action)
        assertEquals(emptyList<Any>(), layout.keysWithFlicks[1].flicks)
        assertEquals("TAP", layout.keysWithFlicks[0].flicks[0].flickDirection.name)
        assertEquals("UP", layout.keysWithFlicks[0].flicks[1].flickDirection.name)
        assertEquals("UP_LEFT_FAR", layout.keysWithFlicks[0].flicks[2].flickDirection.name)
        assertEquals("DELETE", layout.keysWithFlicks[0].flicks[0].actionType)
        assertEquals("MOVE_CURSOR_RIGHT", layout.keysWithFlicks[0].flicks[1].actionType)
        assertEquals("SWITCH_TO_NEXT_IME", layout.keysWithFlicks[0].flicks[2].actionType)
    }

    @Test
    fun parse_legacyResource_normalizesKeyAndFlicks() {
        val result = KeyboardLayoutBackupImporter.importText(
            resourceText("custom_keyboard/legacy_keyboard_layouts_backup_v0.json")
        )

        val layout = result.layoutsOrThrow().single()
        assertEquals("メールとか", layout.layout.name)
        assertEquals(1, layout.keysWithFlicks.size)
        assertEquals(" メール", layout.keysWithFlicks.single().key.label)
        assertEquals(1, layout.keysWithFlicks.single().flicks.size)
        assertEquals("example@example.com", layout.keysWithFlicks.single().flicks.single().actionValue)
        assertEquals(emptyList<Any>(), layout.spacers)
    }

    @Test
    fun parse_v1Resource_withSpacers_importsSpacer() {
        val result = KeyboardLayoutBackupImporter.importText(
            resourceText("custom_keyboard/keyboard_layouts_backup_v1_with_spacers.json")
        )

        val layout = result.layoutsOrThrow().single()
        assertEquals(1, layout.spacers.size)
        assertEquals("spacer-1", layout.spacers.single().itemIdentifier)
    }

    @Test
    fun parse_unknownFields_areIgnored() {
        val result = KeyboardLayoutBackupImporter.importText(
            resourceText("custom_keyboard/keyboard_layouts_backup_v1.json")
        )

        assertEquals("V1 Keyboard", result.layoutsOrThrow().single().layout.name)
    }

    @Test
    fun parse_missingLayout_isSkippedWithStructuredError() {
        val json = """
            [
              { "keysWithFlicks": [] },
              $minimalLayoutJson
            ]
        """.trimIndent()

        val result = KeyboardLayoutBackupImporter.importText(json) as KeyboardLayoutImportResult.PartialSuccess

        assertEquals(1, result.layouts.size)
        assertTrue(result.errors.any { it is KeyboardLayoutImportError.MissingLayout })
    }

    @Test
    fun parse_missingKeyItem_keepsLayoutAndReportsMissingKeys() {
        val json = """
            [
              {
                "layout": {
                  "layoutId": 1,
                  "name": "MissingKey",
                  "columnCount": 2,
                  "rowCount": 1
                },
                "keysWithFlicks": [ { "flicks": [] } ]
              }
            ]
        """.trimIndent()

        val result = KeyboardLayoutBackupImporter.importText(json) as KeyboardLayoutImportResult.PartialSuccess

        assertEquals(1, result.layouts.size)
        assertEquals(emptyList<Any>(), result.layouts.single().keysWithFlicks)
        assertTrue(result.errors.any { it is KeyboardLayoutImportError.MissingKeys })
    }

    @Test
    fun parse_brokenOwnerKeyId_skipsOnlyBrokenFlick() {
        val json = """
            [
              {
                "layout": {
                  "layoutId": 14,
                  "name": "BrokenFlickOwner",
                  "columnCount": 2,
                  "rowCount": 1
                },
                "keysWithFlicks": [
                  {
                    "key": {
                      "keyId": 10,
                      "ownerLayoutId": 14,
                      "label": "A",
                      "row": 0,
                      "column": 0,
                      "rowSpan": 1,
                      "colSpan": 1,
                      "keyType": "NORMAL",
                      "keyIdentifier": "key-a"
                    },
                    "flicks": [
                      { "ownerKeyId": 10, "stateIndex": 0, "flickDirection": "TAP", "actionType": "INPUT_TEXT", "actionValue": "ok" },
                      { "ownerKeyId": 999, "stateIndex": 0, "flickDirection": "UP", "actionType": "INPUT_TEXT", "actionValue": "ng" }
                    ]
                  }
                ]
              }
            ]
        """.trimIndent()

        val result = KeyboardLayoutBackupImporter.importText(json) as KeyboardLayoutImportResult.PartialSuccess
        val key = result.layouts.single().keysWithFlicks.single()

        assertEquals(1, key.flicks.size)
        assertEquals("ok", key.flicks.single().actionValue)
        assertTrue(result.errors.any { it is KeyboardLayoutImportError.BrokenOwnerReference })
    }

    @Test
    fun parse_invalidMixedBackup_importsValidLayoutAndReportsErrors() {
        val result = KeyboardLayoutBackupImporter.importText(
            resourceText("custom_keyboard/invalid_mixed_backup.json")
        ) as KeyboardLayoutImportResult.PartialSuccess

        assertEquals(1, result.layouts.size)
        assertEquals("Valid Mixed", result.layouts.single().layout.name)
        assertTrue(result.errors.any { it is KeyboardLayoutImportError.MissingLayout })
        assertTrue(result.errors.any { it is KeyboardLayoutImportError.InvalidKeyPlacement })
    }

    @Test
    fun importExportDtos_pinEveryFieldWithSerializedName() {
        val dtoClasses = listOf(
            KeyboardLayoutExportFileDto::class.java,
            KeyboardLayoutExportDto::class.java,
            KeyboardLayoutDto::class.java,
            KeyWithFlicksExportDto::class.java,
            KeyDefinitionDto::class.java,
            FlickMappingDto::class.java,
            CircularFlickMappingDto::class.java,
            TwoStepFlickMappingDto::class.java,
            LongPressFlickMappingDto::class.java,
            TwoStepLongPressMappingDto::class.java,
            SpacerDefinitionDto::class.java
        )

        dtoClasses.forEach { clazz ->
            clazz.declaredFields
                .filterNot { it.name.startsWith("\$") }
                .forEach { field ->
                    assertNotNull(
                        "${clazz.simpleName}.${field.name} must have @SerializedName",
                        field.getAnnotation(SerializedName::class.java)
                    )
                }
        }
    }

    private fun parseSuccessLayouts(json: String): List<ImportableKeyboardLayout> {
        return KeyboardLayoutJsonImporter.parse(json).layoutsOrThrow()
    }

    private fun versionedBackupWithLayoutName(layoutNameProperty: String): String {
        return """
            {
              "schemaVersion": ${KeyboardLayoutJsonImporter.LATEST_SCHEMA_VERSION},
              "layouts": [
                {
                  "layout": {
                    "layoutId": 14,
                    $layoutNameProperty,
                    "columnCount": 1,
                    "rowCount": 1,
                    "isRomaji": false,
                    "isDirectMode": false,
                    "createdAt": 123,
                    "sortOrder": 0,
                    "stableId": "stable-blank-name"
                  },
                  "keysWithFlicks": [
                    {
                      "key": {
                        "keyId": 90,
                        "ownerLayoutId": 14,
                        "label": "A",
                        "row": 0,
                        "column": 0,
                        "rowSpan": 1,
                        "colSpan": 1,
                        "keyType": "NORMAL",
                        "isSpecialKey": false,
                        "drawableResId": null,
                        "keyIdentifier": "key-a",
                        "action": null
                      },
                      "flicks": [
                        {
                          "ownerKeyId": 90,
                          "stateIndex": 0,
                          "flickDirection": "TAP",
                          "actionType": "INPUT_TEXT",
                          "actionValue": "ok"
                        }
                      ],
                      "circularFlicks": [],
                      "twoStepFlicks": [],
                      "longPressFlicks": [],
                      "twoStepLongPressFlicks": []
                    }
                  ],
                  "spacers": [
                    {
                      "spacerId": 3,
                      "ownerLayoutId": 14,
                      "itemIdentifier": "spacer-a",
                      "rowUnits": 0,
                      "columnUnits": 0,
                      "rowSpanUnits": 1,
                      "columnSpanUnits": 1,
                      "sortOrder": 0
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
    }

    private fun legacyLayoutWithoutNameJson(): String {
        return """
            {
              "layout": {
                "layoutId": 1,
                "columnCount": 1,
                "rowCount": 1,
                "stableId": "stable-legacy-missing-name"
              },
              "keysWithFlicks": [
                {
                  "key": {
                    "keyId": 1,
                    "ownerLayoutId": 1,
                    "label": "A",
                    "row": 0,
                    "column": 0,
                    "rowSpan": 1,
                    "colSpan": 1,
                    "keyType": "NORMAL",
                    "keyIdentifier": "legacy-key"
                  },
                  "flicks": []
                }
              ],
              "spacers": []
            }
        """.trimIndent()
    }

    @Test
    fun parse_withDrawableResourceNameIcon_keepsIconOverride() {
        val json = """
            {
              "schemaVersion": 2,
              "layouts": [
                {
                  "layout": {
                    "layoutId": 1,
                    "name": "Icons",
                    "columnCount": 1,
                    "rowCount": 1,
                    "stableId": "stable-icons"
                  },
                  "keysWithFlicks": [
                    {
                      "key": {
                        "keyId": 1,
                        "ownerLayoutId": 1,
                        "label": "",
                        "row": 0,
                        "column": 0,
                        "rowSpan": 1,
                        "colSpan": 1,
                        "keyType": "NORMAL",
                        "isSpecialKey": true,
                        "keyIdentifier": "special",
                        "action": "Delete",
                        "iconType": "DRAWABLE_RESOURCE_NAME",
                        "iconValue": "keyboard_24px"
                      },
                      "flicks": []
                    }
                  ],
                  "spacers": []
                }
              ]
            }
        """.trimIndent()

        val layout = KeyboardLayoutJsonImporter.parse(json).layoutsOrThrow().single()
        val key = layout.keysWithFlicks.single().key

        assertEquals("DRAWABLE_RESOURCE_NAME", key.iconType)
        assertEquals("keyboard_24px", key.iconValue)
        assertNull(key.longPressAction)
    }

    @Test
    fun parse_withMissingDrawableResourceNameIcon_warnsAndDropsIconOverride() {
        val json = """
            {
              "schemaVersion": 2,
              "layouts": [
                {
                  "layout": {
                    "layoutId": 1,
                    "name": "Icons",
                    "columnCount": 1,
                    "rowCount": 1,
                    "stableId": "stable-icons"
                  },
                  "keysWithFlicks": [
                    {
                      "key": {
                        "keyId": 1,
                        "ownerLayoutId": 1,
                        "label": "",
                        "row": 0,
                        "column": 0,
                        "rowSpan": 1,
                        "colSpan": 1,
                        "keyType": "NORMAL",
                        "isSpecialKey": true,
                        "keyIdentifier": "special",
                        "action": "Delete",
                        "iconType": "DRAWABLE_RESOURCE_NAME",
                        "iconValue": "missing_drawable"
                      },
                      "flicks": []
                    }
                  ],
                  "spacers": []
                }
              ]
            }
        """.trimIndent()

        val result = KeyboardLayoutJsonImporter.parse(json)
        val layout = result.layoutsOrThrow().single()
        val warnings = when (result) {
            is KeyboardLayoutImportResult.Success -> result.warnings
            is KeyboardLayoutImportResult.PartialSuccess -> result.warnings
            is KeyboardLayoutImportResult.Failure -> emptyList()
        }

        assertEquals(null, layout.keysWithFlicks.single().key.iconType)
        assertEquals(null, layout.keysWithFlicks.single().key.iconValue)
        assertTrue(warnings.any { it is KeyboardLayoutImportWarning.IconOverrideIgnored })
    }

    private fun KeyboardLayoutImportResult.layoutsOrThrow(): List<ImportableKeyboardLayout> {
        return when (this) {
            is KeyboardLayoutImportResult.Success -> layouts
            is KeyboardLayoutImportResult.PartialSuccess -> layouts
            is KeyboardLayoutImportResult.Failure -> error("Expected import success, got $error")
        }
    }

    private fun assertFailure(
        result: KeyboardLayoutImportResult,
        expectedError: KeyboardLayoutImportError
    ) {
        assertTrue(result is KeyboardLayoutImportResult.Failure)
        assertEquals(expectedError, (result as KeyboardLayoutImportResult.Failure).error)
    }

    private fun resourceText(path: String): String {
        return requireNotNull(javaClass.classLoader?.getResource(path)) {
            "missing test resource: $path"
        }.readText()
    }
}
