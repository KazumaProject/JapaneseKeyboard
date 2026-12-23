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

    private fun withStation(
        local: Boolean = false,
        blind: Boolean = false,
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
