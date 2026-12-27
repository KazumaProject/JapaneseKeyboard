package com.kazumaproject.markdownhelperkeyboard.ime_service

import java.io.File

internal fun qwertyContractSource(): String {
    val path = "src/main/java/com/kazumaproject/markdownhelperkeyboard/ime_service/IMEService.kt"
    return listOf(File("app", path), File(path)).first { it.isFile }.readText()
}

// The Fit listener can appear first. Start at the standard view registration, where
// the listener is either defined inline or returned by the shared listener factory.
internal fun String.standardQwertyListener(): String {
    val setup = indexOf("private fun configureQwertyView(")
    require(setup >= 0) { "Missing standard QWERTY setup" }
    val registration = indexOf("setOnQWERTYKeyListener(", setup)
    require(registration >= 0) { "Missing standard QWERTY listener registration" }
    return substring(registration).qwertyBlock("object : QWERTYKeyListener")
}

internal fun String.qwertyBlock(marker: String): String {
    val start = indexOf(marker)
    require(start >= 0) { "Missing $marker" }
    val open = indexOf('{', start)
    require(open >= 0) { "Missing body for $marker" }
    var depth = 0
    for (i in open until length) {
        when (this[i]) {
            '{' -> depth++
            '}' -> if (--depth == 0) return substring(open + 1, i)
        }
    }
    error("Unclosed body for $marker")
}
