package com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana

import android.view.KeyEvent
import com.kazumaproject.core.domain.extensions.toHankaku
import com.kazumaproject.core.domain.extensions.toZenkaku
import timber.log.Timber

class RomajiKanaConverter(private val romajiToKana: Map<String, Pair<String, Int>>) {
    private val buffer = StringBuilder()
    private val surface = StringBuilder()

    private val maxKeyLength = romajiToKana.keys.maxOfOrNull { it.length } ?: 1
    private val validPrefixes: Set<String> =
        romajiToKana.keys.flatMap { key -> (1..key.length).map { key.substring(0, it) } }.toSet()

    /**
     * かなからローマ字への逆引きマップ。
     * 初期化時に一度だけ生成されるように `lazy` を使用します。
     * 例: { "あ" -> "a", "し" -> "shi" }
     */
    private val kanaToRomaji: Map<String, String> by lazy {
        romajiToKana.entries
            .mapNotNull { entry ->
                val kana = entry.value.first as String?
                if (kana.isNullOrBlank() || kana == "っ") {
                    null
                } else {
                    kana to entry.key
                }
            }
            .groupBy(
                keySelector = { it.first },
                valueTransform = { it.second }
            )
            .mapValues { (kana, romajiList) ->
                val preferred = PREFERRED_REVERSE_ROMAJI[kana]
                if (preferred != null) {
                    romajiList.firstOrNull { key ->
                        key.length == preferred.length &&
                            key.indices.all { idx -> key[idx].toRomajiLookupChar() == preferred[idx] }
                    }?.let { return@mapValues it }
                }
                // 同じかなに複数のローマ字が割り当てられている場合 (例: し -> shi, si)、
                // 最も短いものを代表として選択する。
                romajiList.minByOrNull { it.length } ?: ""
            }
    }

    /**
     * ひらがな（またはカタカナ）の文字列をローマ字に変換します。
     *
     * @param kanaText ひらがな、カタカナ、記号などを含む変換対象の文字列。
     * @return 変換後のローマ字文字列。
     *
     * 機能:
     * - 「がっこう」 -> "gakkou" (促音 'っ' の処理)
     * - 「ラーメン」 -> "raamen" (長音 'ー' の処理)
     * - 「こんにちは」 -> "konnichiha" (基本的なかな変換)
     * - 変換テーブルにない文字（漢字など）はそのまま出力します。
     */
    fun hiraganaToRomaji(kanaText: String): String {
        val result = StringBuilder()
        var i = 0
        // 変換マップのかなの最大長を取得（例：「きゃ」は2文字）
        val maxKanaLength = kanaToRomaji.keys.maxOfOrNull { it.length } ?: 1

        while (i < kanaText.length) {
            val char = kanaText[i]

            // 1. 促音 'っ' (ひらがな) または 'ッ' (カタカナ) の処理
            if (char == 'っ' || char == 'ッ') {
                if (i + 1 < kanaText.length) {
                    var nextRomaji: String? = null
                    // 次に来る文字（群）に一致するローマ字を探す（最長一致）
                    for (len in maxKanaLength downTo 1) {
                        if (i + 1 + len > kanaText.length) continue
                        val nextKana = kanaText.substring(i + 1, i + 1 + len)
                        if (kanaToRomaji.containsKey(nextKana)) {
                            nextRomaji = kanaToRomaji[nextKana]
                            break
                        }
                    }

                    if (nextRomaji != null && nextRomaji.isNotEmpty()) {
                        // 次のかなのローマ字表記の最初の子音を追加して、'っ'をスキップ
                        result.append(nextRomaji[0])
                        i++
                        continue
                    }

                    // 促音の直後が未変換の英字子音（例: "あっpぇ"）の場合も子音を重ねる
                    val nextAscii = kanaText[i + 1].toRomajiLookupChar()
                    if (nextAscii in CUSTOM_LAYOUT_SOKUON_CONSONANTS) {
                        result.append(kanaText[i + 1])
                        i++
                        continue
                    }
                }
            }

            // 2. 長音 'ー' の処理
            if (char == 'ー') {
                if (result.isNotEmpty()) {
                    val lastCharInResult = result.last().lowercaseChar()
                    // 直前の文字が母音なら、その母音を繰り返す
                    if (lastCharInResult in "aiueo") {
                        result.append(lastCharInResult)
                        i++
                        continue
                    }
                }
            }

            // 3. 通常のかな・記号の変換（最長一致）
            var matched = false
            for (len in maxKanaLength downTo 1) {
                if (i + len > kanaText.length) continue
                val segment = kanaText.substring(i, i + len)
                kanaToRomaji[segment]?.let { romaji ->
                    result.append(romaji)
                    i += len
                    matched = true
                }
                if (matched) break
            }

            // 4. マップにない文字（漢字など）の処理
            if (!matched) {
                result.append(kanaText[i])
                i++
            }
        }
        return result.toString()
    }

    /**
     * @return Pair( toShow, toDelete )
     *   - toShow: 新たに“追加”表示する文字列
     *   - toDelete: 画面上で“直前に”消すべき文字数
     */
    fun handleKeyEvent(event: KeyEvent): Pair<String, Int> {
        return handleResolvedUnicode(legacyRomajiUnicode(event), zenkaku = false)
    }

