package com.kazumaproject.markdownhelperkeyboard.zeroquery

import android.content.Context
import android.os.Looper
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.SurroundingText
import android.widget.EditText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.native_engine.ConverterNativeBridge
import com.kazumaproject.markdownhelperkeyboard.database.AppDatabase
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.ime_service.floating_dictionary.FloatingDictionaryEditText
import com.kazumaproject.markdownhelperkeyboard.repository.CustomZeroQueryRepository
import com.kazumaproject.markdownhelperkeyboard.repository.LearnBigramRepository
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ZeroQueryCategoryCommitTest {
    @Test
    fun onlyCurrentSuggestionsCommitAndCategoryOnlyTapSkipsBigramLearning() = withStation {
        service, _, connection, db, candidates, tap ->
        val supplement = candidates[2]
        tap(supplement.copy())
        assertEquals("渋谷駅", connection.editable.toString())
        // Observe only writes started by this tap. The service's other IO jobs include
        // preference collectors which intentionally live until the service is destroyed.
        val original = ReflectionHelpers.getField<CoroutineScope>(service, "ioScope")
        val writes = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            ReflectionHelpers.setField(service, "ioScope", writes)
            tap(supplement)
            runBlocking {
                withTimeout(5_000) { writes.coroutineContext.job.children.toList().joinAll() }
                assertEquals(0, db.learnBigramDao().countAll())
            }
        } finally {
            ReflectionHelpers.setField(service, "ioScope", original)
            writes.cancel()
        }
        assertEquals("渋谷駅に", connection.editable.toString())
        awaitLookup(service)
        assertEquals(
            ZeroQueryContext("に", previous = "渋谷駅"),
            ReflectionHelpers.getField<ZeroQueryContext>(service, "activeZeroQueryContext"),
        )
        assertNull(ReflectionHelpers.getField<String?>(service, "lastCommittedTokenForBigram"))
    }

    @Test
    fun forwardMoveAfterUnreportedCommitDiscardsTheOldCandidate() =
        withStation(suffix = "病院") { service, _, connection, _, candidates, tap ->
            connection.setSelection(5, 5)
            service.onUpdateSelection(3, 3, 5, 5, -1, -1)
            tap(candidates[1])
            assertEquals("渋谷駅病院", connection.editable.toString())
            assertNull(ReflectionHelpers.getField<ZeroQueryContext?>(service, "activeZeroQueryContext"))
        }

    @Test
    fun blindEditorRejectsAnUnrelatedForwardMove() =
        withStation(blind = true, suffix = "病院") { service, _, connection, _, candidates, tap ->
            connection.setSelection(5, 5)
            service.onUpdateSelection(3, 3, 5, 5, -1, -1)
            tap(candidates[1])
            assertEquals("渋谷駅病院", connection.editable.toString())
            assertNull(ReflectionHelpers.getField<ZeroQueryContext?>(service, "activeZeroQueryContext"))
        }

    @Test
    fun clippedWindowDoesNotConfuseAForwardMoveWithACommitEcho() =
        withStation(prefix = "病院".repeat(8), suffix = "病院") { service, _, connection, _, candidates, tap ->
            connection.setSelection(21, 21)
            service.onUpdateSelection(19, 19, 21, 21, -1, -1)
            tap(candidates[1])
            assertEquals("病院".repeat(8) + "渋谷駅病院", connection.editable.toString())
            assertNull(ReflectionHelpers.getField<ZeroQueryContext?>(service, "activeZeroQueryContext"))
        }

    @Test
    fun conversionShorteningThePreeditIsNotMistakenForABackwardMove() =
        withStation(composing = true) { service, _, connection, _, candidates, tap ->
            service.onUpdateSelection(5, 5, 3, 3, -1, -1)
            tap(candidates[1])
            assertEquals("渋谷駅まで", connection.editable.toString())
            awaitLookup(service)
        }

    @Test
    fun blindEditorCanConfirmAShorterReplacementFromItsComposingRange() =
        withStation(blind = true, composing = true) { service, _, connection, _, candidates, tap ->
            service.onUpdateSelection(5, 5, 3, 3, -1, -1)
            tap(candidates[1])
            assertEquals("渋谷駅まで", connection.editable.toString())
            awaitLookup(service)
        }

    @Test
    fun selectingTextInTheLocalDictionaryPreventsReplacingItFromTheOldStrip() =
        withStation(local = true) { service, editor, _, _, candidates, tap ->
            editor.setSelection(0, 2)
            tap(candidates[1])
            assertEquals("渋谷駅", editor.text.toString())
            assertNull(ReflectionHelpers.getField<ZeroQueryContext?>(service, "activeZeroQueryContext"))
        }

    @Test
    @Config(sdk = [30, 35])
    fun coalescedCommitAndForwardMoveDiscardTheOldCandidate() {
        // A move can land on another occurrence of the same text.
        for ((prefix, suffix) in listOf("" to "病院", "" to "渋谷駅", "病院".repeat(8) to "渋谷駅")) {
            withStation(prefix = prefix, suffix = suffix) { service, _, connection, _, candidates, tap ->
                val end = prefix.length + "渋谷駅".length + suffix.length
                connection.setSelection(end, end)
                service.onUpdateSelection(prefix.length, prefix.length, end, end, -1, -1)
                tap(candidates[1])
                assertEquals(prefix + "渋谷駅" + suffix, connection.editable.toString())
                assertNull(ReflectionHelpers.getField<ZeroQueryContext?>(service, "activeZeroQueryContext"))
            }
        }
    }

    @Test
    @Config(sdk = [30, 35])
    fun movingAfterAShorterCommitCanReturnToTheOriginalSelection() =
        withStation(composing = true, suffix = "病院") { service, _, connection, _, candidates, tap ->
            // The composing range disappeared, but the new caret is back at the old offset.
            connection.setSelection(5, 5)
            service.onUpdateSelection(5, 5, 5, 5, -1, -1)
            tap(candidates[1])
            assertEquals("渋谷駅病院", connection.editable.toString())
            assertNull(ReflectionHelpers.getField<ZeroQueryContext?>(service, "activeZeroQueryContext"))
        }

    @Test
    @Config(sdk = [30, 35])
    fun movingBeyondTheChainWhileBothCommitsAreUnreportedDiscardsItsCandidate() =
        withStation(suffix = "病院") { service, _, connection, _, candidates, tap ->
            tap(candidates[2])
            awaitLookup(service)
            val next = ReflectionHelpers.getField<List<Candidate>>(service, "zeroQueryCandidates").first()
            connection.setSelection(6, 6)
            service.onUpdateSelection(4, 4, 6, 6, -1, -1)
            tap(next)
            assertEquals("渋谷駅に病院", connection.editable.toString())
        }

    @Test
    @Config(sdk = [30, 35])
    fun movingBackToTheNounIsNotALateCommitEcho() {
        for (blind in listOf(false, true)) for (coalesced in listOf(false, true)) {
            withStation(blind = blind, composing = true) { service, _, connection, _, candidates, tap ->
                tap(candidates[2])
                awaitLookup(service)
                val next = ReflectionHelpers.getField<List<Candidate>>(service, "zeroQueryCandidates").first()
                if (coalesced) service.onUpdateSelection(5, 5, 4, 4, -1, -1)
                connection.setSelection(3, 3)
                service.onUpdateSelection(4, 4, 3, 3, -1, -1)
                tap(next)
                assertEquals("渋谷駅に", connection.editable.toString())
            }
        }
    }

    @Test
    @Config(sdk = [30, 35])
    fun shorteningThenChainingKeepsTheCurrentCandidateAcrossDelayedEchoes() {
        // しぶやえき (5) → 渋谷駅 (3) → 渋谷駅に (4) or 渋谷駅まで (5).
        fun verifyChain(particle: String, vararg echoes: Pair<Int, Int>, blind: Boolean = false) =
            withStation(blind = blind, composing = true) { service, _, connection, _, candidates, tap ->
                tap(candidates.single { it.string == particle })
                awaitLookup(service)
                val next = ReflectionHelpers.getField<List<Candidate>>(service, "zeroQueryCandidates").first()
                for ((old, new) in echoes) service.onUpdateSelection(old, old, new, new, -1, -1)
                tap(next)
                assertEquals("渋谷駅" + particle + next.commitText, connection.editable.toString())
                awaitLookup(service)
            }

        verifyChain("に", 5 to 3, 3 to 4)
        verifyChain("に", 3 to 4, 5 to 3)
        verifyChain("に", 5 to 4)
        verifyChain("まで", 5 to 3, 3 to 5)
        verifyChain("に", 5 to 3, 3 to 4, blind = true)
        verifyChain("に", 3 to 4, 5 to 3, blind = true)
        verifyChain("に", 5 to 4, blind = true)
    }

    @Test
    @Config(sdk = [30, 35])
    fun blindEditorCanCoalesceTwoInsertionsWithoutAComposingRange() =
        withStation(blind = true) { service, _, connection, _, candidates, tap ->
            tap(candidates[2])
            awaitLookup(service)
            val next = ReflectionHelpers.getField<List<Candidate>>(service, "zeroQueryCandidates").first()
            service.onUpdateSelection(0, 0, 4, 4, -1, -1)
            tap(next)
            assertEquals("渋谷駅に" + next.commitText, connection.editable.toString())
            awaitLookup(service)
        }

    @Test
    @Config(sdk = [30, 35])
    fun aShortWindowWithoutAnOffsetCannotSupplyTheAbsoluteCommitEnd() {
        withStation(prefix = "病院".repeat(8), suffix = "病院", cropped = true) {
            service, _, connection, _, candidates, tap ->
            service.onUpdateSelection(16, 16, 19, 19, -1, -1)
            tap(candidates[1])
            assertEquals("病院".repeat(8) + "渋谷駅まで病院", connection.editable.toString())
            awaitLookup(service)
        }
    }

    private fun withStation(
        local: Boolean = false,
        blind: Boolean = false,
        cropped: Boolean = false,
        composing: Boolean = false,
        prefix: String = "",
        suffix: String = "",
        verify: (IMEService, EditText, BaseInputConnection, AppDatabase, List<Candidate>, (Candidate) -> Unit) -> Unit,
    ) {
        assumeTrue("Host libconverter_native not built", ConverterNativeBridge.isAvailable)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val controller = Robolectric.buildService(IMEService::class.java).create()
        val service = controller.get()
        val editor = FloatingDictionaryEditText(context)
        val connection = if (blind) {
            object : BaseInputConnection(editor, true) {
                override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int): SurroundingText? = null
                override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? = null
            }
        } else if (cropped) {
            object : BaseInputConnection(editor, true) {
                override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? =
                    super.getTextBeforeCursor(minOf(3, n), flags)

                override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int): SurroundingText {
                    val text = getTextBeforeCursor(beforeLength, flags) ?: ""
                    return SurroundingText(text, text.length, text.length, -1)
                }
            }
        } else BaseInputConnection(editor, true)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            if (local) {
                val change = IMEService::class.java.getDeclaredMethod(
                    "onDictionaryEditorSelectionChanged", EditText::class.java,
                    Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                ).apply { isAccessible = true }
                editor.onSelectionChangedListener = { target, start, end -> change.invoke(service, target, start, end) }
                IMEService::class.java.getDeclaredMethod("switchDictionaryInputTarget", EditText::class.java)
                    .apply { isAccessible = true }.invoke(service, editor)
            } else {
                ReflectionHelpers.setField(service, "mStartedInputConnection", connection)
                if (suffix.isNotEmpty()) {
                    connection.commitText(prefix + suffix, 1)
                    connection.setSelection(prefix.length, prefix.length)
                }
                if (composing) {
                    connection.setComposingText("しぶやえき", 1)
                    service.onUpdateSelection(0, 0, 5, 5, 0, 5)
                }
            }
            ReflectionHelpers.setField(service, "zeroQuerySuggestionPreference", true)
            ReflectionHelpers.setField(service, "isLearnDictionaryMode", true)
            ReflectionHelpers.setField(service, "isPrivateMode", false)
            service.learnRepository = LearnRepository(db.learnDao())
            service.learnBigramRepository = LearnBigramRepository(db.learnBigramDao())
            service.customZeroQueryRepository = CustomZeroQueryRepository(db.customZeroQueryDao())
            val commit = IMEService::class.java.getDeclaredMethod(
                "commitCandidateWithZeroQuery", String::class.java, String::class.java, Candidate::class.java,
            ).apply { isAccessible = true }
            val consume = IMEService::class.java.getDeclaredMethod("consumePendingZeroQueryAfterCommit")
                .apply { isAccessible = true }
            val tap = IMEService::class.java.getDeclaredMethod("commitZeroQueryCandidate", Candidate::class.java)
                .apply { isAccessible = true }
            val station = Candidate("渋谷駅", 1, 5u, 0, yomi = "しぶやえき")
            commit.invoke(service, station.string, station.yomi, station)
            consume.invoke(service)
            awaitLookup(service)
            val candidates = ReflectionHelpers.getField<List<Candidate>>(service, "zeroQueryCandidates")
            assertEquals(listOf("から", "まで", "に"), candidates.take(3).map { it.string })
            verify(service, editor, connection, db, candidates) { candidate -> tap.invoke(service, candidate) }
        } finally {
            controller.destroy()
            db.close()
        }
    }

    private fun awaitLookup(service: IMEService) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(500) {
            main.idle()
            val job = ReflectionHelpers.getField<Job?>(service, "zeroQueryLookupJob")
            if (job == null || job.isCompleted) return
            Thread.sleep(10)
        }
        error("Zero-query lookup did not finish")
    }
}
