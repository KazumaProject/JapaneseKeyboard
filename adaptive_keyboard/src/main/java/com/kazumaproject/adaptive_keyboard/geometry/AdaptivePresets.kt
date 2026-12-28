package com.kazumaproject.adaptive_keyboard.geometry

import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickDirection
import com.kazumaproject.adaptive_keyboard.model.AdaptiveFlickVectors
import com.kazumaproject.adaptive_keyboard.model.AdaptiveGripTag
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeyRole
import com.kazumaproject.adaptive_keyboard.model.AdaptiveKeySpec
import com.kazumaproject.adaptive_keyboard.model.AdaptiveLayoutKind
import com.kazumaproject.adaptive_keyboard.model.AdaptiveProfile
import com.kazumaproject.adaptive_keyboard.model.AdaptiveVector2
import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.qwerty.QWERTYKey
import com.kazumaproject.core.domain.state.InputMode
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

data class TenKeyFlickChars(
    val tap: Char,
    val left: Char?,
    val top: Char?,
    val right: Char?,
    val bottom: Char?,
) {
    fun charFor(direction: AdaptiveFlickDirection): Char? = when (direction) {
        AdaptiveFlickDirection.TAP -> tap
        AdaptiveFlickDirection.LEFT -> left
        AdaptiveFlickDirection.TOP -> top
        AdaptiveFlickDirection.RIGHT -> right
        AdaptiveFlickDirection.BOTTOM -> bottom
    }

    fun availableDirections(): List<AdaptiveFlickDirection> = buildList {
        if (left != null) add(AdaptiveFlickDirection.LEFT)
        if (top != null) add(AdaptiveFlickDirection.TOP)
        if (right != null) add(AdaptiveFlickDirection.RIGHT)
        if (bottom != null) add(AdaptiveFlickDirection.BOTTOM)
    }
}

object AdaptivePresets {

    const val KEY_ID_PREV = "prev"
    const val KEY_ID_CURSOR_LEFT = "cur_l"
    const val KEY_ID_CURSOR_RIGHT = "cur_r"
    const val KEY_ID_GLOBE = "globe"
    const val KEY_ID_DELETE = "del"
    const val KEY_ID_SPACE = "space"
    const val KEY_ID_ENTER = "enter"
    const val KEY_ID_SHIFT = "shift"
    const val KEY_ID_MODE = "mode"
    const val KEY_ID_SYM = "sym"
    const val KEY_ID_NUMBER = "number"
    internal const val TWO_STATE_KEY_OFFSET_X = 0.05f // quarter of a 12-key column
    const val KEY_ID_DAKUTEN = "mod"
    const val KEY_ID_PUNC = "punc"
    const val KEY_ID_TOUTEN = "touten"
    const val KEY_ID_KUTEN = "kuten"

    val TENKEY_KANA_MAP: Map<String, TenKeyFlickChars> = mapOf(
        "a" to TenKeyFlickChars('あ', 'い', 'う', 'え', 'お'),
        "ka" to TenKeyFlickChars('か', 'き', 'く', 'け', 'こ'),
        "sa" to TenKeyFlickChars('さ', 'し', 'す', 'せ', 'そ'),
        "ta" to TenKeyFlickChars('た', 'ち', 'つ', 'て', 'と'),
        "na" to TenKeyFlickChars('な', 'に', 'ぬ', 'ね', 'の'),
        "ha" to TenKeyFlickChars('は', 'ひ', 'ふ', 'へ', 'ほ'),
        "ma" to TenKeyFlickChars('ま', 'み', 'む', 'め', 'も'),
        "ya" to TenKeyFlickChars('や', '「', 'ゆ', '」', 'よ'),
        "ra" to TenKeyFlickChars('ら', 'り', 'る', 'れ', 'ろ'),
        "wa" to TenKeyFlickChars('わ', 'を', 'ん', 'ー', null),
        "punc" to TenKeyFlickChars('、', '。', '？', '！', null),
    )