    /**
     * @return Pair( toShow, toDelete )
     *   - toShow: 新たに“追加”表示する文字列
     *   - toDelete: 画面上で“直前に”消すべき文字数
     */
    fun handleKeyEventZenkaku(event: KeyEvent): Pair<String, Int> {
        return handleResolvedUnicode(legacyRomajiUnicode(event), zenkaku = true)
    }

    fun handleUnicodeChar(unicode: Int): Pair<String, Int> {
        return handleResolvedUnicode(unicode, zenkaku = false)
    }

    fun handleUnicodeCharZenkaku(unicode: Int): Pair<String, Int> {
        return handleResolvedUnicode(unicode, zenkaku = true)
    }

    private fun legacyRomajiUnicode(event: KeyEvent): Int {
        return when (event.keyCode) {
            KeyEvent.KEYCODE_COMMA -> '、'.code
            KeyEvent.KEYCODE_PERIOD -> '。'.code
            KeyEvent.KEYCODE_BACKSLASH -> '￥'.code
            KeyEvent.KEYCODE_LEFT_BRACKET -> '「'.code
            KeyEvent.KEYCODE_RIGHT_BRACKET -> '」'.code
            KeyEvent.KEYCODE_SEMICOLON -> '；'.code
            KeyEvent.KEYCODE_APOSTROPHE -> '\u2019'.code
            KeyEvent.KEYCODE_MINUS -> 'ー'.code
            KeyEvent.KEYCODE_EQUALS -> '＝'.code
            KeyEvent.KEYCODE_1 -> '１'.code
            KeyEvent.KEYCODE_2 -> '２'.code
            KeyEvent.KEYCODE_3 -> '３'.code
            KeyEvent.KEYCODE_4 -> '４'.code
            KeyEvent.KEYCODE_5 -> '５'.code
            KeyEvent.KEYCODE_6 -> '６'.code
            KeyEvent.KEYCODE_7 -> '７'.code
            KeyEvent.KEYCODE_8 -> '８'.code
            KeyEvent.KEYCODE_9 -> '９'.code
            KeyEvent.KEYCODE_0 -> '０'.code
            KeyEvent.KEYCODE_GRAVE -> '｀'.code
            else -> event.unicodeChar
        }
    }

    private fun handleResolvedUnicode(unicode: Int, zenkaku: Boolean): Pair<String, Int> {
        if (unicode == 0) return Pair("", 0)

        val c = if (zenkaku) {
            unicode.toChar().toZenkaku()
        } else {
            unicode.toChar().lowercaseChar()
        }
        val alphabetRange = if (zenkaku) 'ａ'..'ｚ' else 'a'..'z'
        val pendingN = if (zenkaku) "ｎ" else "n"
        val nChar = if (zenkaku) 'ｎ' else 'n'
        val romajiMap = if (zenkaku) romajiToKana else halfWidthRomajiToKana
        val doubleConsonantTails = if (zenkaku) {
            setOf(
                "ｑｑ", "ｖｖ", "ｗｗ", "ｌｌ", "ｘｘ", "ｋｋ", "ｇｇ", "ｓｓ", "ｚｚ", "ｊｊ",
                "ｔｔ", "ｄｄ", "ｈｈ", "ｆｆ", "ｂｂ", "ｐｐ", "ｍｍ", "ｙｙ", "ｒｒ", "ｃｃ"
            )
        } else {
            setOf(
                "qq", "vv", "ww", "ll", "xx", "kk", "gg", "ss", "zz", "jj",
                "tt", "dd", "hh", "ff", "bb", "pp", "mm", "yy", "rr", "cc"
            )
        }
        val tchTail = if (zenkaku) "ｔｃｈ" else "tch"
        val chCarry = if (zenkaku) "ｃｈ" else "ch"
        val vowels = if (zenkaku) "ａｉｕｅｏｙｎ" else "aiueoyn"

        // ────────── 1) 英字以外は確定 ──────────
        if (c !in alphabetRange) {
            // バッファに'n'が残っている状態で記号などが入力された場合の処理
            if (buffer.isNotEmpty()) {
                // バッファが"n"なら"ん"に変換して確定させる
                val toCommit = if (buffer.toString() == pendingN) "ん" else buffer.toString()
                val toDelete = buffer.length
                surface.append(toCommit)
                buffer.clear()
                // 確定した文字と、今回入力された記号を両方表示
                return Pair("$toCommit$c", toDelete)
            }
            // バッファが空なら、入力された記号をそのまま表示
            surface.append(c)
            return Pair(c.toString(), 0)
        }

        // ────────── 2) 英字はまず buffer に貯める ──────────
        buffer.append(c)

        // ────────── 3) マッピング確定チェック ──────────
        for (len in maxKeyLength downTo 1) {
            if (buffer.length >= len) {
                val tail = buffer.takeLast(len).toString()
                // 「'n' 一文字だけ」は nn のためにスキップ
                if (tail == pendingN && buffer.length == 1) continue
                val mapping = romajiMap[tail]

                Timber.d("handleKeyEvent: $c $tail $mapping")
                if (mapping != null) {
                    val (kana, consume) = mapping
                    val toDelete = (consume - 1).coerceAtLeast(0)
                    surface.append(kana)
                    buffer.clear()
                    when (tail) {
                        in doubleConsonantTails -> {
                            val charToAdd = tail[0]
                            buffer.append(charToAdd)
                            return Pair("$kana$charToAdd", toDelete)
                        }

                        tchTail -> {
                            buffer.append(chCarry)
                            return Pair("$kana$chCarry", toDelete)
                        }
                    }
                    return Pair(kana, toDelete)
                }
            }
        }

        // ────────── 4) プレフィックスマッチのみ（未確定） ──────────
        if (buffer.toString() in validPrefixes) {
            val str = buffer.toString()
            val toDelete = buffer.length - 1
            return Pair(str, toDelete)
        }

        // ────────── 5) それ以外（プレフィックスにも乗らない） ──────────
        if (buffer.length >= 2) {
            val str = buffer.toString()

            // 「n」の次に子音が入力された場合の処理
            val firstChar = str[0]
            val secondChar = str[1]
            if (firstChar == nChar && secondChar !in vowels) {
                surface.append("ん")
                buffer.delete(0, 1)
                // 画面上の"n"(1文字)を削除し、"ん"＋子音を表示する
                return Pair("ん${buffer}", 1)
            }

            val toDelete = buffer.length - 1
            return Pair(str, toDelete)
        }

        // ────────── 6) 最後の手段：1文字だけ確定扱い ──────────
        val str = buffer.toString()
        surface.append(str)
        buffer.clear()
        return Pair(str, 0)
    }


