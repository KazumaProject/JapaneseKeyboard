package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.preference.PreferenceManager
import com.kazumaproject.markdownhelperkeyboard.ime_service.di.KanaKanjiEngineEntryPoint
import com.kazumaproject.markdownhelperkeyboard.joint_ime.CandidateRerankerProvider
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * Extracts compressed bundled dictionary caches (and optional Nazuna GGUF file copy) into
 * app-private storage without decoding tries or loading models into RAM.
 */
internal class DictionaryPrewarmCoordinator(
    private val prepareCoreCache: suspend () -> Boolean,
    private val shouldPrewarmEnglish: () -> Boolean,
    private val prepareEnglishCache: suspend () -> Boolean,
    private val shouldPrewarmNazuna: () -> Boolean,
    private val prepareNazunaModel: () -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    data class Outcome(
        val corePrepared: Boolean,
        val englishPrepared: Boolean,
        val nazunaPrepared: Boolean,
        val timedOut: Boolean,
    )

    suspend fun prewarmAll(timeoutMs: Long = DEFAULT_TIMEOUT_MS): Outcome {
        var corePrepared = false
        var englishPrepared = false
        var nazunaPrepared = false

        val completed = withTimeoutOrNull(timeoutMs) {
            withContext(ioDispatcher) {
                corePrepared = runStep("core dictionary cache") { prepareCoreCache() } == true
                if (shouldPrewarmEnglish()) {
                    englishPrepared = runStep("English dictionary cache") { prepareEnglishCache() } == true
                }
                if (shouldPrewarmNazuna()) {
                    nazunaPrepared = runStep("Nazuna model asset") {
                        prepareNazunaModel()
                        true
                    } == true
                }
            }
            true
        }

        return Outcome(
            corePrepared = corePrepared,
            englishPrepared = englishPrepared,
            nazunaPrepared = nazunaPrepared,
            timedOut = completed == null,
        )
    }

    private suspend inline fun <T> runStep(label: String, block: () -> T): T? = try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        Timber.w(error, "Post-update prewarm failed for %s", label)
        null
    }

    companion object {
        // Stay safely below Android's 10-second BroadcastReceiver ANR window.
        internal const val DEFAULT_TIMEOUT_MS = 8_500L
    }
}

/**
 * Runs immediately after an app update (`ACTION_MY_PACKAGE_REPLACED`) so compressed release
 * dictionaries are already extracted and verified before the user opens the keyboard.
 */
class DictionaryPrewarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                val entryPoint = EntryPointAccessors.fromApplication(
                    appContext,
                    KanaKanjiEngineEntryPoint::class.java,
                )
                val reader = entryPoint.dictionaryBinaryReader()
                val prefs = PreferenceManager.getDefaultSharedPreferences(appContext)
                val coordinator = DictionaryPrewarmCoordinator(
                    prepareCoreCache = { reader.prepareBundledCoreCache() },
                    shouldPrewarmEnglish = {
                        prefs.getBoolean(PREF_ENGLISH_PREDICTION_ENABLE, true)
                    },
                    prepareEnglishCache = { reader.prepareBundledEnglishCache() },
                    shouldPrewarmNazuna = {
                        CandidateRerankerProvider.isSupported &&
                            prefs.getBoolean(PREF_JOINT_IME_RERANKER_ENABLE, true)
                    },
                    prepareNazunaModel = {
                        CandidateRerankerProvider.ensureModelReady(appContext)
                    },
                )
                val outcome = coordinator.prewarmAll()
                Timber.i(
                    "Post-update dictionary prewarm finished: core=%s english=%s nazuna=%s timedOut=%s",
                    outcome.corePrepared,
                    outcome.englishPrepared,
                    outcome.nazunaPrepared,
                    outcome.timedOut,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                Timber.w(error, "Post-update dictionary prewarm aborted")
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val PREF_ENGLISH_PREDICTION_ENABLE = "english_prediction_enable_preference"
        const val PREF_JOINT_IME_RERANKER_ENABLE = "enable_joint_ime_reranker_preference"
    }
}
