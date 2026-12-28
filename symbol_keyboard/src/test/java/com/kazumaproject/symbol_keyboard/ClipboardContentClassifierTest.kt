package com.kazumaproject.symbol_keyboard

import com.kazumaproject.core.data.clipboard.ClipboardItem
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipboardContentClassifierTest {

    @Test
    fun classifiesUrls() {
        assertEquals(
            ClipboardContentType.URL,
            ClipboardContentClassifier.classifyText("https://developer.android.com/jetpack"),
        )
        assertEquals(
            ClipboardContentType.URL,
            ClipboardContentClassifier.classifyText("  http://example.com/path?a=1&b=2  "),
        )
        assertEquals(
            ClipboardContentType.URL,
            ClipboardContentClassifier.classifyText("www.example.jp/docs"),
        )
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classifyText("https://example.com\nsecond line"),
        )
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classifyText("See https://example.com for details"),
        )
    }

    @Test
    fun classifiesEmails() {
        assertEquals(
            ClipboardContentType.EMAIL,
            ClipboardContentClassifier.classifyText("user.name+tag@example.co.jp"),
        )
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classifyText("contact: user@example.com"),
        )
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classifyText("user@localhost"),
        )
    }

    @Test
    fun classifiesPhonesAndRejectsDatesOrShortNumbers() {
        assertEquals(
            ClipboardContentType.PHONE,
            ClipboardContentClassifier.classifyText("090-1234-5678"),
        )
        assertEquals(
            ClipboardContentType.PHONE,
            ClipboardContentClassifier.classifyText("+81 (03) 1234 5678"),
        )
        assertEquals(
            ClipboardContentType.PHONE,
            ClipboardContentClassifier.classifyText("0312345678"),
        )
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classifyText("2026-12-28"),
        )
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classifyText("2026/12/28"),
        )
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classifyText("123456"),
        )
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classifyText("1234567890123456"),
        )
    }

    @Test
    fun classifiesCommands() {
        assertEquals(
            ClipboardContentType.COMMAND,
            ClipboardContentClassifier.classifyText("./gradlew :app:testFullStandardDebugUnitTest"),
        )
        assertEquals(
            ClipboardContentType.COMMAND,
            ClipboardContentClassifier.classifyText("git status -sb"),
        )
        assertEquals(
            ClipboardContentType.COMMAND,
            ClipboardContentClassifier.classifyText("adb shell dumpsys input_method"),
        )
        assertEquals(
            ClipboardContentType.COMMAND,
            ClipboardContentClassifier.classifyText("python3 script.py\n--flag"),
        )
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classifyText("Use git to track versions"),
        )
    }

    @Test
    fun classifiesPlainTextAndEmpty() {
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classifyText("いつもお世話になっております。"),
        )
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classifyText("   "),
        )
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classify(ClipboardItem.Empty),
        )
    }

    @Test
    fun classifiesPlainTextItem() {
        assertEquals(
            ClipboardContentType.TEXT,
            ClipboardContentClassifier.classify(ClipboardItem.Text(id = 1L, text = "15:00 デザイン定例")),
        )
    }
}