    fun handleDelete(event: KeyEvent): Pair<String, Int> {
        if (event.keyCode == KeyEvent.KEYCODE_DEL) {
            // 0-a) If you’re in the middle of composing (buffer not empty),
            // remove the last romaji char and tell the UI to delete one char
            if (buffer.isNotEmpty()) {
                buffer.deleteCharAt(buffer.length - 1)
                // Show the remaining buffer as “toShow” so the UI can redisplay it,
                // and delete just 1 character on screen
                return Pair(buffer.toString(), 1)
            }
            // 0-b) If buffer is empty but surface has committed kana/text,
            // remove the last committed char from surface and delete it on screen
            if (surface.isNotEmpty()) {
                surface.deleteCharAt(surface.length - 1)
                return Pair("", 1)
            }
            // Nothing to delete
            return Pair("", 0)
        }
        return Pair("", 0)
    }

    /**
     * 与えられたローマ字文字列をひらがな／記号にまとめて変換します。
     * 例:
     *   convert("a")   == "あ"
     *   convert("shi") == "し"
     *   convert("konnichiwa") == "こんにちは"
     * 与えられたローマ字文字列をひらがな／記号にまとめて変換します。
     * 二重子音（qq,vv,ww,…,tch など）は「っ+子音」に。
     * 与えられたローマ字文字列をひらがな／記号にまとめて変換します。
     * 「n」の後に母音(a,i,u,e,o)や「y」「n」が続かない場合は「ん」として処理します。
     */
    fun convert(text: String): String {
        val result = StringBuilder()
        var i = 0

        while (i < text.length) {
            val currentChar = text[i]

            // 1. まず「n」の特別ルールをチェックする
            if (currentChar == 'n' && i + 1 < text.length && text[i + 1] !in "aiueoyn") {
                result.append("ん")
                i++
                continue
            }

            // ★★★ 変更点①：促音（「っ」）の特別ルールを追加 ★★★
            //    - 次の文字が存在し、現在の文字と同じ子音である場合（'n'を除く）
            if (i + 1 < text.length &&
                currentChar == text[i + 1] &&
                currentChar in "kstcpbdfghjmqrvwz"
            ) { // 促音になりうる子音を指定
                result.append("っ")
                i++ // ★重要★ インデックスを1つだけ進める
                continue
            }

            var matched = false
            // 2. 上記のルールに当てはまらない場合、通常通りもっとも長い組み合わせから探す
            for (len in maxKeyLength downTo 1) {
                if (i + len > text.length) continue

                val segment = text.substring(i, i + len)
                val mapping = romajiToKana[segment]

                if (mapping != null) {
                    val (kana, consume) = mapping

                    // ★★★ 変更点②：複雑な促音処理を削除し、単純化 ★★★
                    result.append(kana)

                    i += consume
                    matched = true
                    break
                }
            }

            // 3. マッチしなかった文字はそのまま追加
            if (!matched) {
                result.append(text[i])
                i++
            }
        }
        return result.toString()
    }

    /**
     * romajiToKanaのキーをASCII範囲のみ半角に変換したキャッシュ用のマップ。
     * lazyを使っているので、最初にアクセスされた時に一度だけ変換処理が実行される。
     */
    private val halfWidthRomajiToKana: Map<String, Pair<String, Int>> by lazy {
        romajiToKana.mapKeys { (key, _) ->
            buildString(key.length) {
                for (ch in key) append(ch.toHankaku())
            }
        }
    }

    /**
     * 2文字以上のローマ字ルールを構成しうる真のプレフィックス集合（末尾継続判定用）。
     */
    private val customLayoutMultiCharPrefixes: Set<String> by lazy {
        halfWidthRomajiToKana.keys
            .asSequence()
            .filter { it.length >= 2 }
            .flatMap { key -> (1 until key.length).asSequence().map { key.substring(0, it) } }
            .toSet()
    }