    val TENKEY_ENGLISH_MAP: Map<String, TenKeyFlickChars> = mapOf(
        "a" to TenKeyFlickChars('@', '#', '/', '&', '_'),
        "ka" to TenKeyFlickChars('a', 'b', 'c', null, null),
        "sa" to TenKeyFlickChars('d', 'e', 'f', null, null),
        "ta" to TenKeyFlickChars('g', 'h', 'i', null, null),
        "na" to TenKeyFlickChars('j', 'k', 'l', null, null),
        "ha" to TenKeyFlickChars('m', 'n', 'o', null, null),
        "ma" to TenKeyFlickChars('p', 'q', 'r', 's', null),
        "ya" to TenKeyFlickChars('t', 'u', 'v', null, null),
        "ra" to TenKeyFlickChars('w', 'x', 'y', 'z', null),
        "wa" to TenKeyFlickChars('\'', '"', ':', ';', null),
        "punc" to TenKeyFlickChars('.', ',', '?', '!', null),
    )

    val TENKEY_NUMBER_MAP: Map<String, TenKeyFlickChars> = mapOf(
        "a" to TenKeyFlickChars('1', '☆', '♪', '→', null),
        "ka" to TenKeyFlickChars('2', '¥', '$', '€', null),
        "sa" to TenKeyFlickChars('3', '%', '°', '#', null),
        "ta" to TenKeyFlickChars('4', '○', '*', '・', null),
        "na" to TenKeyFlickChars('5', '+', '×', '÷', '='),
        "ha" to TenKeyFlickChars('6', '<', '=', '>', null),
        "ma" to TenKeyFlickChars('7', '「', '」', ':', ';'),
        "ya" to TenKeyFlickChars('8', '〒', '々', '〆', null),
        "ra" to TenKeyFlickChars('9', '^', '|', '\\', null),
        KEY_ID_DAKUTEN to TenKeyFlickChars('(', ')', '[', ']', null),
        "wa" to TenKeyFlickChars('0', '〜', '…', '-', null),
        "punc" to TenKeyFlickChars('.', ',', '?', '!', null),
    )

    fun tenkeyFlickMap(mode: InputMode): Map<String, TenKeyFlickChars> = when (mode) {
        InputMode.ModeJapanese -> TENKEY_KANA_MAP
        InputMode.ModeEnglish -> TENKEY_ENGLISH_MAP
        InputMode.ModeNumber -> TENKEY_NUMBER_MAP
    }

    fun tenkeyCoreKeyForId(id: String): Key = when (id) {
        "a" -> Key.KeyA
        "ka" -> Key.KeyKA
        "sa" -> Key.KeySA
        "ta" -> Key.KeyTA
        "na" -> Key.KeyNA
        "ha" -> Key.KeyHA
        "ma" -> Key.KeyMA
        "ya" -> Key.KeyYA
        "ra" -> Key.KeyRA
        "mod" -> Key.KeyDakutenSmall
        "wa" -> Key.KeyWA
        "punc" -> Key.KeyKutouten
        "prev" -> Key.SideKeyPreviousChar
        "cur_l" -> Key.SideKeyCursorLeft
        "cur_r" -> Key.SideKeyCursorRight
        KEY_ID_SYM -> Key.SideKeySymbol
        KEY_ID_NUMBER -> Key.SideKeyNumberMode
        "mode" -> Key.SideKeyInputMode
        "globe" -> Key.SideKeyImeSwitch
        "del" -> Key.SideKeyDelete
        "space" -> Key.SideKeySpace
        "enter" -> Key.SideKeyEnter
        else -> Key.NotSelected
    }

