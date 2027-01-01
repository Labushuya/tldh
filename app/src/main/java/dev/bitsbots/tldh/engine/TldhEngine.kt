package dev.bitsbots.tldh.engine

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import dev.bitsbots.tldh.BuildConfig
import dev.bitsbots.tldh.audio.AudioIngestException
import dev.bitsbots.tldh.audio.AudioIngestor
import dev.bitsbots.tldh.audio.WaveformSampler
import dev.bitsbots.tldh.job.DiscardReason
import dev.bitsbots.tldh.job.JobRecord
import dev.bitsbots.tldh.job.JobMeta
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.job.RecoveryAction
import dev.bitsbots.tldh.summarization.RuleBasedSummaryEngine
import dev.bitsbots.tldh.transcription.DeviceProfiler
import dev.bitsbots.tldh.transcription.PcmAudioPreparer
import dev.bitsbots.tldh.transcription.RunDiagnostics
import dev.bitsbots.tldh.transcription.TranscriptionOutcome
import dev.bitsbots.tldh.transcription.TranscriptionStatus
import dev.bitsbots.tldh.transcription.WhisperCliTranscriber
import dev.bitsbots.tldh.transcription.WhisperDecoding
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import dev.bitsbots.tldh.transcription.WhisperModelSpec
import dev.bitsbots.tldh.transcription.WhisperModelStore
import dev.bitsbots.tldh.transcription.WhisperRuntimeLocator
import dev.bitsbots.tldh.ui.AudioOrigin
import dev.bitsbots.tldh.ui.ModelDownload
import dev.bitsbots.tldh.ui.ModelUiState
import dev.bitsbots.tldh.ui.PendingAudio
import dev.bitsbots.tldh.ui.ProcessingInfo
import dev.bitsbots.tldh.ui.ProcessingStage
import dev.bitsbots.tldh.ui.TldhUiState
import dev.bitsbots.tldh.ui.UiText
import dev.bitsbots.tldh.ui.UpdateController
import dev.bitsbots.tldh.ui.UpdateUiState
import dev.bitsbots.tldh.updates.UpdateDownloadGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** What the background service shows while work is running. */
data class WorkStatus(
    val title: String,
    val text: String,
    /** 0..100, or null while the step has no measurable progress. */
    val progress: Int?,
    val transcribing: Boolean
)

/**
 * Owns everything that must outlive a screen: the voice-note pipeline, model downloads and the
 * app update download. One instance per process, so rotating the phone, switching apps or turning
 * the display off never restarts or loses a running voice note. While work runs, [TldhWorkService]
 * keeps the process in the foreground with a progress notification and a partial wake lock.
 *
 * A voice note is a job (see [JobStore]) in app-private storage. It survives a crash or a process
 * kill: on the next start it is restored, finished results come back at once, and an interrupted
 * transcription runs again. It ends only when the user closes or discards it, or shares a new one.
 */