    private val customLayoutRuleStartChars: Set<Char> by lazy {
        halfWidthRomajiToKana.keys
            .asSequence()
            .filter { it.isNotEmpty() }
            .map { it[0] }
            .toSet()
    }

    internal fun shouldConvertCustomMultiChar(
        text: String,
        isShiftOrCapsActive: Boolean,
        existingInput: String = "",
    ): Boolean = shouldConvertCustomMultiCharInRomajiMode(
        text = text,
        isShiftOrCapsActive = isShiftOrCapsActive,
        existingInput = existingInput,
        rules = halfWidthRomajiToKana,
        multiCharRulePrefixes = customLayoutMultiCharPrefixes,
        ruleStartChars = customLayoutRuleStartChars,
        maxCarryLength = maxOf(maxKeyLength - 1, 1),
        maxKeyLength = maxKeyLength,
        allowAutoSokuon = true,
        sokuonConsonants = CUSTOM_LAYOUT_SOKUON_CONSONANTS,
        allowAutoN = true,
        autoNMode = CustomMultiCharAutoNMode.CUSTOM_LAYOUT,
        normalizeFullWidthLowercase = true,
    )

    private fun Char.toRomajiLookupChar(): Char =
        if (this in 'ａ'..'ｚ') (code - 0xFEE0).toChar() else this

    /**
     * Converts a given Romaji string into Hiragana/symbols based on a set of rules.
     *
     * Only lowercase full-width Latin letters (`ａ`..`ｚ`) are normalized for lookup;
     * all other characters (including `…`, full-width punctuation such as `：`/`！`/`？`,
     * and half-width katakana such as `ｰ`) are preserved as-is when unmatched.
     *
     * @param text The Romaji string to be converted.
     * @return The resulting Hiragana/symbol string.
     */
    fun convertCustomLayout(text: String): String {
        val result = StringBuilder(text.length)
        val lookupText = buildString(text.length) {
            for (ch in text) append(ch.toRomajiLookupChar())
        }
        var i = 0

        while (i < text.length) {
            val currentChar = lookupText[i]

            // Rule 1: Special handling for single 'n' (Hatsuon) followed by non-a/i/u/e/o/y/n
            // (or geminated "yy", which becomes "っy" rather than a "ny*" syllable).
            // A trailing single 'n' stays pending; rules starting with 'n' (e.g. "n'") keep priority.
            if (currentChar == 'n' && i + 1 < text.length) {
                val nextChar = lookupText[i + 1]
                val followedByGeminatedY = nextChar == 'y' && i + 2 < text.length && lookupText[i + 2] == 'y'
                if (nextChar !in "aiueoyn" || followedByGeminatedY) {
                    val twoChar = lookupText.substring(i, i + 2)
                    if (followedByGeminatedY || (twoChar !in halfWidthRomajiToKana && twoChar !in customLayoutMultiCharPrefixes)) {
                        result.append("ん")
                        i++
                        continue
                    }
                }
            }

            // Rule 2: Special handling for double consonants (Sokuon)
            // Check if the current character is a consonant and is followed by the same one.
            if (i + 1 < text.length &&
                currentChar == lookupText[i + 1] &&
                currentChar in CUSTOM_LAYOUT_SOKUON_CONSONANTS
            ) {
                result.append("っ")
                i++ // Consume one of the double consonants, the loop will handle the next one
                continue
            }

            // Rule 3: Longest match lookup
            var matched = false
            // Iterate from the longest possible key length down to 1
            for (len in maxKeyLength downTo 1) {
                if (i + len > text.length) continue

                val segment = lookupText.substring(i, i + len)
                val mapping = halfWidthRomajiToKana[segment] // Use the cached, half-width map

                if (mapping != null) {
                    val (kana, consume) = mapping
                    result.append(kana)
                    i += consume.coerceIn(1, text.length - i)
                    matched = true
                    break // Exit the inner loop once the longest match is found
                }
            }

            // If no match was found in the map, preserve the original character verbatim.
            if (!matched) {
                result.append(text[i])
                i++
            }
        }
        return result.toString()
    }

    /**
     * Appends [newText] to [existingInput] and converts only the trailing incomplete Romaji
     * suffix plus [newText], preventing already-entered symbols (such as `- ` or shifted `-`)
     * from being retroactively rewritten by subsequent keystrokes.
     */
    fun convertCustomLayoutAppend(existingInput: String, newText: String): String {
        if (existingInput.isEmpty()) return convertCustomLayout(newText)
        if (newText.isEmpty()) return existingInput

        val maxCarry = minOf(existingInput.length, maxOf(maxKeyLength - 1, 1))
        var carryLength = 0
        for (len in maxCarry downTo 1) {
            val suffixLookup = buildString(len) {
                val start = existingInput.length - len
                for (idx in start until existingInput.length) {
                    append(existingInput[idx].toRomajiLookupChar())
                }
            }
            if (
                suffixLookup in customLayoutMultiCharPrefixes ||
                (len == 1 && (suffixLookup[0] in CUSTOM_LAYOUT_SOKUON_CONSONANTS || suffixLookup[0] == 'n'))
            ) {
                carryLength = len
                break
            }
        }

        val preservedPrefix = existingInput.dropLast(carryLength)
        val activeSegment = existingInput.takeLast(carryLength) + newText
        return preservedPrefix + convertCustomLayout(activeSegment)
    }