    fun qwertyCoreKeyForId(id: String): QWERTYKey = when (id) {
        "a" -> QWERTYKey.QWERTYKeyA
        "b" -> QWERTYKey.QWERTYKeyB
        "c" -> QWERTYKey.QWERTYKeyC
        "d" -> QWERTYKey.QWERTYKeyD
        "e" -> QWERTYKey.QWERTYKeyE
        "f" -> QWERTYKey.QWERTYKeyF
        "g" -> QWERTYKey.QWERTYKeyG
        "h" -> QWERTYKey.QWERTYKeyH
        "i" -> QWERTYKey.QWERTYKeyI
        "j" -> QWERTYKey.QWERTYKeyJ
        "k" -> QWERTYKey.QWERTYKeyK
        "l" -> QWERTYKey.QWERTYKeyL
        "m" -> QWERTYKey.QWERTYKeyM
        "n" -> QWERTYKey.QWERTYKeyN
        "o" -> QWERTYKey.QWERTYKeyO
        "p" -> QWERTYKey.QWERTYKeyP
        "q" -> QWERTYKey.QWERTYKeyQ
        "r" -> QWERTYKey.QWERTYKeyR
        "s" -> QWERTYKey.QWERTYKeyS
        "t" -> QWERTYKey.QWERTYKeyT
        "u" -> QWERTYKey.QWERTYKeyU
        "v" -> QWERTYKey.QWERTYKeyV
        "w" -> QWERTYKey.QWERTYKeyW
        "x" -> QWERTYKey.QWERTYKeyX
        "y" -> QWERTYKey.QWERTYKeyY
        "z" -> QWERTYKey.QWERTYKeyZ
        "shift" -> QWERTYKey.QWERTYKeyShift
        "del" -> QWERTYKey.QWERTYKeyDelete
        "mode" -> QWERTYKey.QWERTYKeySwitchRomajiEnglish
        "sym" -> QWERTYKey.QWERTYKeySwitchMode
        "globe" -> QWERTYKey.QWERTYKeySwitchDefaultLayout
        "touten" -> QWERTYKey.QWERTYKeyTouten
        "space" -> QWERTYKey.QWERTYKeySpace
        "kuten" -> QWERTYKey.QWERTYKeyKuten
        "punc" -> QWERTYKey.QWERTYKeyTouten
        "enter" -> QWERTYKey.QWERTYKeyReturn
        else -> QWERTYKey.QWERTYKeyNotSelect
    }

    /** Reverse lookup from a Japanese kana char to `(keyId, direction)` for supervised correction. */
    fun findTenkeySourceForChar(ch: Char): Pair<String, AdaptiveFlickDirection>? {
        val base = stripJapaneseModifier(ch)
        for ((keyId, chars) in TENKEY_KANA_MAP) {
            if (chars.tap == base) return keyId to AdaptiveFlickDirection.TAP
            if (chars.left == base) return keyId to AdaptiveFlickDirection.LEFT
            if (chars.top == base) return keyId to AdaptiveFlickDirection.TOP
            if (chars.right == base) return keyId to AdaptiveFlickDirection.RIGHT
            if (chars.bottom == base) return keyId to AdaptiveFlickDirection.BOTTOM
        }
        return null
    }

    fun stripJapaneseModifier(ch: Char): Char = when (ch) {
        'ぁ' -> 'あ'; 'ぃ' -> 'い'; 'ぅ', 'ヴ' -> 'う'; 'ぇ' -> 'え'; 'ぉ' -> 'お'
        'が' -> 'か'; 'ぎ' -> 'き'; 'ぐ' -> 'く'; 'げ' -> 'け'; 'ご' -> 'こ'
        'ざ' -> 'さ'; 'じ' -> 'し'; 'ず' -> 'す'; 'ぜ' -> 'せ'; 'ぞ' -> 'そ'
        'だ' -> 'た'; 'ぢ' -> 'ち'; 'っ', 'づ' -> 'つ'; 'で' -> 'て'; 'ど' -> 'と'
        'ば', 'ぱ' -> 'は'; 'び', 'ぴ' -> 'ひ'; 'ぶ', 'ぷ' -> 'ふ'; 'べ', 'ぺ' -> 'へ'; 'ぼ', 'ぽ' -> 'ほ'
        'ゃ' -> 'や'; 'ゅ' -> 'ゆ'; 'ょ' -> 'よ'; 'ゎ' -> 'わ'
        else -> ch
    }

