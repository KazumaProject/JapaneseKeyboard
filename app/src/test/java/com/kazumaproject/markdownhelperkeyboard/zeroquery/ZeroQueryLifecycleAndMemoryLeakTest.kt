package com.kazumaproject.markdownhelperkeyboard.zeroquery

import android.content.Context
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramDao
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnBigramEntity
import com.kazumaproject.markdownhelperkeyboard.repository.LearnBigramRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ZeroQueryLifecycleAndMemoryLeakTest {

    @Test
    fun lazyZeroQueryProvider_releasesDictionaryMemoryForGarbageCollection() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val holder = LazyZeroQueryProvider {
            ZeroQueryProvider(AndroidZeroQueryAssetReader(context.assets))
        }
        var strongProvider: ZeroQueryProvider? = holder.getIfEnabled(enabled = true)
        // Force actual initialization of internal dictionaries (~2.4 MiB)
        assertTrue(strongProvider!!.lookup("ご確認").isNotEmpty())
        val providerWeakRef = WeakReference(strongProvider)
        strongProvider = null

        holder.release()
        forceGc()

        assertNull("ZeroQueryProvider must be eligible for GC after release()", providerWeakRef.get())
    }

    @Test
    fun imeService_doesNotLeakTargetEditTextOrInputConnectionAcrossZeroQueryAndDestroy() {
        val controller = Robolectric.buildService(IMEService::class.java).create()
        val service = controller.get()

        fun createAndTriggerTransientEditor(): Pair<WeakReference<EditText>, WeakReference<InputConnection>> {
            val editText = EditText(ApplicationProvider.getApplicationContext()).apply {
                setText("いつもありがとう")
                setSelection(length())
            }
            val ic = BaseInputConnection(editText, true)
            IMEService::class.java.getDeclaredField("dictionaryInputConnection").apply {
                isAccessible = true
                set(service, ic)
            }
            IMEService::class.java.getDeclaredField("dictionaryInputEditor").apply {
                isAccessible = true
                set(service, editText)
            }
            IMEService::class.java.getDeclaredField("dictionaryEditorInfo").apply {
                isAccessible = true
                set(service, EditorInfo())
            }
            IMEService::class.java.getDeclaredField("zeroQuerySuggestionPreference").apply {
                isAccessible = true
                set(service, true)
            }
            val rememberMethod = IMEService::class.java.getDeclaredMethod(
                "rememberZeroQueryKeyAfterCommit",
                String::class.java,
            ).apply { isAccessible = true }
            val consumeMethod = IMEService::class.java.getDeclaredMethod(
                "consumePendingZeroQueryAfterCommit"
            ).apply { isAccessible = true }

            rememberMethod.invoke(service, "ありがとう")
            consumeMethod.invoke(service)

            // Detach editor from service before coroutine settles / teardown
            IMEService::class.java.getDeclaredField("dictionaryInputConnection").apply {
                isAccessible = true
                set(service, null)
            }
            IMEService::class.java.getDeclaredField("dictionaryInputEditor").apply {
                isAccessible = true
                set(service, null)
            }
            IMEService::class.java.getDeclaredField("dictionaryEditorInfo").apply {
                isAccessible = true
                set(service, null)
            }
            return WeakReference(editText) to WeakReference(ic)
        }

        val (editorRef, icRef) = createAndTriggerTransientEditor()
        controller.destroy()
        forceGc()

        assertNull("Detached EditText must not be leaked by zero-query lookup job", editorRef.get())
        assertNull("Detached InputConnection must not be leaked by zero-query lookup job", icRef.get())
    }

    @Test
    fun chainingPolicy_chainsNonTerminalPhrasesAndStopsAtTerminalPredicatesOrIncognito() {
        val service = Robolectric.buildService(IMEService::class.java).get()
        val shouldChain = IMEService::class.java.getDeclaredMethod(
            "shouldChainAfterZeroQueryCommit",
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }

        // Non-terminal continuations chain cleanly
        assertTrue(shouldChain.invoke(service, "ありがとう", "いつも") as Boolean)
        assertTrue(shouldChain.invoke(service, "のほど", "ご確認") as Boolean)
        assertTrue(shouldChain.invoke(service, "降って", "雨が") as Boolean)

        // Terminal polite predicates, punctuation, emoji, and self-loops stop the chain
        assertFalse(shouldChain.invoke(service, "です", "日本語") as Boolean)
        assertFalse(shouldChain.invoke(service, "ございます", "ありがとう") as Boolean)
        assertFalse(shouldChain.invoke(service, "よろしくお願いいたします", "ほど") as Boolean)
        assertFalse(shouldChain.invoke(service, "ください", "ご確認") as Boolean)
        assertFalse(shouldChain.invoke(service, "。", "です") as Boolean)
        assertFalse(shouldChain.invoke(service, "😊", "ありがとう") as Boolean)
        assertFalse(shouldChain.invoke(service, "ありがとう", "ありがとう") as Boolean)

        // Backward cursor movement must never be suppressed by commit echo counter
        IMEService::class.java.getDeclaredField("zeroQueryVisible").apply {
            isAccessible = true
            set(service, true)
        }
        IMEService::class.java.getDeclaredField("zeroQuerySelectionUpdateSuppressCount").apply {
            isAccessible = true
            set(service, 1)
        }
        val handleUpdate = IMEService::class.java.getDeclaredMethod(
            "handleZeroQueryOnUpdateSelection",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }

        // User moves cursor backwards from 5 to 2 -> must clear zeroQueryVisible immediately!
        handleUpdate.invoke(service, 5, 5, 2, 2)
        val visibleAfterBackwardMove = IMEService::class.java.getDeclaredField("zeroQueryVisible").apply {
            isAccessible = true
        }.getBoolean(service)
        assertFalse(visibleAfterBackwardMove)

        // Incognito mode (`isPrivateMode = true`) must NOT record tapped zero-query bigrams
        val recordedRows = mutableListOf<LearnBigramEntity>()
        val recordingRepo = LearnBigramRepository(
            object : LearnBigramDao {
                override suspend fun insert(entry: LearnBigramEntity) {
                    recordedRows += entry
                }
                override suspend fun update(entry: LearnBigramEntity) = Unit
                override suspend fun findExact(prevOut: String, nextInput: String, nextOut: String): LearnBigramEntity? = null
                override suspend fun findByPrevOut(prevOut: String, limit: Int): List<LearnBigramEntity> = emptyList()
                override suspend fun findByPrevOutAndNextInput(prevOut: String, nextInput: String, limit: Int): List<LearnBigramEntity> = emptyList()
                override suspend fun countAll(): Int = recordedRows.size
                override suspend fun deleteByPrevAndNextOut(prevOut: String, nextOut: String): Int = 0
                override suspend fun deleteByNextInputAndNextOut(nextInput: String, nextOut: String): Int = 0
                override suspend fun deleteAll() = Unit
                override suspend fun deleteOldestLowUsage(limit: Int): Int = 0
            }
        )
        IMEService::class.java.getDeclaredField("learnBigramRepository").apply {
            isAccessible = true
            set(service, recordingRepo)
        }
        IMEService::class.java.getDeclaredField("isPrivateMode").apply {
            isAccessible = true
            set(service, true)
        }
        val recordMethod = IMEService::class.java.getDeclaredMethod(
            "recordZeroQueryTapBigramIfAllowed",
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        recordMethod.invoke(service, "ご確認", "お願いします")
        assertEquals(0, recordedRows.size)

        // Even when not in private mode, tapping punctuation/emoji must NOT insert into LearnBigramRepository,
        // and sentence-ending punctuation ('。') must reset lastCommittedTokenForBigram!
        IMEService::class.java.getDeclaredField("isPrivateMode").apply {
            isAccessible = true
            set(service, false)
        }
        val lastBigramField = IMEService::class.java.getDeclaredField("lastCommittedTokenForBigram").apply {
            isAccessible = true
            set(service, "お疲れ様です")
        }
        recordMethod.invoke(service, "お疲れ様です", "。")
        assertEquals("Punctuation tap must not pollute LearnBigramRepository", 0, recordedRows.size)
        assertNull("Sentence-ending '。' must clear conversion bigram context", lastBigramField.get(service))
        recordMethod.invoke(service, "ありがとう", "😊")
        assertEquals("Emoji tap must not pollute LearnBigramRepository", 0, recordedRows.size)
    }

    @Test
    fun terminalInputConnection_preservesTrigramHistoryAcrossTypingAndClearsOnMutation() {
        val service = Robolectric.buildService(IMEService::class.java).create().get()
        // Simulate a terminal InputConnection whose getTextBeforeCursor always returns ""
        val blindEditor = EditText(ApplicationProvider.getApplicationContext())
        val blindIc = object : BaseInputConnection(blindEditor, false) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""
        }
        IMEService::class.java.getDeclaredField("dictionaryInputConnection").apply {
            isAccessible = true
            set(service, blindIc)
        }
        IMEService::class.java.getDeclaredField("dictionaryEditorInfo").apply {
            isAccessible = true
            set(service, EditorInfo())
        }
        IMEService::class.java.getDeclaredField("zeroQuerySuggestionPreference").apply {
            isAccessible = true
            set(service, true)
        }

        val remember = IMEService::class.java.getDeclaredMethod(
            "rememberZeroQueryKeyAfterCommit",
            String::class.java,
        ).apply { isAccessible = true }
        val consume = IMEService::class.java.getDeclaredMethod(
            "consumePendingZeroQueryAfterCommit"
        ).apply { isAccessible = true }
        val clearAll = IMEService::class.java.getDeclaredMethod(
            "clearZeroQueryAllState",
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val invalidate = IMEService::class.java.getDeclaredMethod(
            "invalidateZeroQueryForEditorMutation"
        ).apply { isAccessible = true }
        val lastKeyField = IMEService::class.java.getDeclaredField("lastZeroQueryCommittedKey").apply {
            isAccessible = true
        }

        // 1. User commits "いつも"
        remember.invoke(service, "いつも")
        consume.invoke(service)
        assertEquals("いつも", lastKeyField.get(service))

        // 2. User starts typing the next word (which calls clearZeroQueryAllState(false))
        clearAll.invoke(service, false)
        // Committed history must survive typing so the upcoming commit can form a 3-gram!
        assertEquals("いつも", lastKeyField.get(service))

        // 3. Editor deletion mutation immediately wipes the committed history
        invalidate.invoke(service)
        assertNull(lastKeyField.get(service))
    }

    @Test
    fun chainedZeroQueryCommit_carriesOverInFlightEchoSuppressionAcrossRemoteIpc() {
        val service = Robolectric.buildService(IMEService::class.java).create().get()
        val remoteEditor = EditText(ApplicationProvider.getApplicationContext()).apply {
            setText("いつも")
            setSelection(length())
        }
        val remoteIc = BaseInputConnection(remoteEditor, true)
        org.robolectric.util.ReflectionHelpers.setField(service, "mStartedInputConnection", remoteIc)
        org.junit.Assert.assertSame(remoteIc, service.currentInputConnection)

        IMEService::class.java.getDeclaredField("zeroQuerySuggestionPreference").apply {
            isAccessible = true
            set(service, true)
        }
        val chainedCandidate = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
            string = "ありがとう",
            type = ZERO_QUERY_CANDIDATE_TYPE,
            length = 5u,
            score = 3900,
            yomi = "ありがとう",
        )
        IMEService::class.java.getDeclaredField("zeroQueryCandidates").apply {
            isAccessible = true
            set(service, listOf(chainedCandidate))
        }
        IMEService::class.java.getDeclaredField("zeroQueryVisible").apply {
            isAccessible = true
            set(service, true)
        }
        IMEService::class.java.getDeclaredField("activeZeroQueryTriggerKey").apply {
            isAccessible = true
            set(service, "いつも")
        }
        val suppressField = IMEService::class.java.getDeclaredField("zeroQuerySelectionUpdateSuppressCount").apply {
            isAccessible = true
            // Echo #1 from committing "いつも" is still in flight in Binder IPC!
            setInt(service, 1)
        }

        val commitCandidate = IMEService::class.java.getDeclaredMethod(
            "commitZeroQueryCandidate",
            com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate::class.java,
        ).apply { isAccessible = true }
        val handleUpdate = IMEService::class.java.getDeclaredMethod(
            "handleZeroQueryOnUpdateSelection",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }

        commitCandidate.invoke(service, chainedCandidate)
        // Carry-over (1) + new commit echo (1) = 2 in-flight forward echoes tolerated!
        assertEquals(2, suppressField.getInt(service))

        // Echo #1 (0 -> 3) and Echo #2 (3 -> 8) arrive back-to-back without wiping out the chained lookup!
        handleUpdate.invoke(service, 0, 0, 3, 3)
        assertEquals(1, suppressField.getInt(service))
        handleUpdate.invoke(service, 3, 3, 8, 8)
        assertEquals(0, suppressField.getInt(service))

        // Tapping a terminal predicate ("です") respects zeroQueryIncludeParticlesAndPunctuation toggle
        val terminalCand = com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate(
            string = "です",
            type = ZERO_QUERY_CANDIDATE_TYPE,
            length = 2u,
            score = 3900,
            yomi = "です",
        )
        val includePpField = IMEService::class.java.getDeclaredField("zeroQueryIncludeParticlesAndPunctuation").apply {
            isAccessible = true
        }
        val activeTriggerField = IMEService::class.java.getDeclaredField("activeZeroQueryTriggerKey").apply {
            isAccessible = true
        }

        // When OFF: tapping "です" immediately clears active trigger without offering punctuation
        includePpField.setBoolean(service, false)
        IMEService::class.java.getDeclaredField("zeroQueryCandidates").apply {
            isAccessible = true
            set(service, listOf(terminalCand))
        }
        IMEService::class.java.getDeclaredField("zeroQueryVisible").apply {
            isAccessible = true
            set(service, true)
        }
        activeTriggerField.set(service, "お疲れ様")
        commitCandidate.invoke(service, terminalCand)
        assertNull(activeTriggerField.get(service))

        // When ON: tapping "です" schedules the one-step punctuation follow-up on remote editor
        includePpField.setBoolean(service, true)
        IMEService::class.java.getDeclaredField("zeroQueryCandidates").apply {
            isAccessible = true
            set(service, listOf(terminalCand))
        }
        IMEService::class.java.getDeclaredField("zeroQueryVisible").apply {
            isAccessible = true
            set(service, true)
        }
        activeTriggerField.set(service, "お疲れ様")
        commitCandidate.invoke(service, terminalCand)
        assertEquals("です", activeTriggerField.get(service))

        // Live runtime toggle OFF filters already-held particle/punctuation candidates immediately,
        // and extractClauseBeforeCommittedKeyOnMain never splits UTF-16 surrogate pairs!
        val candsField = IMEService::class.java.getDeclaredField("zeroQueryCandidates").apply {
            isAccessible = true
            set(
                service,
                listOf(
                    com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate("。", ZERO_QUERY_CANDIDATE_TYPE, 1u, 3100),
                    com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate("は", ZERO_QUERY_CANDIDATE_TYPE, 1u, 2400),
                    com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate("から", ZERO_QUERY_CANDIDATE_TYPE, 2u, 2200),
                    com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate("食べる", ZERO_QUERY_CANDIDATE_TYPE, 3u, 1874),
                )
            )
        }
        val updatePpPref = IMEService::class.java.getDeclaredMethod(
            "updateZeroQueryParticlesAndPunctuationPreference",
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        updatePpPref.invoke(service, false)
        @Suppress("UNCHECKED_CAST")
        val remainingAfterOff = (candsField.get(service) as List<com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate>)
            .map { it.string }
        assertEquals(listOf("食べる"), remainingAfterOff)

        // Live runtime toggle while isInputViewActive == true must NOT arm phantom IPC commit-echo suppression
        // and must preserve activeZeroQueryPreviousKey without self-doubling lastZeroQueryCommittedKey!
        IMEService::class.java.getDeclaredField("isInputViewActive").apply {
            isAccessible = true
            setBoolean(service, true)
        }
        val blindRemoteEditor = EditText(ApplicationProvider.getApplicationContext())
        val blindRemoteIc = object : BaseInputConnection(blindRemoteEditor, false) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""
        }
        org.robolectric.util.ReflectionHelpers.setField(service, "mStartedInputConnection", blindRemoteIc)
        suppressField.setInt(service, 0)
        activeTriggerField.set(service, "ありがとう")
        val activePrevField = IMEService::class.java.getDeclaredField("activeZeroQueryPreviousKey").apply {
            isAccessible = true
            set(service, "いつも")
        }
        val lastCommittedKeyField = IMEService::class.java.getDeclaredField("lastZeroQueryCommittedKey").apply {
            isAccessible = true
            set(service, "ありがとう")
        }
        updatePpPref.invoke(service, true)
        assertEquals(
            "Live preference re-query must not arm phantom selection echo suppression",
            0,
            suppressField.getInt(service),
        )
        assertEquals(
            "Live preference re-query must preserve original previousKey on blind InputConnection",
            "いつも",
            activePrevField.get(service),
        )
        assertEquals("ありがとう", lastCommittedKeyField.get(service))

        // Idle memory release when input view is inactive immediately frees zeroQueryProviderHolder
        val holderField = IMEService::class.java.getDeclaredField("zeroQueryProviderHolder").apply {
            isAccessible = true
        }
        val holder = holderField.get(service) as LazyZeroQueryProvider
        assertNotNull(holder.getIfEnabled(enabled = true))
        assertTrue(holder.isInitialized)
        IMEService::class.java.getDeclaredField("isInputViewActive").apply {
            isAccessible = true
            setBoolean(service, false)
        }
        val releaseIdle = IMEService::class.java.getDeclaredMethod(
            "releaseIdleMemoryNow",
            String::class.java,
            kotlin.coroutines.Continuation::class.java,
        ).apply { isAccessible = true }
        kotlinx.coroutines.runBlocking {
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                releaseIdle.invoke(service, "test_idle", cont)
            }
        }
        assertFalse("Idle memory release must free resident ZeroQueryProvider", holder.isInitialized)

        val fullTextBeforeCursor = "😊あいうえおかきくいつもありがとう" // prefix length = 13 -> 13 - 12 = index 1 (low surrogate of 😊!)
        val emojiEditor = EditText(ApplicationProvider.getApplicationContext())
        val emojiIc = object : BaseInputConnection(emojiEditor, false) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence =
                fullTextBeforeCursor.takeLast(n)
        }
        val extractClause = IMEService::class.java.getDeclaredMethod(
            "extractClauseBeforeCommittedKeyOnMain",
            InputConnection::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val extracted = extractClause.invoke(service, emojiIc, "ありがとう") as String?
        assertEquals("あいうえおかきくいつも", extracted)
        assertFalse(extracted!![0].isSurrogate())
    }

    private fun forceGc() {
        repeat(4) {
            Runtime.getRuntime().gc()
            System.runFinalization()
            Thread.sleep(25)
        }
    }
}