    /**
     * QWERTYレイアウトからの入力を想定し、ローマ字文字列をひらがな／記号に変換します。
     * 半角の `[` と `]` は変換せずにそのまま出力します。
     *
     * @param text 変換対象の文字列。
     * @return 変換後の文字列。
     */
    fun convertQWERTY(text: String): String {
        val result = StringBuilder()
        var i = 0

        while (i < text.length) {
            val currentChar = text[i]

            // 1. '[' または ']' の場合は、変換せずにそのまま追加し、次の文字へ進む
            if (currentChar == '[' || currentChar == ']') {
                result.append(currentChar)
                i++
                continue
            }

            // ★★★ この関数の中核的な変更点 ★★★
            // 2. 促音（「っ」）のルールを追加
            //    - 次の文字が存在し、現在の文字と同じ子音である場合（'n'を除く）
            if (i + 1 < text.length &&
                currentChar == text[i + 1] &&
                currentChar in "kstcpbdfghljmqrvwxyz"
            ) { // 促音になりうる子音を指定
                result.append("っ")
                i++ // ★重要★ インデックスを1つだけ進める
                continue
            }

            // 3. 「n」の特別ルールをチェックする
            //    - 次の文字が存在し、それが「a,i,u,e,o,y,n」のいずれでもない場合
            if (currentChar == 'n' && i + 1 < text.length && text[i + 1] !in "aiueoyn") {
                result.append("ん")
                i++
                continue
            }

            var matched = false
            // 4. 上記のルールに当てはまらない場合、通常通りもっとも長い組み合わせから探す
            for (len in maxKeyLength downTo 1) {
                if (i + len > text.length) continue

                val segment = text.substring(i, i + len)
                // 'ss'のような組み合わせはマッピングテーブルから削除するか、このロジックで処理されるので不要
                val mapping = romajiToKana[segment]

                if (mapping != null) {
                    val (kana, consume) = mapping
                    result.append(kana)
                    i += consume
                    matched = true
                    break
                }
            }

            // 5. マッチしなかった文字はそのまま追加
            if (!matched) {
                result.append(text[i])
                i++
            }
        }
        return result.toString()
    }

    /**
     * QWERTYレイアウトからの入力を想定し、ローマ字文字列をひらがな／記号に変換します。
     * 半角の `[` と `]` は変換せずにそのまま出力します。
     *
     * @param text 変換対象の文字列。
     * @return 変換後の文字列。
     */
    fun convertQWERTYZenkaku(text: String): String {
        val result = StringBuilder()
        var i = 0

        while (i < text.length) {
            val currentChar = text[i]

            // 1. '[' または ']' の場合は、変換せずにそのまま追加し、次の文字へ進む
            if (currentChar == '［' || currentChar == '］') {
                result.append(currentChar)
                i++
                continue
            }

            // ★★★ この関数の中核的な変更点 ★★★
            // 2. 促音（「っ」）のルールを追加
            //    - 次の文字が存在し、現在の文字と同じ子音である場合（'n'を除く）
            if (i + 1 < text.length &&
                currentChar == text[i + 1] &&
                currentChar in "ｋｓｔｃｐｂｄｆｇｈｌｊｍｑｒｖｗｘｙｚ"
            ) { // 促音になりうる子音を指定
                result.append("っ")
                i++ // ★重要★ インデックスを1つだけ進める
                continue
            }

            // 3. 「n」の特別ルールをチェックする
            //    - 次の文字が存在し、それが「a,i,u,e,o,y,n」のいずれでもない場合
            if (currentChar == 'ｎ' && i + 1 < text.length && text[i + 1] !in "ａｉｕｅｏｙｎ") {
                result.append("ん")
                i++
                continue
            }

            var matched = false
            // 4. 上記のルールに当てはまらない場合、通常通りもっとも長い組み合わせから探す
            for (len in maxKeyLength downTo 1) {
                if (i + len > text.length) continue

                val segment = text.substring(i, i + len)
                // 'ss'のような組み合わせはマッピングテーブルから削除するか、このロジックで処理されるので不要
                val mapping = romajiToKana[segment]

                if (mapping != null) {
                    val (kana, consume) = mapping
                    result.append(kana)
                    i += consume
                    matched = true
                    break
                }
            }

            // 5. マッチしなかった文字はそのまま追加
            if (!matched) {
                result.append(text[i])
                i++
            }
        }
        return result.toString()
    }

    // カスタム配列とモールスでは、既定のローマ字表で半角・全角どちらの n も入力できる。
    fun flushCustomLayout(string: String): String =
        if (string.endsWith('ｎ')) flushZenkaku(string).first else flush(string).first

    /**
     * バッファに残っている未確定文字列を確定させ、UIに表示すべき文字列を返します。
     * 末尾の 'n' は 'ん' に変換します。
     * @return Pair( toShow, toDelete )
     */
    fun flush(string: String): Pair<String, Int> {
        Timber.d("Enter Key flush: $string")
        if (string.isEmpty()) {
            return Pair("", 0)
        }

        // 物理キーボードのユーザー変換表では全角 ｎ は変換済みの出力になり得る。
        val toCommit = if (string.endsWith("n")) {
            // "n" より前の部分と "ん" を結合する (例: "ろn" -> "ろ" + "ん")
            string.dropLast(1) + "ん"
        } else {
            string
        }

        // UI上で削除すべき文字数は、変換前のバッファ全体の文字数
        // 元のコードでは '1' に固定されていましたが、"ろn" (2文字) などを正しく置換するために、
        // 本来はこちらが意図した動作だと思われます。
        val toDelete = string.length

        // 確定した文字列と、削除すべき文字数を返す
        return Pair(toCommit, toDelete)
    }