    fun createBaseKeys(kind: AdaptiveLayoutKind): List<AdaptiveKeySpec> = when (kind) {
        AdaptiveLayoutKind.TENKEY -> createTenkeyBase()
        AdaptiveLayoutKind.QWERTY -> createQwertyBase()
    }

    /** Keep one persisted anchor for the number/symbol pair when switching between layouts. */
    fun tenkeyLayout(keys: List<AdaptiveKeySpec>, useThreeStateKeyboard: Boolean): List<AdaptiveKeySpec> {
        if (useThreeStateKeyboard) return keys
        val index = keys.indexOfFirst { it.id == KEY_ID_SYM }
        if (index < 0) return keys
        val symbol = keys[index]
        val offset = TWO_STATE_KEY_OFFSET_X
        val center = symbol.x.coerceIn(offset, 1f - offset)
        return keys.toMutableList().apply {
            val frame = symbol.manualFrame
            set(index, symbol.copy(
                baseX = symbol.baseX + offset, x = center + offset,
                manualFrame = frame?.copy(left = offset, right = frame.right - offset),
            ))
            add(index, symbol.copy(
                id = KEY_ID_NUMBER, label = "123", baseX = symbol.baseX - offset, x = center - offset,
                manualFrame = frame?.copy(left = frame.left - offset, right = offset),
            ))
        }
    }

    fun createTenkeyBase(): List<AdaptiveKeySpec> {
        val colX = floatArrayOf(0.10f, 0.30f, 0.50f, 0.70f, 0.90f)
        val rowY = floatArrayOf(0.135f, 0.38f, 0.625f, 0.87f)

        fun key(
            id: String,
            label: String,
            role: AdaptiveKeyRole,
            col: Int,
            row: Int,
            hasFlick: Boolean = false,
            halfSegY: Float = 0f,
            customY: Float? = null,
        ) = AdaptiveKeySpec(
            id = id,
            label = label,
            role = role,
            baseX = colX[col],
            baseY = customY ?: rowY[row],
            x = colX[col],
            y = customY ?: rowY[row],
            halfSegY = halfSegY,
            flickVectors = if (hasFlick) AdaptiveFlickVectors.defaultForAngle(0f) else null,
        )

        return listOf(
            // Left function column (matches existing TenKey keyboard_layout.xml)
            key(KEY_ID_PREV, "戻", AdaptiveKeyRole.SPECIAL, 0, 0),
            key(KEY_ID_CURSOR_LEFT, "◀", AdaptiveKeyRole.SPECIAL, 0, 1),
            key(KEY_ID_SYM, "§", AdaptiveKeyRole.SPECIAL, 0, 2),
            key(KEY_ID_MODE, "あa1", AdaptiveKeyRole.SPECIAL, 0, 3),

            // 3x4 character grid
            key("a", "あ", AdaptiveKeyRole.CHAR, 1, 0, hasFlick = true),
            key("ka", "か", AdaptiveKeyRole.CHAR, 2, 0, hasFlick = true),
            key("sa", "さ", AdaptiveKeyRole.CHAR, 3, 0, hasFlick = true),

            key("ta", "た", AdaptiveKeyRole.CHAR, 1, 1, hasFlick = true),
            key("na", "な", AdaptiveKeyRole.CHAR, 2, 1, hasFlick = true),
            key("ha", "は", AdaptiveKeyRole.CHAR, 3, 1, hasFlick = true),

            key("ma", "ま", AdaptiveKeyRole.CHAR, 1, 2, hasFlick = true),
            key("ya", "や", AdaptiveKeyRole.CHAR, 2, 2, hasFlick = true),
            key("ra", "ら", AdaptiveKeyRole.CHAR, 3, 2, hasFlick = true),

            key(KEY_ID_DAKUTEN, "小ﾞﾟ", AdaptiveKeyRole.CHAR, 1, 3),
            key("wa", "わ", AdaptiveKeyRole.CHAR, 2, 3, hasFlick = true),
            key(KEY_ID_PUNC, "、。", AdaptiveKeyRole.CHAR, 3, 3, hasFlick = true),

            // Right function column (matches existing TenKey keyboard_layout.xml)
            key(KEY_ID_DELETE, "⌫", AdaptiveKeyRole.SPECIAL, 4, 0),
            key(KEY_ID_CURSOR_RIGHT, "▶", AdaptiveKeyRole.SPECIAL, 4, 1),
            key(KEY_ID_SPACE, "空白", AdaptiveKeyRole.SPECIAL, 4, 2),
            key(KEY_ID_ENTER, "↵", AdaptiveKeyRole.ACTION, 4, 3),
        )
    }

