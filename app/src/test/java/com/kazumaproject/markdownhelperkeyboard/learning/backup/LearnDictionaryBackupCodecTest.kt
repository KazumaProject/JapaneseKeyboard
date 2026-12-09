package com.kazumaproject.markdownhelperkeyboard.learning.backup

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class LearnDictionaryBackupCodecTest {

    @Test
    fun v2EnvelopeRoundTripsWithExplicitFieldNamesAndTypedLearnEntities() {
        val now = 1_700_000_000_000L
        val umbrella = LearnEntity(
            input = "かさ",
            out = "傘",
            score = 2772,
            leftId = 1851,
            rightId = 1851,
            usageCount = 2,
            lastUsedAt = now,
            isPhrase = false,
            baseScore = 4500,
            explicitCount = 1,
            penaltyCount = 0,
            isManualScore = false,
            lastUsedEventSeq = 1L,
            id = 7,
        )

        val json = LearnDictionaryBackupCodec.encode(
            entries = listOf(umbrella),
            lastEventSeq = 10_000L,
        )
        val root = JsonParser.parseString(json).asJsonObject
        assertEquals(LearnDictionaryBackupCodec.FORMAT_VERSION, root.get("formatVersion").asInt)
        assertEquals(10_000L, root.get("lastEventSeq").asLong)
        assertTrue(root.get("entries").isJsonArray)
        assertEquals(1, root.getAsJsonArray("entries").size())

        val decoded = LearnDictionaryBackupCodec.decode(json)
        assertEquals(10_000L, decoded.lastEventSeq)
        assertEquals(1, decoded.entries.size)
        val restored = decoded.entries.single()
        assertEquals("かさ", restored.input)
        assertEquals("傘", restored.out)
        assertEquals(1L, restored.lastUsedEventSeq)
        assertEquals(null, restored.id)
        assertEquals(2, restored.usageCount)
        assertEquals(1, restored.explicitCount)
        assertEquals(4500, restored.baseScore)
    }

    @Test
    fun legacyArrayFormatStillDecodesAndInfersEventSeq() {
        val now = 1_700_000_000_000L
        val legacyJson = Gson().toJson(
            listOf(
                LearnEntity(
                    input = "かさ",
                    out = "傘",
                    usageCount = 2,
                    explicitCount = 1,
                    lastUsedAt = now,
                    lastUsedEventSeq = 1L,
                ),
                LearnEntity(
                    input = "さいしん",
                    out = "最新",
                    usageCount = 2,
                    explicitCount = 1,
                    lastUsedAt = now,
                    lastUsedEventSeq = 10_000L,
                ),
            ),
        )

        val decoded = LearnDictionaryBackupCodec.decode(legacyJson)
        assertEquals(10_000L, decoded.lastEventSeq)
        assertEquals(listOf("傘", "最新"), decoded.entries.map { it.out })
    }

    @Test
    fun rejectsOtherBackupFormatsAndMalformedEnvelopes() {
        val invalidPayloads = listOf(
            "" to "empty payload",
            "   " to "blank payload",
            """{"version":2,"rules":[]}""" to "N-gram rule backup",
            """{"formatVersion":99,"lastEventSeq":100,"entries":[]}""" to "unsupported formatVersion",
            """{"formatVersion":1,"lastEventSeq":100,"entries":[]}""" to "invalid older formatVersion",
            """{"formatVersion":"2","lastEventSeq":100,"entries":[]}""" to "string formatVersion",
            """{"formatVersion":2,"lastEventSeq":100}""" to "missing entries",
            """{"formatVersion":2,"lastEventSeq":100,"entries":{}}""" to "non-array entries",
            """{"formatVersion":2,"lastEventSeq":"100","entries":[]}""" to "string lastEventSeq",
            """{"formatVersion":2,"lastEventSeq":-1,"entries":[]}""" to "negative lastEventSeq",
            """{"formatVersion":2,"lastEventSeq":100,"entries":[{"yomi":"きょう","tango":"今日"}]}""" to "wrong entry schema inside envelope",
            """[{"yomi":"きょう","tango":"今日"}]""" to "NG word array backup",
        )
        for ((payload, label) in invalidPayloads) {
            try {
                LearnDictionaryBackupCodec.decode(payload)
                fail("Expected IllegalArgumentException for $label: $payload")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
        }
    }

    @Test
    fun proguardRulesKeepLearnEntityAndBackupCodec() {
        val proguardFile = listOf(
            File("proguard-rules.pro"),
            File("app/proguard-rules.pro"),
        ).first { it.isFile }
        val rules = proguardFile.readText()
        assertTrue(
            "Expected LearnEntity keep rule in proguard-rules.pro",
            rules.contains("-keep class com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity { *; }"),
        )
        assertTrue(
            "Expected learning.backup keep rule in proguard-rules.pro",
            rules.contains("-keep class com.kazumaproject.markdownhelperkeyboard.learning.backup.** { *; }"),
        )
    }
}