    fun flushZenkaku(string: String): Pair<String, Int> {
        Timber.d("Enter Key flush: $string")
        if (string.isEmpty()) {
            return Pair("", 0)
        }

        // バッファの末尾が "n" なら "ん" に変換し、そうでなければバッファの文字をそのまま確定
        val toCommit = if (string.endsWith("ｎ")) {
            // "n" より前の部分と "ん" を結合する (例: "ろn" -> "ろ" + "ん")
            string.dropLast(1) + "ん"
        } else {
            string
        }

        // UI上で削除すべき文字数は、変換前のバッファ全体の文字数
        // 元のコードでは '1' に固定されていましたが、"ろn" (2文字) などを正しく置換するために、
        // 本来はこちらが意図した動作だと思われます。
        val toDelete = string.length

        // 確定した文字列と、削除すべき文字数を返す
        return Pair(toCommit, toDelete)
    }

    fun clear() {
        buffer.clear()
        surface.clear()
    }

    private companion object {
        const val CUSTOM_LAYOUT_SOKUON_CONSONANTS = "kstcpbdfghljmqrvwxyz"

        val PREFERRED_REVERSE_ROMAJI: Map<String, String> = mapOf(
            "か" to "ka",
            "じ" to "ji",
            "ふ" to "fu",
        )
    }
}

private const val DEFAULT_CUSTOM_ROMAJI_PUNCTUATION = "-~.,[]"
private const val CUSTOM_MULTI_CHAR_SOKUON_CONSONANTS = "kstcpbdfghljmqrvwxyz"

internal enum class CustomMultiCharAutoNMode {
    CUSTOM_SCREEN,
    CUSTOM_LAYOUT,
}

private fun Char.normalizeFullWidthLowercaseAscii(): Char =
    if (this in 'ａ'..'ｚ') (code - 0xFEE0).toChar() else this

private fun Char.isAsciiSymbol(): Boolean = this in '!'..'~' && !isLetterOrDigit()

private fun Char.isKanaOrPunctuation(): Boolean =
    this in 'ぁ'..'ゖ' || this in 'ァ'..'ヺ' || this in "ー、。！？…・"

internal fun hasPendingOrMatchingCustomRomajiRuleAt(
    text: String,
    index: Int,
    rules: Map<String, Pair<String, Int>>,
    multiCharRulePrefixes: Set<String>,
    maxKeyLength: Int,
): Boolean {
    val remaining = text.length - index
    val maxLen = minOf(maxKeyLength, remaining)
    for (len in maxLen downTo 2) {
        if (text.substring(index, index + len) in rules) {
            return true
        }
    }
    if (remaining < maxKeyLength && text.substring(index) in multiCharRulePrefixes) {
        // Hold back auto-n only while the pending suffix can survive verbatim until the next
        // keystroke; if any trailing part after 'n' matches a rule on its own, suppressing
        // auto-n would strand a literal 'n'.
        for (pos in (index + 1) until text.length) {
            val posMaxLen = minOf(maxKeyLength, text.length - pos)
            for (len in posMaxLen downTo 1) {
                if (text.substring(pos, pos + len) in rules) {
                    return false
                }
            }
        }
        return true
    }
    return false
}

private fun resolveCustomMultiCharCarryPrefix(
    existingInput: String,
    maxCarryLength: Int,
    multiCharRulePrefixes: Set<String>,
    allowAutoSokuon: Boolean,
    sokuonConsonants: String,
    allowAutoN: Boolean,
    normalizeFullWidthLowercase: Boolean,
): String {
    if (existingInput.isEmpty() || maxCarryLength <= 0) return ""
    for (length in minOf(existingInput.length, maxCarryLength) downTo 1) {
        val rawSuffix = existingInput.takeLast(length)
        val suffix = if (normalizeFullWidthLowercase) {
            buildString(length) { for (ch in rawSuffix) append(ch.normalizeFullWidthLowercaseAscii()) }
        } else {
            rawSuffix
        }
        val singleAscii = if (length == 1) suffix[0].normalizeFullWidthLowercaseAscii() else null
        if (
            suffix in multiCharRulePrefixes ||
            (singleAscii != null && (
                (allowAutoSokuon && singleAscii in sokuonConsonants) ||
                (allowAutoN && singleAscii == 'n')
            ))
        ) {
            return suffix
        }
    }
    return ""
}

/**
 * Follow the converter's automatic rules, longest match and consumption order. A shorter
 * alternative may cover the entire chord even though conversion would leave an unmapped letter.
 * Unmatched characters already present before [prefixLength] are not part of the new key.
 */