    fun createQwertyBase(): List<AdaptiveKeySpec> {
        val keys = mutableListOf<AdaptiveKeySpec>()
        val rowY = floatArrayOf(0.14f, 0.385f, 0.63f, 0.875f)
        val r0 = "qwertyuiop"
        val r1 = "asdfghjkl"
        val r2 = "zxcvbnm"

        r0.forEachIndexed { i, ch ->
            val x = 0.055f + i * 0.0989f
            keys += AdaptiveKeySpec(ch.toString(), ch.toString(), AdaptiveKeyRole.CHAR, x, rowY[0])
        }
        r1.forEachIndexed { i, ch ->
            val x = 0.104f + i * 0.099f
            keys += AdaptiveKeySpec(ch.toString(), ch.toString(), AdaptiveKeyRole.CHAR, x, rowY[1])
        }
        keys += AdaptiveKeySpec(KEY_ID_SHIFT, "⇧", AdaptiveKeyRole.SPECIAL, 0.075f, rowY[2], sizeWeight = 1.02f, halfSegX = 0.018f)
        r2.forEachIndexed { i, ch ->
            val x = 0.20f + i * 0.099f
            keys += AdaptiveKeySpec(ch.toString(), ch.toString(), AdaptiveKeyRole.CHAR, x, rowY[2])
        }
        keys += AdaptiveKeySpec(KEY_ID_DELETE, "⌫", AdaptiveKeyRole.SPECIAL, 0.925f, rowY[2], sizeWeight = 1.02f, halfSegX = 0.018f)

        // Bottom row matches existing QWERTY qwerty_layout.xml
        keys += AdaptiveKeySpec(KEY_ID_MODE, "あ/A", AdaptiveKeyRole.SPECIAL, 0.075f, rowY[3], sizeWeight = 0.98f, halfSegX = 0.014f)
        keys += AdaptiveKeySpec(KEY_ID_SYM, "?123", AdaptiveKeyRole.SPECIAL, 0.185f, rowY[3], sizeWeight = 0.96f, halfSegX = 0.012f)
        keys += AdaptiveKeySpec(KEY_ID_GLOBE, "🌐", AdaptiveKeyRole.SPECIAL, 0.285f, rowY[3], sizeWeight = 0.94f)
        keys += AdaptiveKeySpec(KEY_ID_TOUTEN, "、", AdaptiveKeyRole.CHAR, 0.375f, rowY[3], sizeWeight = 0.92f)
        keys += AdaptiveKeySpec(KEY_ID_SPACE, "空白", AdaptiveKeyRole.SPECIAL, 0.555f, rowY[3], sizeWeight = 1.04f, halfSegX = 0.105f)
        keys += AdaptiveKeySpec(KEY_ID_KUTEN, "。", AdaptiveKeyRole.CHAR, 0.755f, rowY[3], sizeWeight = 0.92f)
        keys += AdaptiveKeySpec(KEY_ID_ENTER, "↵", AdaptiveKeyRole.ACTION, 0.905f, rowY[3], sizeWeight = 1.04f, halfSegX = 0.032f)
        return keys
    }

