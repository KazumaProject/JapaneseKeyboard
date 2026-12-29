package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.Context
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoCloseOpeningBracketBehaviorTest {

    private fun createEditor(initial: String = "", selStart: Int = initial.length, selEnd: Int = selStart): Pair<EditText, InputConnection> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val editText = EditText(context).apply {
            setText(initial)
            setSelection(selStart, selEnd)
        }
        val conn = requireNotNull(editText.onCreateInputConnection(EditorInfo()))
        return editText to conn
    }

    private fun commitPair(conn: InputConnection, open: Char, close: Char) {
        conn.beginBatchEdit()
        try {
            assertTrue(conn.commitText(close.toString(), 0))
            assertTrue(conn.commitText(open.toString(), 1))
        } finally {
            conn.endBatchEdit()
        }
    }

    @Test
    fun insertsMatchingPairAndLeavesCursorInside() {
        val (editText, conn) = createEditor()
        val pair = requireNotNull(AutoCloseOpeningBracketPolicy.resolvePair("("))
        commitPair(conn, pair.open, pair.close)

        assertEquals("()", editText.text.toString())
        assertEquals(1, editText.selectionStart)
        assertEquals(1, editText.selectionEnd)

        conn.commitText("abc", 1)
        assertEquals("(abc)", editText.text.toString())
        assertEquals(4, editText.selectionStart)
    }

    @Test
    fun supportsNestedPairsJapaneseBracketsExistingPrefixAndSelectionReplacement() {
        val (nested, nestedConn) = createEditor()
        commitPair(nestedConn, '(', ')')
        commitPair(nestedConn, '(', ')')
        assertEquals("(())", nested.text.toString())
        assertEquals(2, nested.selectionStart)

        val (jp, jpConn) = createEditor()
        commitPair(jpConn, '「', '」')
        assertEquals("「」", jp.text.toString())
        assertEquals(1, jp.selectionStart)

        val (prefix, prefixConn) = createEditor("foo")
        commitPair(prefixConn, '(', ')')
        assertEquals("foo()", prefix.text.toString())
        assertEquals(4, prefix.selectionStart)

        val (sel, selConn) = createEditor("hello world", selStart = 6, selEnd = 11)
        commitPair(selConn, '[', ']')
        assertEquals("hello []", sel.text.toString())
        assertEquals(7, sel.selectionStart)
        assertEquals(7, sel.selectionEnd)
    }
}