private fun canSegmentAsCustomRomajiChord(
    segment: String,
    prefixLength: Int,
    rules: Map<String, Pair<String, Int>>,
    multiCharRulePrefixes: Set<String>,
    ruleStartChars: Set<Char>,
    maxKeyLength: Int,
    allowAutoSokuon: Boolean,
    sokuonConsonants: String,
    allowAutoN: Boolean,
    autoNMode: CustomMultiCharAutoNMode,
    allowTrailingPrefix: Boolean = true,
): Boolean {
    var pos = 0
    var matchedRule = false
    while (pos < segment.length) {
        val current = segment[pos].normalizeFullWidthLowercaseAscii()
        val rawNext = segment.getOrNull(pos + 1)
        val next = rawNext?.normalizeFullWidthLowercaseAscii()
        val sokuon = allowAutoSokuon && current == next && current in sokuonConsonants
        val autoN = if (!allowAutoN || current != 'n' || rawNext == null || next == null) {
            false
        } else {
            when (autoNMode) {
                CustomMultiCharAutoNMode.CUSTOM_SCREEN -> {
                    (next in 'a'..'z' && next !in "aiueoyn") ||
                        ((rawNext in 'A'..'Z' || rawNext in 'Ａ'..'Ｚ') &&
                            rawNext in ruleStartChars &&
                            !hasPendingOrMatchingCustomRomajiRuleAt(
                                text = segment,
                                index = pos,
                                rules = rules,
                                multiCharRulePrefixes = multiCharRulePrefixes,
                                maxKeyLength = maxKeyLength,
                            ))
                }
                CustomMultiCharAutoNMode.CUSTOM_LAYOUT -> {
                    val followedByGeminatedY = next == 'y' &&
                        segment.getOrNull(pos + 2)?.normalizeFullWidthLowercaseAscii() == 'y'
                    if (next !in "aiueoyn" || followedByGeminatedY) {
                        val twoChar = segment.substring(pos, pos + 2)
                        followedByGeminatedY || (twoChar !in rules && twoChar !in multiCharRulePrefixes)
                    } else {
                        false
                    }
                }
            }
        }
        if (sokuon || autoN) {
            if (pos >= prefixLength) matchedRule = true
            pos++
            continue
        }

        val remaining = segment.length - pos
        var consumed = 0
        for (length in minOf(maxKeyLength, remaining) downTo 1) {
            val rule = rules[segment.substring(pos, pos + length)] ?: continue
            if (pos + length > prefixLength) matchedRule = true
            consumed = rule.second.coerceIn(1, remaining)
            break
        }
        if (consumed > 0) {
            pos += consumed
            continue
        }
        if (allowTrailingPrefix && remaining < maxKeyLength && segment.substring(pos) in multiCharRulePrefixes) {
            return true
        }
        if (pos >= prefixLength && !segment[pos].isKanaOrPunctuation()) {
            return allowTrailingPrefix && allowAutoN && matchedRule && remaining == 1 && current == 'n'
        }
        pos++
    }
    return matchedRule
}

/**
 * A multi-character key can be a literal snippet or a romaji chord. Match punctuation
 * in context: a period in "a." or "z." is intentional, one in "example.com" is not.
 * Mapped rules (including custom uppercase or symbol rules such as "A"->"や", "cA"->"きゃ",
 * and "x"->"っ" combined in "Ax") take precedence over literal preservation when the entire
 * multi-character output segments cleanly into active rules, while unmapped uppercase text,
 * URLs, Markdown prefixes, and CLI snippets remain literal.
 */