    fun builtInProfiles(kind: AdaptiveLayoutKind, japaneseLocale: Boolean = true): List<AdaptiveProfile> = when (kind) {
        AdaptiveLayoutKind.TENKEY -> listOf(
            createPresetProfile(kind, AdaptiveGripTag.RIGHT, "builtin_tenkey_right", if (japaneseLocale) "右手親指" else "Right Thumb", builtIn = true),
            createPresetProfile(kind, AdaptiveGripTag.LEFT, "builtin_tenkey_left", if (japaneseLocale) "左手親指" else "Left Thumb", builtIn = true),
            createPresetProfile(kind, AdaptiveGripTag.TWO_HANDS, "builtin_tenkey_two_hands", if (japaneseLocale) "両手持ち" else "Two Hands", builtIn = true),
            createPresetProfile(kind, AdaptiveGripTag.STANDARD, "builtin_tenkey_standard", if (japaneseLocale) "標準整列" else "Standard Grid", builtIn = true),
        )
        AdaptiveLayoutKind.QWERTY -> listOf(
            createPresetProfile(kind, AdaptiveGripTag.TWO_HANDS, "builtin_qwerty_two_hands", if (japaneseLocale) "両手親指" else "Two Thumbs", builtIn = true),
            createPresetProfile(kind, AdaptiveGripTag.RIGHT, "builtin_qwerty_right", if (japaneseLocale) "右手片手" else "Right One-Hand", builtIn = true),
            createPresetProfile(kind, AdaptiveGripTag.LEFT, "builtin_qwerty_left", if (japaneseLocale) "左手片手" else "Left One-Hand", builtIn = true),
            createPresetProfile(kind, AdaptiveGripTag.STANDARD, "builtin_qwerty_standard", if (japaneseLocale) "標準整列" else "Standard Grid", builtIn = true),
        )
    }

    fun createPresetProfile(
        kind: AdaptiveLayoutKind,
        gripTag: AdaptiveGripTag,
        id: String,
        name: String,
        builtIn: Boolean = false,
    ): AdaptiveProfile {
        val base = createBaseKeys(kind)
        val keys = when {
            gripTag == AdaptiveGripTag.STANDARD -> base
            kind == AdaptiveLayoutKind.TENKEY -> applyTenkeyGripPreset(base, gripTag)
            else -> applyQwertyGripPreset(base, gripTag)
        }
        return AdaptiveProfile(
            id = id,
            name = name,
            layoutKind = kind,
            gripTag = gripTag,
            builtIn = builtIn,
            keys = keys,
        ).sanitized()
    }

