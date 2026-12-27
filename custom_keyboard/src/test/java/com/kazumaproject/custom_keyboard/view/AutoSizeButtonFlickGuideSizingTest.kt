package com.kazumaproject.custom_keyboard.view

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.GridPlacement
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyItem
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.KeyboardLayoutOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutoSizeButtonFlickGuideSizingTest {

    @Test
    fun flexibleTenColumnQwertyKeysScaleFlickGuidesAcrossFullConfiguredRange() {
        val keyboard = createKeyboard()
        val layout = createFlexibleTenColumnQwertyFlickLayout()
        keyboard.applyKeySizing(
            keyWidthScalePercent = 160,
            keyHeightScalePercent = 160,
            iconScalePercent = 80,
            textSizeSp = 16f,
            specialKeyTextSizeSp = 12f
        )
        keyboard.setFlickGuideEnabled(enabled = true, allowMultiCharacterLabels = false)
        keyboard.setKeyboard(layout, origin = KeyboardLayoutOrigin.CUSTOM)
        layoutKeyboard(keyboard, widthDp = 360, heightDp = 240)

        val qButton = findButton(keyboard, "q")
        val observedPaintSizes = mutableListOf<Float>()
        val renderedBitmaps = mutableMapOf<Float, Bitmap>()

        for (sizeSp in listOf(6f, 9f, 12f, 16f)) {
            keyboard.setFlickGuideTextSizeSp(sizeSp)
            assertSame(
                "Updating guide text size should update existing key views in place",
                qButton,
                findButton(keyboard, "q")
            )
            val bitmap = drawButton(qButton)
            renderedBitmaps[sizeSp] = bitmap
            val guidePaint = ReflectionHelpers.getField<Paint>(qButton, "guidePaint")
            observedPaintSizes += guidePaint.textSize
            val expectedPx = spToPx(qButton, sizeSp)
            assertEquals(
                "Narrow 10-column QWERTY key must honor explicit ${sizeSp}sp guide size",
                expectedPx,
                guidePaint.textSize,
                0.1f
            )
        }

        for (i in 0 until observedPaintSizes.lastIndex) {
            assertTrue(
                "Guide paint size should strictly increase: $observedPaintSizes",
                observedPaintSizes[i] < observedPaintSizes[i + 1]
            )
        }
        assertTrue(
            "6sp and 16sp guide renders should visually differ",
            countDifferentPixels(renderedBitmaps.getValue(6f), renderedBitmaps.getValue(16f)) > 0
        )
    }

    @Test
    fun fourCharacterGuidesStayInsideNarrowKeysAtMaximumSize() {
        val keyboard = createKeyboard()
        val layout = createFlexibleTenColumnQwertyFlickLayout()
        val key = "flex_key_q"
        val guides = mapOf(
            FlickDirection.TAP to FlickAction.Input("q"),
            FlickDirection.UP to FlickAction.Input("ABCD"),
            FlickDirection.UP_LEFT_FAR to FlickAction.Input("LEFT"),
            FlickDirection.UP_RIGHT_FAR to FlickAction.Input("SIDE")
        )
        keyboard.setFlickGuideEnabled(true)
        keyboard.setFlickGuideTextSizeSp(16f)
        keyboard.setFlickGuideMaxCodePoints(4)
        keyboard.setKeyboard(
            layout.copy(flickKeyMaps = layout.flickKeyMaps + (key to listOf(guides))),
            origin = KeyboardLayoutOrigin.CUSTOM
        )
        layoutKeyboard(keyboard, widthDp = 360, heightDp = 240)

        val button = findButton(keyboard, "q")
        val bounds = mutableMapOf<String, ClosedFloatingPointRange<Float>>()
        val bitmap = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
        button.draw(object : Canvas(bitmap) {
            override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                super.drawText(text, x, y, paint)
                val halfWidth = paint.measureText(text) / 2f
                bounds[text] = (x - halfWidth)..(x + halfWidth)
            }
        })

        for (label in listOf("ABCD", "LEFT", "SIDE")) {
            val span = bounds.getValue(label)
            assertTrue(
                "$label drawn at $span on a ${button.width}px key",
                span.start >= button.paddingLeft && span.endInclusive <= button.width - button.paddingRight
            )
        }
        assertTrue(bounds.getValue("LEFT").endInclusive < bounds.getValue("SIDE").start)
    }

    @Test
    fun maxKeyWidthScaleAndCustomBorderDoNotLeaveDefaultButtonPadding() {
        val keyboard = createKeyboard()
        val layout = createFlexibleTenColumnQwertyFlickLayout()
        keyboard.applyKeyboardTheme(
            themeMode = "custom",
            currentNightMode = Configuration.UI_MODE_NIGHT_NO,
            isDynamicColorEnabled = false,
            customBgColor = Color.WHITE,
            customKeyColor = Color.LTGRAY,
            customSpecialKeyColor = Color.GRAY,
            customKeyTextColor = Color.BLACK,
            customSpecialKeyTextColor = Color.BLACK,
            liquidGlassEnable = false,
            customBorderEnable = true,
            customBorderColor = Color.DKGRAY,
            liquidGlassKeyAlphaEnable = 255,
            borderWidth = 2
        )
        keyboard.applyKeySizing(
            keyWidthScalePercent = 200,
            keyHeightScalePercent = 200,
            iconScalePercent = 80,
            textSizeSp = 16f,
            specialKeyTextSizeSp = 12f
        )
        keyboard.setFlickGuideEnabled(enabled = true, allowMultiCharacterLabels = false)
        keyboard.setFlickGuideTextSizeSp(14f)
        keyboard.setKeyboard(layout, origin = KeyboardLayoutOrigin.CUSTOM)
        layoutKeyboard(keyboard, widthDp = 360, heightDp = 240)

        val qButton = findButton(keyboard, "q")
        assertEquals(0, qButton.paddingLeft)
        assertEquals(0, qButton.paddingRight)
        assertTrue(
            "Available width must remain close to full key width without buttonStyle padding",
            qButton.width - qButton.paddingLeft - qButton.paddingRight >= dpToPx(qButton, 32)
        )

        drawButton(qButton)
        val guidePaint = ReflectionHelpers.getField<Paint>(qButton, "guidePaint")
        assertEquals(spToPx(qButton, 14f), guidePaint.textSize, 0.1f)
    }

    @Test
    fun unsetGuideSizeKeepsLegacyAutoRatioAndTinyKeysStayBounded() {
        val button = AutoSizeButton(themedContext())
        button.setDefaultTextSize(16f)
        val availableWidth = dpToPx(button, 32)
        val availableHeight = dpToPx(button, 54)

        val autoSize = button.resolveFlickGuideTextSizePx(availableWidth, availableHeight)
        assertEquals(availableWidth * 0.22f, autoSize, 0.01f)

        button.setFlickGuideTextSizeSp(16f)
        val tinyWidth = dpToPx(button, 14)
        val tinyHeight = dpToPx(button, 14)
        val boundedSize = button.resolveFlickGuideTextSizePx(tinyWidth, tinyHeight)
        assertTrue(
            "Tiny keys must still bound explicit guide text size safely",
            boundedSize <= tinyHeight * 0.48f + 0.01f
        )
    }

    @Test
    fun updatingGuideSizeAndReplacingKeyboardDoesNotRetainOldButtons() {
        val keyboard = createKeyboard()
        val layout = createFlexibleTenColumnQwertyFlickLayout()
        keyboard.setFlickGuideEnabled(enabled = true, allowMultiCharacterLabels = false)
        keyboard.setKeyboard(layout, origin = KeyboardLayoutOrigin.CUSTOM)
        keyboard.setFlickGuideTextSizeSp(15f)
        val oldButtonRef = java.lang.ref.WeakReference(findButton(keyboard, "q"))
        val canonicalMap = ReflectionHelpers.getField<java.util.IdentityHashMap<AutoSizeButton, *>>(
            keyboard,
            "canonicalGuideLabels"
        )
        assertEquals(10, canonicalMap.size)

        keyboard.setKeyboard(
            KeyboardLayout(keys = emptyList(), flickKeyMaps = emptyMap(), columnCount = 1, rowCount = 1),
            origin = KeyboardLayoutOrigin.CUSTOM
        )
        assertTrue("canonicalGuideLabels must clear when layout is replaced", canonicalMap.isEmpty())
        assertEquals(0, keyboard.childCount)
        assertTrue("oldButtonRef should no longer be attached to keyboard", oldButtonRef.get()?.parent == null)
    }

    private fun createKeyboard(): FlickKeyboardView = FlickKeyboardView(themedContext())

    private fun themedContext(): Context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext(),
        com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar
    )

    private fun createFlexibleTenColumnQwertyFlickLayout(): KeyboardLayout {
        val topRowLabels = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
        val items = mutableListOf<KeyItem>()
        val flickMaps = mutableMapOf<String, List<Map<FlickDirection, FlickAction>>>()
        topRowLabels.forEachIndexed { col, label ->
            val keyId = "flex_key_$label"
            val keyData = KeyData(
                label = label,
                row = 0,
                column = col,
                isFlickable = true,
                action = KeyAction.Text(label),
                keyId = keyId,
                keyType = KeyType.PETAL_FLICK
            )
            items += KeyItem(
                id = keyId,
                keyData = keyData,
                placement = GridPlacement(
                    rowUnits = 0,
                    columnUnits = col * 2,
                    rowSpanUnits = 2,
                    columnSpanUnits = 2
                )
            )
            flickMaps[keyId] = listOf(
                mapOf(
                    FlickDirection.TAP to FlickAction.Input(label),
                    FlickDirection.UP to FlickAction.Input("${col + 1}".take(1)),
                    FlickDirection.UP_LEFT_FAR to FlickAction.Input("!"),
                    FlickDirection.UP_RIGHT_FAR to FlickAction.Input("@"),
                    FlickDirection.DOWN to FlickAction.Input("#")
                )
            )
        }
        return KeyboardLayout(
            keys = items.map { it.keyData },
            flickKeyMaps = flickMaps,
            columnCount = 10,
            rowCount = 4,
            items = items,
            columnUnitCount = 20,
            rowUnitCount = 8,
            isFlexiblePlacementLayout = true
        )
    }

    private fun layoutKeyboard(view: FlickKeyboardView, widthDp: Int, heightDp: Int) {
        val widthPx = dpToPx(view, widthDp)
        val heightPx = dpToPx(view, heightDp)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, widthPx, heightPx)
    }

    private fun findButton(view: FlickKeyboardView, text: String): AutoSizeButton {
        for (i in 0 until view.childCount) {
            val button = view.getChildAt(i) as? AutoSizeButton ?: continue
            if (button.text.toString() == text) return button
        }
        error("Button '$text' not found")
    }

    private fun drawButton(button: AutoSizeButton): Bitmap {
        val bitmap = Bitmap.createBitmap(
            button.width.coerceAtLeast(1),
            button.height.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        button.draw(Canvas(bitmap))
        return bitmap
    }

    private fun countDifferentPixels(a: Bitmap, b: Bitmap): Int {
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        val pixelsA = IntArray(a.width * a.height)
        val pixelsB = IntArray(b.width * b.height)
        a.getPixels(pixelsA, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pixelsB, 0, b.width, 0, 0, b.width, b.height)
        return pixelsA.indices.count { pixelsA[it] != pixelsB[it] }
    }

    private fun dpToPx(view: View, dp: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        dp.toFloat(),
        view.resources.displayMetrics
    ).toInt()

    private fun spToPx(view: View, sp: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        sp,
        view.resources.displayMetrics
    )
}