class TldhEngine private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobStore = JobStore(File(context.noBackupFilesDir, JOBS_DIR))
    private val modelStore = WhisperModelStore(context)
    private val deviceProfile = DeviceProfiler.read(context)
    private val runtime = WhisperRuntimeLocator.locate(context, deviceProfile.cpu)
    private val recommendedModel = WhisperModelCatalog.recommendedFor(deviceProfile)
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Threads for this phone's fast cores; the user can pick fewer for testing. */
    val autoThreads: Int = WhisperDecoding.threadsFor(deviceProfile.coreMaxFreqKhz)
    private val _threadChoice = MutableStateFlow(prefs.getInt(KEY_THREADS, WhisperDecoding.AUTO))
    val threadChoice: StateFlow<Int> = _threadChoice.asStateFlow()

    private val _flow = MutableStateFlow<TldhUiState>(TldhUiState.Idle)
    val flow: StateFlow<TldhUiState> = _flow.asStateFlow()

    private val _models = MutableStateFlow(readModels(download = null, error = null))
    val models: StateFlow<ModelUiState> = _models.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    /** One-shot confirmation for the start screen, e.g. after a session was deleted. */
    val toast: StateFlow<String?> = _toast.asStateFlow()

    val updates: UpdateController? = if (BuildConfig.UPDATER_ENABLED) {
        UpdateController(
            context = context,
            scope = scope,
            appVersion = BuildConfig.VERSION_NAME,
            repositorySlug = BuildConfig.GITHUB_REPOSITORY,
            onDownloadStarted = { startWorkService() }
        )
    } else {
        null
    }

    /** Set by the activity: completion notifications are only posted while the user is elsewhere. */
    @Volatile
    var uiVisible: Boolean = false

    private var processingJob: Job? = null
    private var downloadJob: Job? = null
    private var runCounter = 0

    /** The open voice note (running, finished, or waiting for the user). Used on the main thread only. */
    private var activeRecord: JobRecord? = null

    /** A job left by an earlier run is restored before anything else starts; new notes wait for it. */
    private val restoreJob: Job = scope.launch { restoreOpenJob() }

    val work: Flow<WorkStatus?> = combine(
        _flow,
        _models,
        updates?.state ?: flowOf<UpdateUiState>(UpdateUiState.Idle)
    ) { flow, models, update -> workStatus(flow, models, update) }.distinctUntilChanged()

    fun currentWork(): WorkStatus? = workStatus(_flow.value, _models.value, updates?.state?.value ?: UpdateUiState.Idle)

    fun process(pending: PendingAudio) {
        _toast.value = null
        scope.launch {
            restoreJob.join()
            startVoiceNote(pending)
        }
    }

    private fun startVoiceNote(pending: PendingAudio) {
        // A new voice note ends the open one, whatever state it is in. The old run is stopped first,
        // so its late failure cannot end the new job.
        processingJob?.cancel()
        processingJob = null
        endActiveJob()
        if (runtime == null) {
            _flow.value = TldhUiState.Error(
                "Auf diesem Handy nicht möglich",
                "tl;dh enthält die Spracherkennung nur für 64-Bit-ARM-Handys (arm64-v8a)."
            )
            return
        }
        val model = _models.value.active
        if (model == null) {
            _flow.value = TldhUiState.NeedsModel(pending)
            return
        }
        val token = nextToken()
        val title = UiText.title(pending.origin)
        _flow.value = TldhUiState.Processing(ProcessingInfo(token = token, title = title, subtitle = UiText.sourceLabel(pending.origin, null)))
        startWorkService()
        launchRun(token) { runNewJob(pending, model, token) }
    }

    /** Decodes the shared audio into a new job, then transcribes it. */
    private suspend fun runNewJob(pending: PendingAudio, model: WhisperModelSpec, token: Int): TldhUiState.Result {
        val prepareStarted = SystemClock.elapsedRealtime()
        val title = UiText.title(pending.origin)
        var record = withContext(Dispatchers.IO) {
            jobStore.create(pending.origin.name, title, UiText.sourceLabel(pending.origin, null))
        }
        activeRecord = record
        val metadata = withContext(Dispatchers.IO) { AudioIngestor(context).inspect(pending.audio) }
        val subtitle = UiText.subtitle(pending.origin, metadata.displayName, metadata.durationMs)
        updateProcessing(token) { it.copy(subtitle = subtitle, durationMs = metadata.durationMs) }

        val prepared = PcmAudioPreparer(context, jobStore.dirOf(record.id)).prepare(pending.audio.uri, metadata.durationMs)
        // Only now is the working copy complete; READY is what lets a restart reuse it.
        record = record.copy(
            status = JobStatus.READY,
            subtitle = subtitle,
            meta = JobMeta.of(metadata),
            sampleRate = prepared.sampleRate,
            pcmBytes = prepared.file.length()
        )
        withContext(Dispatchers.IO) { jobStore.write(record) }
        activeRecord = record
        return runTranscription(record, model, token, prepareMs = SystemClock.elapsedRealtime() - prepareStarted)
    }

    /** Transcribes the job's working copy and builds the result. Used for new and restored jobs. */
    private suspend fun runTranscription(start: JobRecord, model: WhisperModelSpec, token: Int, prepareMs: Long?): TldhUiState.Result {
        val whisper = requireNotNull(runtime)
        val meta = requireNotNull(start.meta)
        val metadata = meta.toAudioMetadata()
        val workDir = jobStore.dirOf(start.id)
        val pcm = jobStore.pcmFileOf(start.id)
        val levels = withContext(Dispatchers.IO) {
            runCatching { WaveformSampler.levels(pcm, WAVEFORM_BARS) }.getOrDefault(emptyList())
        }
        updateProcessing(token) { it.copy(stage = ProcessingStage.Transcribe, prepareMs = prepareMs, levels = levels, progress = 0) }

        // Counted before whisper starts: if the app dies during this run, the next start knows.
        var record = start.copy(status = JobStatus.TRANSCRIBING, attempts = start.attempts + 1)
        withContext(Dispatchers.IO) { jobStore.write(record) }
        activeRecord = record

        val threadChoice = _threadChoice.value
        val threads = WhisperDecoding.resolveThreads(threadChoice, autoThreads)
        val transcribeStarted = SystemClock.elapsedRealtime()
        // Measures display/app state, cores and clock while whisper runs, so a slow run can be
        // explained from the technical details instead of guessed at.
        val probe = withContext(Dispatchers.IO) { PerformanceProbe(context) { uiVisible }.also { it.sample(0) } }
        val lastProgress = AtomicInteger(0)
        val run = coroutineScope {
            val sampler = launch(Dispatchers.IO) {
                while (isActive) {
                    probe.sample(lastProgress.get())
                    delay(RunDiagnostics.SAMPLE_INTERVAL_MS)
                }
            }
            try {
                WhisperCliTranscriber(whisper).transcribe(
                    pcmFile = pcm,
                    sampleRate = record.sampleRate,
                    model = modelStore.modelFile(model),
                    workDir = workDir,
                    audioDurationMs = metadata.durationMs,
                    threads = threads,
                    onStarted = { process -> probe.pid = PerformanceProbe.pidOf(process, whisper.executable) },
                    onSegment = { segment -> updateProcessing(token) { it.copy(liveText = (it.liveText + " " + segment).trim()) } }
                ) { progress ->
                    if (BuildConfig.DEBUG) Log.d(PerformanceProbe.TAG, "t=${SystemClock.elapsedRealtime()} whisper progress $progress")
                    lastProgress.set(progress)
                    // A sample right at the step, so the window's time is known exactly.
                    probe.sample(progress)
                    val elapsed = SystemClock.elapsedRealtime() - transcribeStarted
                    updateProcessing(token) { it.copy(progress = progress, remainingSeconds = UiText.estimateRemainingSeconds(progress, elapsed)) }
                }
            } finally {
                sampler.cancel()
            }
        }
        val performance = withContext(Dispatchers.IO) {
            probe.sample(100)
            val pcmDurationMs = pcm.length() / 2 * 1000 / record.sampleRate
            val samples = probe.samples()
            RunDiagnostics.describe(RunDiagnostics.summarize(samples, pcmDurationMs), probe.clusters, RunDiagnostics.gapMs(samples))
        }
        updateProcessing(token) { it.copy(stage = ProcessingStage.Summarize, progress = 100) }
        val summarizeStarted = SystemClock.elapsedRealtime()

        val modelName = "${model.displayName} (${model.qualityLabel}) · ${whisper.variant} · $threads Threads " +
            (if (threadChoice == WhisperDecoding.AUTO || threads != threadChoice) "(automatisch)" else "(manuell)") + " · greedy"
        val resultSubtitle = listOfNotNull(start.subtitle, UiText.transcribedIn(run.elapsedMs)).joinToString(" · ")
        record = record.copy(
            status = JobStatus.DONE,
            subtitle = resultSubtitle,
            transcript = run.transcript.takeIf { it.isNotBlank() },
            words = run.words,
            performance = performance,
            modelName = modelName,
            elapsedMs = run.elapsedMs
        )
        withContext(Dispatchers.IO) { jobStore.write(record) }
        activeRecord = record

        val outcome = outcomeOf(record, pcm)
        val summary = withContext(Dispatchers.Default) { RuleBasedSummaryEngine().summarize(metadata, outcome, summarySource(record)) }
        // Let the waveform finish contracting into the mark when someone is watching.
        val remaining = FINISH_ANIMATION_MS - (SystemClock.elapsedRealtime() - summarizeStarted)
        if (uiVisible && remaining > 0) delay(remaining)
        return TldhUiState.Result(summary = summary, transcription = outcome, title = record.title, subtitle = resultSubtitle)
    }

    /** The transcription result as it was stored; a restored result is built exactly like a fresh one. */
    private fun outcomeOf(record: JobRecord, pcm: File): TranscriptionOutcome {
        val blank = record.transcript.isNullOrBlank()
        return TranscriptionOutcome(
            status = if (blank) TranscriptionStatus.FAILED else TranscriptionStatus.COMPLETED,
            transcript = record.transcript?.takeIf { it.isNotBlank() },
            message = if (blank) "Whisper hat in dieser Audio keine Sprache erkannt." else "Lokal transkribiert.",
            elapsedMs = record.elapsedMs,
            modelName = record.modelName,
            words = record.words,
            pcmFile = pcm,
            sampleRate = record.sampleRate,
            performance = record.performance
        )
    }

    private fun summarySource(record: JobRecord): String = when (record.origin) {
        AudioOrigin.FILE.name -> "Audiodatei öffnen (ACTION_OPEN_DOCUMENT)"
        else -> "Teilen (ACTION_SEND)"
    }

    /** Runs [work] as the processing step; a failure ends the job and shows the error. */
    private fun launchRun(token: Int, work: suspend () -> TldhUiState.Result) {
        processingJob = scope.launch {
            val outcome = try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: AudioIngestException) {
                // A run that was cancelled in the meantime must not end whatever is open now.
                if (isActive) endActiveJob()
                TldhUiState.Error("Diese Datei geht leider nicht", error.message ?: "Die Datei konnte nicht gelesen werden.")
            } catch (error: Throwable) {
                if (isActive) endActiveJob()
                TldhUiState.Error("Das hat nicht geklappt", error.message ?: "Die Audiodatei konnte nicht verarbeitet werden.")
            }
            val current = _flow.value
            if (current is TldhUiState.Processing && current.info.token == token) {
                _flow.value = outcome
                if (!uiVisible) WorkNotifications.notifyFinished(context, success = outcome is TldhUiState.Result)
            }
        }
    }

    /** Transcribes a restored job again, from its working copy. */
    private fun resumeJob(record: JobRecord) {
        if (runtime == null) {
            activeRecord = record
            _flow.value = TldhUiState.Error(
                "Auf diesem Handy nicht möglich",
                "tl;dh enthält die Spracherkennung nur für 64-Bit-ARM-Handys (arm64-v8a)."
            )
            return
        }
        activeRecord = record
        val model = _models.value.active
        if (model == null) {
            _flow.value = TldhUiState.NeedsModel(pending = null)
            return
        }
        processingJob?.cancel()
        val token = nextToken()
        _flow.value = TldhUiState.Processing(ProcessingInfo(token = token, title = record.title, subtitle = record.subtitle))
        startWorkService()
        launchRun(token) { runTranscription(record, model, token, prepareMs = null) }
    }

    /** Ends the current voice note: stops work, deletes audio and transcript, back to start. */
    fun endSession(message: String?) {
        processingJob?.cancel()
        processingJob = null
        endActiveJob()
        _flow.value = TldhUiState.Idle
        _toast.value = message
    }

    /**
     * The open job is over. Its folder leaves the job list with one rename; the files are removed
     * right after, off the main thread. A failed rename falls back to deleting the folder directly.
     */
    private fun endActiveJob() {
        val record = activeRecord ?: return
        activeRecord = null
        if (!jobStore.retire(record.id)) {
            scope.launch(Dispatchers.IO) { jobStore.discard(record.id) }
        }
        scope.launch(Dispatchers.IO) { jobStore.purgeRetired() }
    }

    /**
     * Start-up: restores the job left by an earlier run. A finished result is shown at once, an
     * interrupted transcription runs again, and after two interrupted runs the user is asked.
     */
    private suspend fun restoreOpenJob() {
        val recovered = runCatching {
            withContext(Dispatchers.IO) {
                jobStore.wipeLegacySessions(listOf(context.cacheDir, context.filesDir))
                jobStore.recover(System.currentTimeMillis())
            }
        }.getOrNull() ?: return
        val record = recovered.record
        when (val action = recovered.action) {
            is RecoveryAction.Discard -> if (action.reason == DiscardReason.INCOMPLETE) _toast.value = TOAST_INCOMPLETE
            RecoveryAction.ShowResult -> {
                activeRecord = record
                val result = withContext(Dispatchers.Default) { resultFrom(record) }
                if (activeRecord?.id == record.id && _flow.value is TldhUiState.Idle) _flow.value = result
            }
            RecoveryAction.Resume -> {
                resumeJob(record)
            }
            RecoveryAction.AskAfterCrashes -> {
                activeRecord = record
                _flow.value = TldhUiState.Interrupted(jobId = record.id, title = record.title)
            }
        }
    }

    private fun resultFrom(record: JobRecord): TldhUiState.Result {
        val metadata = requireNotNull(record.meta).toAudioMetadata()
        val outcome = outcomeOf(record, jobStore.pcmFileOf(record.id))
        val summary = RuleBasedSummaryEngine().summarize(metadata, outcome, summarySource(record))
        return TldhUiState.Result(summary = summary, transcription = outcome, title = record.title, subtitle = record.subtitle)
    }

    /** The user chose to run an interrupted job again. */
    fun retryInterrupted() {
        val record = activeRecord ?: return
        if (_flow.value is TldhUiState.Interrupted) resumeJob(record)
    }

    /** The user discarded an interrupted job. */
    fun discardInterrupted() {
        endSession(TOAST_DISCARDED)
    }

    /** Thread-safe: whisper reports progress and segments from its reader threads. */
    private fun updateProcessing(token: Int, change: (ProcessingInfo) -> ProcessingInfo) {
        _flow.update { current ->
            if (current is TldhUiState.Processing && current.info.token == token) TldhUiState.Processing(change(current.info)) else current
        }
    }

    /** "Abbrechen" in the notification. */
    fun cancelWork() {
        if (_flow.value is TldhUiState.Processing) endSession(TOAST_CANCELLED)
        downloadJob?.cancel()
        updates?.cancelDownload()
    }

    fun consumeToast(message: String) {
        _toast.compareAndSet(message, null)
    }

    fun setThreadChoice(choice: Int) {
        _threadChoice.value = choice
        prefs.edit().putInt(KEY_THREADS, choice).apply()
    }

    fun activateModel(spec: WhisperModelSpec) {
        modelStore.setActiveModel(spec)
        _models.value = readModels(download = _models.value.download, error = null)
    }

    fun useInstalledModel(spec: WhisperModelSpec) {
        activateModel(spec)
        continueAfterSetup()
    }

    fun deleteModels() {
        if (_models.value.download != null) return
        WhisperModelCatalog.models.forEach { modelStore.delete(it) }
        _models.value = readModels(download = null, error = null)
    }

    fun downloadModel(spec: WhisperModelSpec) {
        if (_models.value.download != null) return
        _models.update { it.copy(download = ModelDownload(spec, 0f), error = null) }
        startWorkService()
        downloadJob = scope.launch {
            try {
                UpdateDownloadGuard(context).runGuardedDownload {
                    modelStore.download(spec) { progress ->
                        _models.update { models -> if (models.download?.spec == spec) models.copy(download = ModelDownload(spec, progress)) else models }
                    }
                }
                modelStore.setActiveModel(spec)
                _models.value = readModels(download = null, error = null)
                continueAfterSetup()
            } catch (cancelled: CancellationException) {
                _models.value = readModels(download = null, error = null)
                throw cancelled
            } catch (error: Throwable) {
                _models.value = readModels(download = null, error = error.message ?: "Modell-Download fehlgeschlagen.")
            }
        }
    }

    fun closeSetup() {
        val current = _flow.value
        if (current is TldhUiState.NeedsModel) endSession(if (current.pending != null) TOAST_CANCELLED else null)
    }

    /**
     * After setup: continue with the waiting voice note, resume a restored job, or report readiness
     * on the start screen.
     */
    private fun continueAfterSetup() {
        val current = _flow.value
        if (current !is TldhUiState.NeedsModel) return
        val pending = current.pending
        val record = activeRecord
        when {
            pending != null -> process(pending)
            record != null && record.status != JobStatus.DONE -> resumeJob(record)
            else -> {
                _flow.value = TldhUiState.Idle
                _toast.value = "Erkennung ist bereit."
            }
        }
    }

    private fun readModels(download: ModelDownload?, error: String?) = ModelUiState(
        runtimeAvailable = runtime != null,
        recommended = recommendedModel,
        installed = modelStore.installedModels(),
        active = modelStore.activeModel(),
        download = download,
        error = error
    )

    private fun startWorkService() {
        // A plain start (not startForegroundService): the service then promotes itself and, if
        // Android refuses that, keeps running without crashing. startForegroundService would
        // require startForeground() to succeed, or Android kills the app. Called right after a user
        // action, while tl;dh is in the foreground, so starting the service is allowed.
        runCatching { context.startService(Intent(context, TldhWorkService::class.java)) }
    }

    private fun nextToken(): Int {
        runCounter += 1
        return runCounter
    }

    private fun workStatus(flow: TldhUiState, models: ModelUiState, update: UpdateUiState): WorkStatus? {
        if (flow is TldhUiState.Processing) {
            val info = flow.info
            return when (info.stage) {
                ProcessingStage.Prepare -> WorkStatus("Sprachnachricht wird zusammengefasst", "Audio wird vorbereitet", null, true)
                ProcessingStage.Transcribe -> WorkStatus(
                    "Sprachnachricht wird zusammengefasst",
                    "Transkribieren · ${info.progress} %" + (info.remainingSeconds?.let { " · ${UiText.remainingText(it).removeSuffix(".")}" } ?: ""),
                    info.progress,
                    true
                )
                ProcessingStage.Summarize -> WorkStatus("Sprachnachricht wird zusammengefasst", "Gleich fertig", null, true)
            }
        }
        models.download?.let { download ->
            val percent = (download.progress * 100).toInt()
            return WorkStatus("Erkennungsmodell wird geladen", "${download.spec.qualityLabel} · $percent % von ${download.spec.sizeLabel}", percent, false)
        }
        if (update is UpdateUiState.Downloading) {
            val percent = (update.progress * 100).toInt()
            return WorkStatus("Update wird geladen", "Version ${update.update.version} · $percent %", percent, false)
        }
        return null
    }

    companion object {
        const val TOAST_SESSION_DELETED = "Session gelöscht. Audio und Transkript sind weg."
        const val TOAST_CANCELLED = "Abgebrochen. Nichts wurde gespeichert."
        const val TOAST_DISCARDED = "Verworfen. Nichts wurde gespeichert."
        const val TOAST_INCOMPLETE = "Die Sprachnachricht war noch nicht vollständig übernommen. Bitte noch einmal teilen."
        private const val WAVEFORM_BARS = 72
        private const val FINISH_ANIMATION_MS = 650L
        private const val PREFS = "tldh_settings"
        private const val KEY_THREADS = "whisper_threads"
        private const val JOBS_DIR = "jobs"

        @Volatile
        private var instance: TldhEngine? = null

        fun get(context: Context): TldhEngine =
            instance ?: synchronized(this) {
                instance ?: TldhEngine(context.applicationContext).also { instance = it }
            }
    }
}