    private fun applyTenkeyGripPreset(base: List<AdaptiveKeySpec>, grip: AdaptiveGripTag): List<AdaptiveKeySpec> {
        return when (grip) {
            AdaptiveGripTag.RIGHT -> base.map { k ->
                val dx = when (k.id) {
                    "a" -> 0.020f; "ka" -> 0.006f; "sa" -> -0.008f
                    "ta" -> 0.014f; "na" -> 0.002f; "ha" -> -0.006f
                    "ma" -> 0.010f; "ya" -> -0.004f; "ra" -> -0.012f
                    "mod" -> 0.006f; "wa" -> -0.006f; "punc" -> -0.012f
                    "prev", "cur_l", "sym", "mode" -> 0.012f
                    else -> -0.008f
                }
                val dy = when (k.id) {
                    "a" -> 0.022f; "ka" -> -0.006f; "sa" -> 0.012f
                    "ta" -> 0.004f; "na" -> -0.014f; "ha" -> 0.006f
                    "ma" -> -0.006f; "ya" -> -0.012f; "ra" -> 0.014f
                    "mod" -> -0.008f; "wa" -> -0.008f; "punc" -> 0.010f
                    else -> 0.010f
                }
                val size = when (k.id) {
                    "sa" -> 1.15f; "na" -> 1.12f; "ha" -> 1.08f; "ka" -> 1.07f; "wa" -> 1.06f
                    "ra" -> 1.05f; "ta", "ya" -> 1.04f; "a" -> 1.03f
                    "prev", "cur_l", "sym", "mode" -> 0.92f
                    else -> 0.97f
                }
                val angle = when (k.id) {
                    "a" -> -12f; "ka" -> -6f; "sa" -> 7f
                    "ta" -> -8f; "na" -> -2f; "ha" -> 11f
                    "ma" -> -5f; "ya" -> 4f; "ra" -> 15f
                    "mod" -> -2f; "wa" -> 7f; "punc" -> 16f
                    "prev" -> -10f; "cur_l" -> -8f; "sym" -> -6f; "mode" -> -4f
                    "del" -> 12f; "cur_r" -> 13f; "space" -> 12f; "enter" -> 10f
                    else -> 0f
                }
                val vecs = if (k.flickVectors != null) {
                    buildSkewedVecs(angle, leftScale = if (k.baseX >= 0.65f) 1.06f else 0.96f, rightScale = if (k.baseX >= 0.65f) 0.88f else 1.02f)
                } else null
                k.copy(
                    x = (k.baseX + dx).coerceIn(0.06f, 0.94f),
                    y = (k.baseY + dy).coerceIn(0.08f, 0.92f),
                    sizeWeight = size,
                    angleDeg = angle,
                    flickVectors = vecs,
                ).sanitized()
            }

            AdaptiveGripTag.LEFT -> base.map { k ->
                val arcY = (-0.022f * sin((k.baseX - 0.15f) * Math.PI).toFloat()) + (if (k.baseX > 0.6f) 0.02f else 0f)
                val tilt = ((k.baseX - 0.35f) * -26f).roundToInt().toFloat().coerceIn(-18f, 18f)
                val size = when {
                    k.id in setOf("a", "ta", "na") -> 1.13f
                    k.role == AdaptiveKeyRole.CHAR -> 1.04f
                    else -> 0.94f
                }
                val vecs = if (k.flickVectors != null) {
                    buildSkewedVecs(tilt, leftScale = if (k.baseX <= 0.35f) 0.88f else 1.04f, rightScale = if (k.baseX <= 0.35f) 1.06f else 0.96f)
                } else null
                k.copy(
                    x = (k.baseX + if (k.baseX > 0.5f) -0.016f else 0.008f).coerceIn(0.06f, 0.94f),
                    y = (k.baseY + arcY).coerceIn(0.08f, 0.92f),
                    sizeWeight = size,
                    angleDeg = tilt,
                    flickVectors = vecs,
                ).sanitized()
            }

            AdaptiveGripTag.TWO_HANDS -> base.map { k ->
                val side = when {
                    k.baseX < 0.48f -> -1f
                    k.baseX > 0.52f -> 1f
                    else -> 0f
                }
                val tilt = (side * 7f * (1.1f - k.baseY * 0.4f)).roundToInt().toFloat()
                val dy = abs(k.baseX - 0.5f) * 0.042f - 0.01f
                val size = if (k.id in setOf("na", "ka", "sa", "ta")) 1.08f else 0.99f
                val vecs = if (k.flickVectors != null) AdaptiveFlickVectors.defaultForAngle(tilt) else null
                k.copy(
                    x = (k.baseX + side * 0.01f).coerceIn(0.06f, 0.94f),
                    y = (k.baseY + dy).coerceIn(0.08f, 0.92f),
                    sizeWeight = size,
                    angleDeg = tilt,
                    flickVectors = vecs,
                ).sanitized()
            }

            else -> base
        }
    }

