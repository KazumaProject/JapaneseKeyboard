package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private val prepareNazunaModel: suspend () -> Boolean,
    private val shouldPrewarmClassified: () -> Boolean = { false },
    private val prepareClassifiedCache: suspend () -> Boolean = { false },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    data class Outcome(
        val corePrepared: Boolean,
        val englishPrepared: Boolean,
        val nazunaPrepared: Boolean,
        val classifiedPrepared: Boolean = false,
    )

    suspend fun prewarmAll(): Outcome = withContext(ioDispatcher) {
        currentCoroutineContext().ensureActive()
        val corePrepared = runStep("core dictionary cache") { prepareCoreCache() } == true

        currentCoroutineContext().ensureActive()
        val classifiedPrepared = if (shouldPrewarmClassified()) {
            runStep("classified dictionary cache") { prepareClassifiedCache() } == true
        } else {
            false
        }

        currentCoroutineContext().ensureActive()
        val englishPrepared = if (shouldPrewarmEnglish()) {
            runStep("English dictionary cache") { prepareEnglishCache() } == true
        } else {
            false
        }

        currentCoroutineContext().ensureActive()
        val nazunaPrepared = if (shouldPrewarmNazuna()) {
            runStep("Nazuna model asset") { prepareNazunaModel() } == true
        } else {
            false
        }

        Outcome(
            corePrepared = corePrepared,
            englishPrepared = englishPrepared,
            nazunaPrepared = nazunaPrepared,
            classifiedPrepared = classifiedPrepared,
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
}

/**
 * Receives `ACTION_MY_PACKAGE_REPLACED` and immediately hands off dictionary extraction to
 * [DictionaryPrewarmJobService] via [JobScheduler] so the broadcast returns synchronously without
 * risking a BroadcastReceiver ANR on slow storage.
 */
class DictionaryPrewarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val scheduled = DictionaryPrewarmJobService.schedule(context.applicationContext)
        Timber.i("Post-update dictionary prewarm job scheduled=%s", scheduled)
    }
}

/**
 * Runs post-update dictionary cache extraction outside the BroadcastReceiver timeout window.
 */
class DictionaryPrewarmJobService : JobService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private var prewarmJob: Job? = null
    private var activeRunId: Long = 0L
    private var nextRunId: Long = 0L

    internal var mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
    internal var coordinatorFactory: (Context) -> DictionaryPrewarmCoordinator = ::defaultCoordinator
    internal var finishJobCallback: (JobParameters, Boolean) -> Unit = { params, wantsReschedule ->
        jobFinished(params, wantsReschedule)
    }

    override fun onStartJob(params: JobParameters): Boolean {
        val runId: Long
        val previousJob: Job?
        synchronized(stateLock) {
            previousJob = prewarmJob
            runId = ++nextRunId
            activeRunId = runId
        }
        previousJob?.cancel()
        val appContext = applicationContext
        val launched = serviceScope.launch {
            try {
                val outcome = coordinatorFactory(appContext).prewarmAll()
                Timber.i(
                    "Post-update dictionary prewarm finished: core=%s classified=%s english=%s nazuna=%s",
                    outcome.corePrepared,
                    outcome.classifiedPrepared,
                    outcome.englishPrepared,
                    outcome.nazunaPrepared,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                Timber.w(error, "Post-update dictionary prewarm aborted")
            } finally {
                withContext(NonCancellable + mainDispatcher) {
                    val shouldFinish = synchronized(stateLock) {
                        if (activeRunId == runId) {
                            activeRunId = 0L
                            prewarmJob = null
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldFinish) {
                        finishJobCallback(params, false)
                    }
                }
            }
        }
        val cancelImmediately = synchronized(stateLock) {
            if (activeRunId == runId) {
                prewarmJob = launched
                false
            } else {
                true
            }
        }
        if (cancelImmediately) {
            launched.cancel()
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val jobToCancel = synchronized(stateLock) {
            activeRunId = 0L
            prewarmJob.also { prewarmJob = null }
        }
        jobToCancel?.cancel()
        // Any already-extracted files remain atomically cached; remaining assets extract on demand.
        return false
    }

    override fun onDestroy() {
        val jobToCancel = synchronized(stateLock) {
            activeRunId = 0L
            prewarmJob.also { prewarmJob = null }
        }
        jobToCancel?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    internal companion object {
        internal const val JOB_ID = 0x5355_4D50 // "SUMP"
        private const val PREF_ENGLISH_PREDICTION_ENABLE = "english_prediction_enable_preference"
        private const val PREF_JOINT_IME_RERANKER_ENABLE = "enable_joint_ime_reranker_preference"

        fun schedule(context: Context): Boolean {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler == null) {
                Timber.w("JobScheduler unavailable; skipping post-update dictionary prewarm")
                return false
            }
            val jobInfo = JobInfo.Builder(
                JOB_ID,
                ComponentName(context, DictionaryPrewarmJobService::class.java),
            )
                .setOverrideDeadline(0L)
                .build()
            return scheduler.schedule(jobInfo) == JobScheduler.RESULT_SUCCESS
        }

        internal fun shouldPrewarmNazuna(
            isSupported: Boolean,
            isCpuSupported: Boolean,
            preferenceEnabled: Boolean,
        ): Boolean = isSupported && isCpuSupported && preferenceEnabled

        private fun defaultCoordinator(appContext: Context): DictionaryPrewarmCoordinator {
            val entryPoint = EntryPointAccessors.fromApplication(
                appContext,
                KanaKanjiEngineEntryPoint::class.java,
            )
            val reader = entryPoint.dictionaryBinaryReader()
            val prefs = PreferenceManager.getDefaultSharedPreferences(appContext)
            return DictionaryPrewarmCoordinator(
                prepareCoreCache = { reader.prepareBundledCoreCache() },
                shouldPrewarmEnglish = {
                    prefs.getBoolean(PREF_ENGLISH_PREDICTION_ENABLE, true)
                },
                prepareEnglishCache = { reader.prepareBundledEnglishCache() },
                shouldPrewarmNazuna = {
                    shouldPrewarmNazuna(
                        isSupported = CandidateRerankerProvider.isSupported,
                        isCpuSupported = CandidateRerankerProvider.isCpuSupported(),
                        preferenceEnabled = prefs.getBoolean(PREF_JOINT_IME_RERANKER_ENABLE, true),
                    )
                },
                prepareNazunaModel = {
                    val ctx = currentCoroutineContext()
                    CandidateRerankerProvider.ensureModelReady(
                        context = appContext,
                        checkCancelled = ctx::ensureActive,
                    ) != null
                },
                shouldPrewarmClassified = { reader.hasEnabledOptionalBundledCategories() },
                prepareClassifiedCache = { reader.prepareBundledClassifiedCache() },
            )
        }
    }
}