internal fun shouldConvertCustomMultiCharInRomajiMode(
    text: String,
    isShiftOrCapsActive: Boolean,
    existingInput: String,
    rules: Map<String, Pair<String, Int>>,
    multiCharRulePrefixes: Set<String>,
    maxCarryLength: Int,
    maxKeyLength: Int = maxCarryLength + 1,
    allowAutoSokuon: Boolean = true,
    sokuonConsonants: String = CUSTOM_MULTI_CHAR_SOKUON_CONSONANTS,
    allowAutoN: Boolean = false,
    autoNMode: CustomMultiCharAutoNMode = CustomMultiCharAutoNMode.CUSTOM_SCREEN,
    ruleStartChars: Set<Char>? = null,
    normalizeFullWidthLowercase: Boolean = true,
): Boolean {
    if (isShiftOrCapsActive || text.isEmpty()) return false
    val ruleKeys = rules.keys
    val lookup = buildString(text.length) {
        for (ch in text) append(ch.normalizeFullWidthLowercaseAscii())
    }
    if (text in ruleKeys || (normalizeFullWidthLowercase && lookup in ruleKeys)) return true
    if (lookup.any { it in 'a'..'z' } && lookup.all { it in 'a'..'z' || it.isKanaOrPunctuation() }) {
        return true
    }

    val effectiveRuleStartChars by lazy(LazyThreadSafetyMode.NONE) {
        ruleStartChars ?: ruleKeys.asSequence().filter { it.isNotEmpty() }.map { it[0] }.toSet()
    }
    val candidateText = if (normalizeFullWidthLowercase) lookup else text
    val chord = candidateText.trim { it.isKanaOrPunctuation() }
    if (chord.isNotEmpty()) {
        if (chord in ruleKeys && !(chord.length == 1 && chord[0] in DEFAULT_CUSTOM_ROMAJI_PUNCTUATION)) {
            return true // e.g. t'iー, Aっ
        }

        // Allow a mapped syllable or complete chord (optionally completing a pending prefix)
        // followed by one mapped punctuation key, e.g. a-, a;, A-, Ax-, c + A-, or c + Ax-.
        val last = chord.last()
        val stem = chord.dropLast(1)
        if (
            stem.isNotEmpty() &&
            last.isAsciiSymbol() &&
            last.toString() in ruleKeys &&
            stem.any { !it.isAsciiSymbol() }
        ) {
            if (stem in ruleKeys) return true
            val carryPrefix = if (candidateText.first() == stem.first()) {
                resolveCustomMultiCharCarryPrefix(
                    existingInput = existingInput,
                    maxCarryLength = maxCarryLength,
                    multiCharRulePrefixes = multiCharRulePrefixes,
                    allowAutoSokuon = allowAutoSokuon,
                    sokuonConsonants = sokuonConsonants,
                    allowAutoN = allowAutoN,
                    normalizeFullWidthLowercase = normalizeFullWidthLowercase,
                )
            } else {
                ""
            }
            if (carryPrefix.isNotEmpty() && (carryPrefix + stem) in ruleKeys) return true
            // Allow complete multi-token chords before one mapped punctuation key (e.g. Ax-,
            // c + Ax-, aっ-, ax-), while keeping longer pure-lowercase English prefixes such as
            // "data-", "meta-", "aria-", and "api-" literal unless the stem itself is a rule.
            val allowsMultiTokenPunctuationStem =
                stem.length <= 2 || stem.any { it.normalizeFullWidthLowercaseAscii() !in 'a'..'z' }
            if (
                allowsMultiTokenPunctuationStem &&
                stem.none { it.isWhitespace() || it.isISOControl() || it in DEFAULT_CUSTOM_ROMAJI_PUNCTUATION } &&
                canSegmentAsCustomRomajiChord(
                    segment = carryPrefix + stem,
                    prefixLength = carryPrefix.length,
                    rules = rules,
                    multiCharRulePrefixes = multiCharRulePrefixes,
                    ruleStartChars = effectiveRuleStartChars,
                    maxKeyLength = maxKeyLength,
                    allowAutoSokuon = allowAutoSokuon,
                    sokuonConsonants = sokuonConsonants,
                    allowAutoN = allowAutoN,
                    autoNMode = autoNMode,
                    allowTrailingPrefix = false,
                )
            ) {
                return true
            }
        }

        val first = chord.first()
        val rest = chord.drop(1)
        if (first.isAsciiSymbol() && rest.isNotEmpty()) {
            // Custom single-symbol shortcuts such as AZIK's ";" can precede a vowel.
            if (
                rest.all { it in 'a'..'z' } &&
                first !in DEFAULT_CUSTOM_ROMAJI_PUNCTUATION &&
                first.toString() in ruleKeys
            ) {
                return true
            }

            // A leading symbol may also complete a pending rule (d + 'yu, d + 'A, z + .a, z + .A).
            if (candidateText.first() == first) {
                fun continuesRule(prefix: String): Boolean {
                    if (prefix !in multiCharRulePrefixes) return false
                    val combined = prefix + chord
                    return combined in ruleKeys || combined in multiCharRulePrefixes ||
                        (prefix + first in ruleKeys && rest in ruleKeys)
                }
                for (length in minOf(existingInput.length, maxCarryLength) downTo 1) {
                    val suffix = existingInput.takeLast(length)
                    if (continuesRule(suffix)) return true
                    if (normalizeFullWidthLowercase) {
                        val normalized = buildString(length) {
                            for (ch in suffix) append(ch.normalizeFullWidthLowercaseAscii())
                        }
                        if (normalized != suffix && continuesRule(normalized)) return true
                    }
                }
            }
        }
    }

    // Decompose multi-char chords made of active rules (including custom uppercase/digit/symbol
    // rules like "A" + "x" -> "やっ" or pending "c" + "Ax" -> "きゃっ"), while keeping whitespace
    // and default ASCII punctuation literals (-, ~, ., ,, [, ]) untouched.
    if (candidateText.none { it.isWhitespace() || it.isISOControl() || it in DEFAULT_CUSTOM_ROMAJI_PUNCTUATION }) {
        // convertAppend only reprocesses the longest pending suffix. Trying a shorter suffix
        // or the standalone chord after a partial conversion would accept the wrong match.
        val prefix = resolveCustomMultiCharCarryPrefix(
            existingInput = existingInput,
            maxCarryLength = maxCarryLength,
            multiCharRulePrefixes = multiCharRulePrefixes,
            allowAutoSokuon = allowAutoSokuon,
            sokuonConsonants = sokuonConsonants,
            allowAutoN = allowAutoN,
            normalizeFullWidthLowercase = normalizeFullWidthLowercase,
        )
        return canSegmentAsCustomRomajiChord(
            segment = prefix + candidateText,
            prefixLength = prefix.length,
            rules = rules,
            multiCharRulePrefixes = multiCharRulePrefixes,
            ruleStartChars = effectiveRuleStartChars,
            maxKeyLength = maxKeyLength,
            allowAutoSokuon = allowAutoSokuon,
            sokuonConsonants = sokuonConsonants,
            allowAutoN = allowAutoN,
            autoNMode = autoNMode,
        )
    }

    return false
}