    private fun applyQwertyGripPreset(base: List<AdaptiveKeySpec>, grip: AdaptiveGripTag): List<AdaptiveKeySpec> {
        val freqBoost = setOf("a", "i", "u", "e", "o", "n", "t", "s", "k", "r", KEY_ID_SPACE)
        return when (grip) {
            AdaptiveGripTag.TWO_HANDS -> base.map { k ->
                val isLeft = k.baseX < 0.49f
                val distMid = abs(k.baseX - 0.5f)
                val tilt = if (k.id == KEY_ID_SPACE) 0f else {
                    val sign = if (isLeft) -1f else 1f
                    (sign * (4f + distMid * 18f) * (1.15f - k.baseY * 0.35f)).roundToInt().toFloat()
                }
                val dy = if (k.id == KEY_ID_SPACE) 0.01f else {
                    (0.025f - distMid * 0.05f) * if (k.baseY < 0.7f) -1f else 0.4f
                }
                val dx = if (k.id == KEY_ID_SPACE) 0f else {
                    (if (isLeft) -0.008f else 0.008f) * (0.6f - distMid)
                }
                val size = if (k.id in freqBoost) 1.12f else if (k.role == AdaptiveKeyRole.SPECIAL) 0.98f else 0.97f
                k.copy(
                    x = (k.baseX + dx).coerceIn(0.045f, 0.955f),
                    y = (k.baseY + dy).coerceIn(0.08f, 0.92f),
                    sizeWeight = size,
                    angleDeg = tilt,
                ).sanitized()
            }

            AdaptiveGripTag.RIGHT -> base.map { k ->
                val pullRight = (1f - k.baseX) * 0.052f - 0.014f
                val arcY = (0.5f - k.baseX) * 0.050f
                val tilt = ((k.baseX - 0.52f) * 22f).roundToInt().toFloat()
                val size = if (k.baseX > 0.45f) 1.09f else 0.93f
                k.copy(
                    x = (k.baseX + pullRight).coerceIn(0.05f, 0.955f),
                    y = (k.baseY + arcY).coerceIn(0.08f, 0.92f),
                    sizeWeight = size,
                    angleDeg = tilt,
                ).sanitized()
            }

            AdaptiveGripTag.LEFT -> base.map { k ->
                val pullLeft = k.baseX * -0.052f + 0.014f
                val arcY = (k.baseX - 0.5f) * 0.050f
                val tilt = ((k.baseX - 0.48f) * 22f).roundToInt().toFloat()
                val size = if (k.baseX < 0.55f) 1.09f else 0.93f
                k.copy(
                    x = (k.baseX + pullLeft).coerceIn(0.045f, 0.95f),
                    y = (k.baseY + arcY).coerceIn(0.08f, 0.92f),
                    sizeWeight = size,
                    angleDeg = tilt,
                ).sanitized()
            }

            else -> base
        }
    }

    private fun buildSkewedVecs(
        angleDeg: Float,
        leftScale: Float,
        rightScale: Float,
    ): AdaptiveFlickVectors {
        val baseLen = AdaptiveFlickVectors.DEFAULT_FLICK_LEN_NORM
        fun vec(deg: Float, scale: Float): AdaptiveVector2 {
            val rad = Math.toRadians(deg.toDouble())
            val l = baseLen * scale
            return AdaptiveVector2((cos(rad) * l).toFloat(), (sin(rad) * l).toFloat())
        }
        return AdaptiveFlickVectors(
            left = vec(180f + angleDeg * 0.9f, leftScale),
            top = vec(-90f + angleDeg * 1.15f, 1.02f),
            right = vec(angleDeg * 0.9f, rightScale),
            bottom = vec(90f + angleDeg * 0.85f, 0.90f),
        )
    }
}
