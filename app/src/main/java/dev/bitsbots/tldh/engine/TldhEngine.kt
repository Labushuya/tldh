package dev.bitsbots.tldh.engine

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import dev.bitsbots.tldh.BuildConfig
import dev.bitsbots.tldh.analysis.CorrectedText
import dev.bitsbots.tldh.analysis.Correction
import dev.bitsbots.tldh.analysis.CorrectionQuestion
import dev.bitsbots.tldh.analysis.OtherText
import dev.bitsbots.tldh.analysis.SpokenForm
import dev.bitsbots.tldh.analysis.TextComparison
import dev.bitsbots.tldh.analysis.TextPlace
import dev.bitsbots.tldh.analysis.TextVersion
import dev.bitsbots.tldh.audio.AudioIngestException
import dev.bitsbots.tldh.audio.AudioIngestor
import dev.bitsbots.tldh.audio.WaveformSampler
import dev.bitsbots.tldh.device.DeviceLimits
import dev.bitsbots.tldh.device.DeviceTier
import dev.bitsbots.tldh.device.Phone
import dev.bitsbots.tldh.device.PhoneState
import dev.bitsbots.tldh.device.RunCheck
import dev.bitsbots.tldh.device.RunVerdict
import dev.bitsbots.tldh.job.CheckRecord
import dev.bitsbots.tldh.job.CheckResult
import dev.bitsbots.tldh.job.CheckStatus
import dev.bitsbots.tldh.job.CheckStop
import dev.bitsbots.tldh.job.DiscardReason
import dev.bitsbots.tldh.job.Draft
import dev.bitsbots.tldh.job.Drafts
import dev.bitsbots.tldh.job.JobMeta
import dev.bitsbots.tldh.job.JobRecord
import dev.bitsbots.tldh.job.JobRecovery
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.job.Recovery
import dev.bitsbots.tldh.job.RecoveryAction
import dev.bitsbots.tldh.summarization.RuleBasedSummaryEngine
import dev.bitsbots.tldh.transcription.CliProcess
import dev.bitsbots.tldh.transcription.CohereNano
import dev.bitsbots.tldh.transcription.DamagedModelException
import dev.bitsbots.tldh.transcription.DeviceProfiler
import dev.bitsbots.tldh.transcription.PcmAudioPreparer
import dev.bitsbots.tldh.transcription.PhoneNotReadyException
import dev.bitsbots.tldh.transcription.RecognitionEngine
import dev.bitsbots.tldh.transcription.RecognitionListener
import dev.bitsbots.tldh.transcription.RecognitionModel
import dev.bitsbots.tldh.transcription.RecognitionModelStore
import dev.bitsbots.tldh.transcription.RecognitionModels
import dev.bitsbots.tldh.transcription.RecognitionRequest
import dev.bitsbots.tldh.transcription.RecognitionResult
import dev.bitsbots.tldh.transcription.RecognizerExitException
import dev.bitsbots.tldh.transcription.RecognizerOutputException
import dev.bitsbots.tldh.transcription.Recognizers
import dev.bitsbots.tldh.transcription.RunDiagnostics
import dev.bitsbots.tldh.transcription.SelfTest
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.SpeechGaps
import dev.bitsbots.tldh.transcription.SpeechRecognizer
import dev.bitsbots.tldh.transcription.TestOutcome
import dev.bitsbots.tldh.transcription.TestResult
import dev.bitsbots.tldh.transcription.TestResults
import dev.bitsbots.tldh.transcription.TinyAsrGerman
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.transcription.TranscriptionOutcome
import dev.bitsbots.tldh.transcription.TranscriptionStatus
import dev.bitsbots.tldh.transcription.WhisperDecoding
import dev.bitsbots.tldh.transcription.isMemoryShort
import dev.bitsbots.tldh.transcription.downloadLabel
import dev.bitsbots.tldh.ui.AudioOrigin
import dev.bitsbots.tldh.ui.CheckedText
import dev.bitsbots.tldh.ui.MeteredQuestion
import dev.bitsbots.tldh.ui.ModelDownload
import dev.bitsbots.tldh.ui.ModelUiState
import dev.bitsbots.tldh.ui.PendingAudio
import dev.bitsbots.tldh.ui.ProcessingInfo
import dev.bitsbots.tldh.ui.ProcessingStage
import dev.bitsbots.tldh.ui.SecondPass
import dev.bitsbots.tldh.ui.TextChange
import dev.bitsbots.tldh.ui.TldhUiState
import dev.bitsbots.tldh.ui.UiText
import dev.bitsbots.tldh.ui.UpdateController
import dev.bitsbots.tldh.ui.UpdateUiState
import dev.bitsbots.tldh.updates.UpdateDownloadGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the background service shows while work is running. The title carries the progress: in the
 * collapsed notification Android 10 cuts the text off next to a long title, Android 14 leaves it out.
 */
data class WorkStatus(
    val title: String,
    val text: String,
    /** 0..100, or null while the step has no measurable progress. */
    val progress: Int?,
    val transcribing: Boolean,
    /** Nothing is being done right now: the phone is to cool down. */
    val waiting: Boolean = false
)

/**
 * Owns everything that must outlive a screen: the voice-note pipeline, model downloads and the
 * app update download. One instance per process, so rotating the phone, switching apps or turning
 * the display off never restarts or loses a running voice note. While work runs, [TldhWorkService]
 * keeps the process in the foreground with a progress notification and a partial wake lock.
 *
 * A voice note is a job (see [JobStore]) in app-private storage. It survives a crash or a process
 * kill: on the next start it is restored, finished results come back at once, and an interrupted
 * transcription runs again. It ends only when the user closes, cancels or discards it, shares or
 * opens a new one, or when it is older than 24 hours. An error does not end it as long as another
 * attempt can work; then the user decides (see [TldhUiState.Interrupted]).
 */
class TldhEngine private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobStore = JobStore(File(context.noBackupFilesDir, JOBS_DIR))

    /** One state after the other, in the order they came up: a late write must not replace a newer one or get in its way. */
    private val storing = Dispatchers.IO.limitedParallelism(1)
    private val modelStore = RecognitionModelStore(context)
    private val deviceProfile = DeviceProfiler.read(context)
    private val phone = Phone(context)
    private val tier = DeviceTier.of(phone.hardware)
    private val recognizers = Recognizers.locate(context, deviceProfile.cpu)
    private val suitable = RecognitionModels.all.filter { it.engine in recognizers }.partition { RunCheck.suits(it.needs, tier) }
    private val offeredModels = suitable.first
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val testResults = TestResults(prefs)
    private val selfTest = SelfTest(File(context.cacheDir, TEST_DIR), { context.assets.open(TEST_SENTENCE) })

    /** Held while a recognizer runs, for a voice note or a test: there is never a second one. */
    private val recognizing = Mutex()

    private val _threadChoice = MutableStateFlow(prefs.getInt(KEY_THREADS, WhisperDecoding.AUTO))
    val threadChoice: StateFlow<Int> = _threadChoice.asStateFlow()

    private val _flow = MutableStateFlow<TldhUiState>(TldhUiState.Idle)
    val flow: StateFlow<TldhUiState> = _flow.asStateFlow()

    private val _secondPass = MutableStateFlow<SecondPass?>(null)

    /** Goes with [TldhUiState.Result]; null if "Genau" has nothing to do with this voice note. */
    val secondPass: StateFlow<SecondPass?> = _secondPass.asStateFlow()

    private val _drafts = MutableStateFlow(Drafts())

    /** The place of each text that somebody has open, and what they have typed for it. Survives the end of the app. */
    val drafts: StateFlow<Drafts> = _drafts.asStateFlow()

    private val _change = MutableStateFlow<TextChange?>(null)

    /** Set right after the user has changed something about a text. */
    val change: StateFlow<TextChange?> = _change.asStateFlow()

    private val _models = MutableStateFlow(
        ModelUiState(
            offered = offeredModels,
            recommended = RecognitionModels.recommendedFor(offeredModels, deviceProfile),
            installed = modelStore.installed(offeredModels),
            active = modelStore.active(offeredModels),
            download = null,
            error = null,
            unfinished = modelStore.unfinished(offeredModels),
            tests = testResults.read(offeredModels),
            unsuitable = suitable.second,
            startsAnyway = offeredModels.filter { prefs.getBoolean(startsAnywayKey(it), false) }.toSet(),
            autoCheck = prefs.getBoolean(KEY_AUTO_CHECK, true)
        )
    )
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

    /** Completion notifications are only posted while the user is elsewhere. */
    @Volatile
    private var uiVisible: Boolean = false

    /** Everything that works on the open voice note: preparing, transcribing, reopening its result. */
    private var processingJob: Job? = null

    /** The second pass with "Genau" over the finished result. Separate, because the result stays usable meanwhile. */
    private var checkJob: Job? = null

    /** Builds the result again after a correction. */
    private var rebuildJob: Job? = null
    private var draftsJob: Job? = null

    /** Both texts of the open voice note, once it is checked. */
    private var versions: Versions? = null

    /** The result of the open voice note has been on the screen for a moment. */
    private val resultShown = MutableStateFlow(false)

    /** Loading a model and testing it. */
    private var downloadJob: Job? = null

    /** The test that runs or waits for its turn. A voice note does not wait for it. */
    private var testJob: Job? = null
    private var runCounter = 0

    /** The open voice note (running, finished, or waiting for the user). Used on the main thread only. */
    private var activeRecord: JobRecord? = null

    /** The shared audio while its working copy is not complete, so preparing it can be tried again. */
    private var unprepared: PendingAudio? = null

    /** Jobs of an earlier run that could not be read at the start. Nothing else is known about them. */
    private var unreadable: List<String> = emptyList()

    /** What the user wants to do without for the open voice note, see [tryAnyway]. */
    private var insistedOn: Set<RunVerdict> = emptySet()

    /** The same for the second pass, see [checkNow]. */
    private var checkInsistedOn: Set<RunVerdict> = emptySet()

    /** What came in while the job of an earlier run was still being read; that job is then not opened. */
    private var newNoteWaiting = false
    private var cancelWaiting = false

    /** A job left by an earlier run is restored before anything else starts; new notes wait for it. */
    private val restoreJob: Job = scope.launch { restoreOpenJob() }

    val work: Flow<WorkStatus?> = combine(
        _flow,
        _secondPass,
        _models,
        updates?.state ?: flowOf<UpdateUiState>(UpdateUiState.Idle)
    ) { flow, secondPass, models, update -> workStatus(flow, secondPass, models, update) }.distinctUntilChanged()

    fun currentWork(): WorkStatus? = workStatus(_flow.value, _secondPass.value, _models.value, updates?.state?.value ?: UpdateUiState.Idle)

    /** The activity came to the front: on start, on return from the background and after rotation. */
    fun onVisible() {
        uiVisible = true
        // Android refuses to start the service when the user leaves right away; also covers a service
        // that Android has ended in the meantime. Starting a running service changes nothing.
        if (currentWork() != null) startWorkService()
        val record = activeRecord ?: return
        // Never in the middle of the work: a running job is checked again on the next return. Waiting is no work.
        val waiting = (_flow.value as? TldhUiState.Processing)?.info?.cooling == true
        if ((processingJob?.isActive == true && !waiting) || checkJob?.isActive == true) return
        if (JobRecovery.isExpired(record.createdAtMs, System.currentTimeMillis())) endSession(TOAST_EXPIRED)
    }

    fun onHidden() {
        uiVisible = false
    }

    fun process(pending: PendingAudio) {
        _toast.value = null
        newNoteWaiting = restoreJob.isActive
        scope.launch {
            restoreJob.join()
            startVoiceNote(pending)
        }
    }

    private fun startVoiceNote(pending: PendingAudio) {
        // A new voice note ends the open one, whatever state it is in. The old run is stopped first,
        // so its late failure cannot end the new job.
        processingJob?.cancel()
        endActiveJob()
        newNoteWaiting = false
        _toast.value = null
        if (recognizers.isEmpty()) {
            _flow.value = notPossibleHere()
            return
        }
        val token = showProcessing(UiText.title(pending.origin), UiText.sourceLabel(pending.origin, null))
        processingJob = scope.launch { runAndShow(token) { runNewJob(pending, token) } }
    }

    private fun notPossibleHere() = TldhUiState.Error(
        "Auf diesem Handy nicht möglich",
        "tl;dh enthält die Spracherkennung nur für 64-Bit-ARM-Handys (arm64-v8a)."
    )

    private fun showProcessing(title: String, subtitle: String): Int {
        runCounter += 1
        _flow.value = TldhUiState.Processing(ProcessingInfo(token = runCounter, title = title, subtitle = subtitle))
        startWorkService()
        return runCounter
    }

    /**
     * Decodes the shared audio into a new job, then transcribes it. Decoding comes first even when no
     * model is installed yet: from then on the voice note no longer depends on the sharing app and
     * waits for the download, also across a process kill.
     */
    private suspend fun runNewJob(pending: PendingAudio, token: Int): TldhUiState {
        val prepareStarted = SystemClock.elapsedRealtime()
        unprepared = pending
        val created = createJob(pending)
        activeRecord = created
        val metadata = withContext(Dispatchers.IO) { AudioIngestor(context).inspect(pending.audio) }
        val subtitle = UiText.subtitle(pending.origin, metadata.displayName, metadata.durationMs)
        updateProcessing(token) { it.copy(subtitle = subtitle, durationMs = metadata.durationMs) }

        val prepared = PcmAudioPreparer(context, jobStore.dirOf(created.id)).prepare(pending.audio.uri, metadata.durationMs)
        // Only now is the working copy complete; READY is what lets a restart reuse it.
        val ready = withContext(storing) {
            created.copy(
                status = JobStatus.READY,
                subtitle = subtitle,
                meta = JobMeta.of(metadata),
                sampleRate = prepared.sampleRate,
                pcmBytes = prepared.file.length()
            ).also { jobStore.write(it) }
        }
        activeRecord = ready
        unprepared = null
        val prepareMs = SystemClock.elapsedRealtime() - prepareStarted
        val model = _models.value.first ?: return TldhUiState.NeedsModel
        return runTranscription(countAttempt(ready, model), model, token, prepareMs)
    }

    /**
     * If this run is cancelled while the folder is being created, nobody knows its id yet, so it is
     * removed here. Otherwise the next start would find an incomplete job and ask to share it again.
     */
    private suspend fun createJob(pending: PendingAudio): JobRecord {
        var created: JobRecord? = null
        try {
            return withContext(Dispatchers.IO) {
                jobStore.create(pending.origin.name, UiText.title(pending.origin), UiText.sourceLabel(pending.origin, null)).also { created = it }
            }
        } catch (cancelled: CancellationException) {
            created?.let { record -> withContext(NonCancellable + Dispatchers.IO) { jobStore.discard(record.id) } }
            throw cancelled
        }
    }

    /**
     * Stores that the recognition is about to run and with which model, before anything of the run
     * starts: if the app dies from here on, the next start knows and does not repeat it forever.
     */
    private suspend fun countAttempt(record: JobRecord, model: RecognitionModel): JobRecord {
        val counted = record.copy(status = JobStatus.TRANSCRIBING, attempts = record.attempts + 1, modelId = model.id)
        withContext(storing) { jobStore.write(counted) }
        activeRecord = counted
        return counted
    }

    /** Transcribes the working copy of a job counted by [countAttempt]. Used for new and restored jobs. */
    private suspend fun runTranscription(
        start: JobRecord,
        model: RecognitionModel,
        token: Int,
        prepareMs: Long?
    ): TldhUiState.Result {
        val recognizer = recognizers.getValue(model.engine)
        val pcm = jobStore.pcmFileOf(start.id)
        val checkFollows = _models.value.let { it.autoCheck && it.canCheck } && model == TinyAsrGerman
        val levels = withContext(Dispatchers.IO) {
            jobStore.removeRunFiles(start.id)
            runCatching { WaveformSampler.levels(pcm, WAVEFORM_BARS) }.getOrDefault(emptyList())
        }
        updateProcessing(token) {
            it.copy(
                stage = ProcessingStage.Transcribe,
                prepareMs = prepareMs,
                levels = levels,
                progress = 0,
                windowMs = model.engine.windowMs,
                checkFollows = checkFollows
            )
        }

        testJob?.cancel()
        val (ready, threads, run, performance) = recognizing.withLock {
            val (ready, state) = phoneReady(start, model, token)
            val threads = threadsFor(model.engine, state)
            val (run, performance) = recognize(
                ready,
                model,
                pcm,
                threads.count,
                onText = { text -> updateProcessing(token) { it.copy(liveText = (it.liveText + " " + text).trim()) } },
                onProgress = { progress, elapsedMs ->
                    val remaining = UiText.estimateRemainingSeconds(progress, elapsedMs)
                    updateProcessing(token) { it.copy(progress = progress, remainingSeconds = UiText.steadyRemaining(it.remainingSeconds, remaining)) }
                }
            )
            noteSpeed(model, pcm, run, state)
            Recognized(ready, threads, run, performance)
        }
        updateProcessing(token) { it.copy(stage = ProcessingStage.Summarize, progress = 100) }
        val summarizeStarted = SystemClock.elapsedRealtime()
        val (gaps, possibleGaps) = findGaps(pcm, start.sampleRate, run)
        val resultSubtitle = listOfNotNull(ready.subtitle, UiText.transcribedIn(run.elapsedMs)).joinToString(" · ")
        val record = ready.copy(
            status = JobStatus.DONE,
            subtitle = resultSubtitle,
            transcript = run.transcript.takeIf { it.isNotBlank() },
            words = run.words,
            gaps = gaps,
            possibleGaps = possibleGaps,
            performance = performance,
            modelName = nameOf(model, recognizer, threads),
            elapsedMs = run.elapsedMs,
            // About to be shown for the first time; reset in onResultShown.
            resultOpens = 1,
            check = CheckRecord(CheckStatus.OPEN).takeIf { checkFollows }
        )
        activeRecord = record
        storeIfPossible(record)

        val result = withContext(Dispatchers.Default) { resultOf(record, textOf(record), pcm) }
        // Let the waveform finish contracting into the mark when someone is watching.
        val remaining = FINISH_ANIMATION_MS - (SystemClock.elapsedRealtime() - summarizeStarted)
        if (uiVisible && remaining > 0) delay(remaining)
        return result
    }

    private suspend fun findGaps(pcm: File, sampleRate: Int, run: RecognitionResult): Pair<List<SpeechGap>, List<SpeechGap>> = withContext(Dispatchers.IO) {
        runCatching {
            val clear = SpeechGaps.find(pcm, sampleRate, run)
            clear to SpeechGaps.findPossible(pcm, sampleRate, run, clear)
        }
            .onFailure { Log.w(TAG, "Missing speech not checked", it) }
            .getOrDefault(emptyList<SpeechGap>() to emptyList())
    }

    private fun nameOf(model: RecognitionModel, recognizer: SpeechRecognizer, threads: Threads) =
        "${model.displayName} (${model.qualityLabel}) · ${recognizer.details} · ${threads.count} Threads (${threads.reason})"

    private data class Recognized(val job: JobRecord, val threads: Threads, val run: RecognitionResult, val performance: List<String>)

    private class Threads(val count: Int, val reason: String)

    /** What [engine] gets on this phone without a choice of the user; the user can pick fewer for testing. */
    fun autoThreads(engine: RecognitionEngine): Int =
        RunCheck.threads(WhisperDecoding.threadsFor(deviceProfile.coreMaxFreqKhz), phone.hardware.cores, engine.maxThreads)

    private fun threadsFor(engine: RecognitionEngine, state: PhoneState): Threads {
        val auto = autoThreads(engine)
        val choice = _threadChoice.value
        val resolved = WhisperDecoding.resolveThreads(choice, auto)
        val count = RunCheck.threadsWhen(state.thermalStatus, resolved)
        return Threads(
            count,
            when {
                count < resolved -> "weniger, weil das Handy warm war"
                choice == WhisperDecoding.AUTO || resolved != choice -> "automatisch"
                else -> "manuell"
            }
        )
    }

    /**
     * Looks at the phone right before the run. If it is too hot, this waits until it has cooled down, for a while.
     * If that does not happen, or the phone is short of something else, it throws [PhoneNotReadyException]. None of
     * that is an attempt: an attempt that is counted stands for a crash until the run has ended.
     */
    private suspend fun phoneReady(counted: JobRecord, model: RecognitionModel, token: Int): Pair<JobRecord, PhoneState> {
        var record = counted
        while (true) {
            val state = withContext(Dispatchers.IO) { phone.state() }
            when (val verdict = verdictOn(model, state)) {
                RunVerdict.START -> return record to state
                RunVerdict.WAIT_UNTIL_COOLER -> {
                    updateProcessing(token) { it.copy(cooling = true) }
                    // Screen and service have been up for a moment: waiting does not crash the app.
                    delay(WAITING_SETTLED_MS)
                    record = uncountAttempt(record)
                    if (!awaitCooler(record)) throw PhoneNotReadyException(model, verdict)
                    record = countAttempt(record, model)
                    updateProcessing(token) { it.copy(cooling = false) }
                }
                else -> {
                    uncountAttempt(record)
                    throw PhoneNotReadyException(model, verdict)
                }
            }
        }
    }

    private fun verdictOn(model: RecognitionModel, state: PhoneState): RunVerdict = RunCheck.decide(
        model.needs,
        state,
        insisted = model in _models.value.startsAnyway || insistedOn.any { it != RunVerdict.WAIT_UNTIL_COOLER },
        evenIfHot = RunVerdict.WAIT_UNTIL_COOLER in insistedOn
    )

    /**
     * False if the phone is still hot after [DeviceLimits.HOT_WAIT_MAX_MS]. A voice note that turns 24 hours old
     * while it waits is over.
     */
    private suspend fun awaitCooler(record: JobRecord): Boolean {
        val expiresInMs = record.createdAtMs + JobRecovery.MAX_AGE_MS - System.currentTimeMillis()
        val cooled = withTimeoutOrNull(minOf(DeviceLimits.HOT_WAIT_MAX_MS, expiresInMs)) { phone.awaitNotHot() } != null
        val tooOld = !cooled && expiresInMs <= DeviceLimits.HOT_WAIT_MAX_MS
        // The time limit stands still while the phone sleeps, the clock does not.
        if (tooOld || JobRecovery.isExpired(record.createdAtMs, System.currentTimeMillis())) {
            // Ends this coroutine, too.
            endSession(TOAST_EXPIRED)
            awaitCancellation()
        }
        return cooled
    }

    private suspend fun uncountAttempt(record: JobRecord): JobRecord {
        val uncounted = record.copy(attempts = (record.attempts - 1).coerceAtLeast(0))
        activeRecord = uncounted
        storeIfPossible(uncounted)
        return uncounted
    }

    /**
     * Runs the recognizer and measures display and app state, cores and clock meanwhile, so a slow run can be
     * explained from the technical details instead of guessed at.
     */
    private suspend fun recognize(
        job: JobRecord,
        model: RecognitionModel,
        pcm: File,
        threads: Int,
        onText: (String) -> Unit = {},
        /** The share that is done, and how long it took. */
        onProgress: (Int, Long) -> Unit
    ): Pair<RecognitionResult, List<String>> {
        val recognizer = recognizers.getValue(model.engine)
        val transcribeStarted = SystemClock.elapsedRealtime()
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
                recognizer.recognize(
                    RecognitionRequest(
                        pcmFile = pcm,
                        sampleRate = job.sampleRate,
                        modelFiles = modelStore.filesOf(model),
                        workDir = jobStore.dirOf(job.id),
                        threads = threads
                    ),
                    RecognitionListener(
                        onStarted = { process -> probe.pid = PerformanceProbe.pidOf(process, recognizer.executable) },
                        onText = onText,
                        onProgress = { reported ->
                            if (BuildConfig.DEBUG) Log.d(PerformanceProbe.TAG, "t=${SystemClock.elapsedRealtime()} ${model.engine.label} progress $reported")
                            // The bar never goes back.
                            val progress = lastProgress.accumulateAndGet(reported, ::maxOf)
                            // A sample right at the step, so the window's time is known exactly.
                            probe.sample(progress)
                            onProgress(progress, SystemClock.elapsedRealtime() - transcribeStarted)
                        }
                    )
                )
            } catch (error: RecognizerExitException) {
                if (!error.killed) checkFiles(model)
                throw error
            } catch (error: RecognizerOutputException) {
                checkFiles(model)
                throw error
            } finally {
                sampler.cancel()
            }
        }
        // A model that changed on the phone mostly runs without an error and understands nothing.
        if (run.transcript.isBlank()) checkFiles(model)
        val performance = withContext(Dispatchers.IO) {
            probe.sample(100)
            val samples = probe.samples()
            RunDiagnostics.describe(
                RunDiagnostics.summarize(samples, audioMs(pcm, job.sampleRate)),
                probe.clusters,
                RunDiagnostics.gapMs(samples),
                model.engine.label
            )
        }
        return run to performance
    }

    private fun audioMs(pcm: File, sampleRate: Int): Long = pcm.length() / 2 * 1000 / sampleRate

    /** A real voice note says more about the speed than the test sentence, unless the phone was held back. */
    private fun noteSpeed(model: RecognitionModel, pcm: File, run: RecognitionResult, state: PhoneState) {
        if (run.transcript.isBlank()) return
        val audioMs = audioMs(pcm, PCM_SAMPLE_RATE)
        if (audioMs >= DeviceLimits.MEASURE_FROM_AUDIO_MS && state.thermalStatus < DeviceLimits.WARM) {
            keepTestResult(model, TestResult(TestOutcome.PASSED, run.elapsedMs * 60_000 / audioMs))
        } else if (_models.value.tests[model]?.outcome == TestOutcome.CRASHED) {
            // Perhaps the app was just closed during the test. Now it has run to the end.
            keepTestResult(model, TestResult(TestOutcome.PASSED))
        }
    }

    private fun keepTestResult(model: RecognitionModel, result: TestResult) {
        testResults.put(model, result)
        _models.update { it.copy(tests = it.tests + (model to result)) }
    }

    /** If files of [model] are damaged, they are deleted and the run has failed: the user can load them again. */
    private suspend fun checkFiles(model: RecognitionModel) = withContext(Dispatchers.IO) {
        if (!modelStore.removeDamaged(model)) return@withContext
        rereadModels()
        throw DamagedModelException(model)
    }

    /**
     * Stores the state of a finished result. A failure (full disk) must not keep the result from the
     * user: it is shown from memory, and after a restart the transcription runs again.
     */
    private suspend fun storeIfPossible(record: JobRecord): Boolean = withContext(storing) {
        try {
            jobStore.write(record)
            true
        } catch (error: Exception) {
            Log.w(TAG, "Result state not stored", error)
            false
        }
    }

    /**
     * One of the texts of [record] with what the user said laid over it. [comparison] is known once there are two.
     * Whatever is wrong with the corrections, the text itself is there.
     */
    private fun textOf(record: JobRecord, version: TextVersion = TextVersion.QUICK, comparison: TextComparison? = null): CorrectedText {
        val accurate = record.check?.result
        fun with(corrections: List<Correction>) = if (version == TextVersion.QUICK || accurate == null) {
            val other = if (accurate != null && comparison != null) OtherText(accurate.words, comparison.links) else null
            CorrectedText.of(record.words, record.gaps, record.possibleGaps, corrections, TextVersion.QUICK, other)
        } else {
            val other = comparison?.let { found -> OtherText(record.words, found.links, found.differences.filter { it.accurate.isEmpty }) }
            CorrectedText.of(accurate.words, accurate.gaps, accurate.possibleGaps, corrections, TextVersion.ACCURATE, other)
        }
        return try {
            with(record.corrections)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Corrections not usable: ${error.javaClass.simpleName}")
            with(emptyList())
        }
    }

    /** What the result screen needs: [text] and everything that follows from it. A restored result is built exactly like a fresh one. */
    private fun resultOf(record: JobRecord, text: CorrectedText, pcm: File?, doubtful: Set<Int> = emptySet()): TldhUiState.Result {
        val transcript = (if (text.checkedByUser == 0) record.transcript else text.words.joinToString(" ") { it.text })?.takeIf { it.isNotBlank() }
        val blank = transcript == null
        // Jobs from before the model was stored were all done by Whisper.
        val recognition = RecognitionModels.byId(record.modelId)?.engine ?: RecognitionEngine.WHISPER
        val outcome = TranscriptionOutcome(
            status = if (blank) TranscriptionStatus.FAILED else TranscriptionStatus.COMPLETED,
            transcript = transcript,
            message = when {
                !blank -> "Lokal transkribiert."
                text.gaps.isNotEmpty() -> "In dieser Aufnahme wird gesprochen, aber es wurde kein Wort verstanden."
                else -> "In dieser Aufnahme wurde keine Sprache erkannt."
            },
            engine = recognition.label,
            elapsedMs = record.elapsedMs,
            modelName = record.modelName,
            words = text.words,
            pcmFile = pcm,
            sampleRate = record.sampleRate,
            performance = record.performance,
            gaps = text.gaps,
            possibleGaps = text.possibleGaps,
            muchMissing = SpeechGaps.isMuch(text.gaps, audioMs = (record.pcmBytes ?: 0L) / 2 * 1000 / record.sampleRate),
            mayOmitWords = recognition.mayOmitWords,
            doubtful = doubtful
        )
        val source = when (record.origin) {
            AudioOrigin.FILE.name -> "Audiodatei öffnen (ACTION_OPEN_DOCUMENT)"
            else -> "Teilen (ACTION_SEND)"
        }
        val summary = RuleBasedSummaryEngine().summarize(requireNotNull(record.meta).toAudioMetadata(), outcome, record.createdAtMs, source)
        val byUser = listOfNotNull(text.checkedByUser.takeIf { it > 0 }?.let { "Von dir geändert oder bestätigt: $it ${if (it == 1) "Stelle" else "Stellen"}" })
        return TldhUiState.Result(
            summary = summary.copy(technicalDetails = summary.technicalDetails + byUser),
            transcription = outcome,
            title = record.title,
            subtitle = record.subtitle,
            text = text
        )
    }

    /** Runs [work] as the processing step [token] and shows what came of it. */
    private suspend fun runAndShow(token: Int, work: suspend () -> TldhUiState) {
        val outcome = try {
            work()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            // A run that was cancelled in the meantime must not touch whatever is open now.
            currentCoroutineContext().ensureActive()
            afterFailure(error)
        }
        val current = _flow.value
        if (current is TldhUiState.Processing && current.info.token == token) {
            val record = activeRecord
            if (outcome is TldhUiState.Result && record != null) showUnchecked(record, outcome) else _flow.value = outcome
            // With a second pass to follow, the work is not over yet.
            if (!uiVisible && _secondPass.value !is SecondPass.Running) WorkNotifications.notifyFinished(context, outcome)
        }
    }

    // --- The second pass ---

    private class Versions(
        val quick: TldhUiState.Result,
        val accurate: TldhUiState.Result,
        /** As recognized; stays the same whatever the user corrects. */
        val comparison: TextComparison,
        val done: SecondPass.Done
    ) {
        fun of(version: TextVersion) = if (version == TextVersion.QUICK) quick else accurate
    }

    /** Shows a result that is not checked (yet), and starts the check if it is still to be done. */
    private fun showUnchecked(record: JobRecord, result: TldhUiState.Result) {
        val check = record.check
        val possible = result.transcription.pcmFile != null && _models.value.canCheck && record.modelId == TinyAsrGerman.id
        resultShown.value = false
        // Before the result, so that the service does not see a moment without work.
        _secondPass.value = when {
            check?.status == CheckStatus.OPEN && possible -> SecondPass.Running(0)
            check?.status == CheckStatus.STOPPED -> SecondPass.Stopped(check.stop)
            possible -> SecondPass.Stopped(null)
            else -> null
        }
        _flow.value = result
        if (_secondPass.value is SecondPass.Running) {
            startWorkService()
            checkJob = scope.launch { check() }
        }
    }

    /** "Genauer prüfen". If something was in the way before, the user has seen that and wants it anyway. */
    fun checkNow() {
        val stopped = _secondPass.value as? SecondPass.Stopped ?: return
        val result = _flow.value as? TldhUiState.Result ?: return
        if (activeRecord == null || !_models.value.canCheck || result.transcription.pcmFile == null) return
        when (stopped.reason) {
            CheckStop.POWER_SAVE -> checkInsistedOn += RunVerdict.POWER_SAVE_MODE
            CheckStop.HEAT -> checkInsistedOn += RunVerdict.WAIT_UNTIL_COOLER
            else -> Unit
        }
        // The process of a cancelled run may still be ending; the new run waits for that.
        _secondPass.value = SecondPass.Running(0)
        startWorkService()
        checkJob = scope.launch {
            store { it.copy(check = CheckRecord(CheckStatus.OPEN)) }
            check()
        }
    }

    /** "Abbrechen" while "Genau" checks. The text of "Schnell" stays. */
    fun cancelCheck() {
        if (_secondPass.value !is SecondPass.Running) return
        checkJob?.cancel()
        checkJob = scope.launch { stopCheck(CheckStop.CANCELLED) }
    }

    /** Switches between both texts of a checked voice note. */
    fun showVersion(accurate: Boolean) {
        val both = versions ?: return
        _change.value = null
        if (_flow.value is TldhUiState.Result) _flow.value = if (accurate) both.accurate else both.quick
    }

    /** Runs "Genau" on the working copy the result was made from. Whatever goes wrong here leaves the result alone. */
    private suspend fun check() {
        // First the result has to be on the screen for a moment: if the app dies now, it is not showing it that failed.
        if (uiVisible) withTimeoutOrNull(RESULT_SHOWN_MAX_MS) { resultShown.first { it } }
        try {
            val id = (activeRecord ?: return).id
            val pcm = jobStore.pcmFileOf(id)
            val recognizer = recognizers.getValue(CohereNano.engine)
            val (_, threads, run, performance) = recognizing.withLock {
                val state = withContext(Dispatchers.IO) { phone.state() }
                val verdict = RunCheck.decide(
                    CohereNano.needs,
                    state,
                    insisted = RunVerdict.POWER_SAVE_MODE in checkInsistedOn,
                    evenIfHot = RunVerdict.WAIT_UNTIL_COOLER in checkInsistedOn
                )
                val inTheWay = when (verdict) {
                    RunVerdict.START -> null
                    RunVerdict.TOO_LITTLE_MEMORY -> CheckStop.MEMORY
                    RunVerdict.POWER_SAVE_MODE -> CheckStop.POWER_SAVE
                    RunVerdict.WAIT_UNTIL_COOLER -> CheckStop.HEAT
                }
                if (inTheWay != null) {
                    stopCheck(inTheWay)
                    return
                }
                val counted = (activeRecord ?: return).let { it.copy(resultOpens = 0, check = CheckRecord(CheckStatus.OPEN, (it.check?.attempts ?: 0) + 1)) }
                // At once: what the user corrects while this is written must not be lost.
                activeRecord = counted
                // Without a stored count nothing starts: it could repeat on every start.
                withContext(storing) { jobStore.write(counted) }
                val threads = threadsFor(CohereNano.engine, state)
                val running = currentCoroutineContext()[Job]
                val (run, performance) = recognize(counted, CohereNano, pcm, threads.count) { progress, _ ->
                    // A process that is being ended can still have something to say.
                    _secondPass.update { if (it is SecondPass.Running && running?.isActive == true) SecondPass.Running(progress) else it }
                }
                noteSpeed(CohereNano, pcm, run, state)
                Recognized(counted, threads, run, performance)
            }
            if (run.transcript.isBlank() && !activeRecord?.transcript.isNullOrBlank()) {
                // No text at all is no better version of one.
                stopCheck(CheckStop.FAILED)
                return
            }
            val (gaps, possibleGaps) = findGaps(pcm, (activeRecord ?: return).sampleRate, run)
            finishCheck(
                CheckResult(
                    transcript = run.transcript.takeIf { it.isNotBlank() },
                    words = run.words,
                    gaps = gaps,
                    possibleGaps = possibleGaps,
                    performance = performance,
                    modelId = CohereNano.id,
                    modelName = nameOf(CohereNano, recognizer, threads),
                    elapsedMs = run.elapsedMs
                ),
                pcm
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Check failed: ${error.javaClass.simpleName}")
            stopCheck(
                when {
                    error is DamagedModelException -> CheckStop.DAMAGED
                    isMemoryShort(error) -> CheckStop.MEMORY
                    else -> CheckStop.FAILED
                }
            )
        }
    }

    /** Adds the second text to the open voice note, as it is by then: the user may be correcting it all the time. */
    private suspend fun finishCheck(result: CheckResult, pcm: File) {
        val record = activeRecord ?: return
        val check = CheckRecord(CheckStatus.DONE, attempts = record.check?.attempts ?: 1, result = result)
        val both = withContext(Dispatchers.Default) { versionsOf(record.copy(check = check), pcm) }
        val checked = (activeRecord ?: return).let {
            // In the background the accurate text is about to be shown for the first time.
            it.copy(resultOpens = if (uiVisible) it.resultOpens else 1, check = check)
        }
        activeRecord = checked
        storeIfPossible(checked)
        // Otherwise something was corrected while this was written, and both are there already, with that.
        if (versions == null) showChecked(both)
        if (activeRecord?.corrections !== record.corrections) rebuildResult()
    }

    /**
     * Never changes a text somebody is reading: there the accurate one is only offered. The same if they have left in
     * the middle of correcting a place: they come back to what they were doing.
     */
    private fun showChecked(both: Versions) {
        versions = both
        if (!uiVisible && _drafts.value.quick == null) _flow.value = both.accurate
        _secondPass.value = both.done
        if (!uiVisible) WorkNotifications.notifyFinished(context, both.accurate)
    }

    private suspend fun stopCheck(reason: CheckStop) {
        _secondPass.value = SecondPass.Stopped(reason)
        // Somebody who has not read the text yet learns that it is there now.
        if (!uiVisible && !resultShown.value && reason != CheckStop.CANCELLED) WorkNotifications.notifyFinished(context, _flow.value)
        store { it.copy(check = CheckRecord(CheckStatus.STOPPED, it.check?.attempts ?: 0, reason)) }
    }

    /** Changes the state of the open voice note, as it is now, and stores it. */
    private suspend fun store(change: (JobRecord) -> JobRecord) {
        val changed = change(activeRecord ?: return)
        activeRecord = changed
        storeIfPossible(changed)
    }

    /**
     * Both texts of a checked job. Takes a moment, so call it off the main thread. The comparison is the longest part
     * and stays the same, so hand it in as [known] when only corrections have changed.
     */
    private fun versionsOf(record: JobRecord, pcm: File?, known: TextComparison? = null): Versions {
        val result = requireNotNull(record.check?.result)
        val source = record.subtitle.removeSuffix(" · ${UiText.transcribedIn(record.elapsedMs)}")
        val accurate = record.copy(
            subtitle = listOfNotNull(source, UiText.checkedIn(result.elapsedMs)).joinToString(" · "),
            transcript = result.transcript,
            performance = result.performance,
            modelId = result.modelId,
            modelName = result.modelName,
            elapsedMs = result.elapsedMs
        )
        val comparison = known ?: TextComparison.of(record.words, result.words)
        val text = textOf(record, TextVersion.ACCURATE, comparison)
        val open = comparison.openIn(text, record.words)
        val critical = open.critical(record.words, text.words, text.gaps)
        // Where the user is asked about a correction of theirs, one question is enough.
        val asked = text.questions.flatMap { text.unitsIn(it.place) }.toSet()
        val listed = critical.filterNot { (difference) ->
            (difference.accurate.from until difference.accurate.to).any { text.unitAt(it) in asked } || asked.any { it.opening?.difference?.quick == difference.quick }
        }
        val shown = resultOf(accurate, text, pcm, doubtful = critical.flatMap { it.difference.accurate.from until it.difference.accurate.to }.toSet())
        val details = comparison.differences.let { all ->
            "Vergleich mit „Schnell“: ${UiText.differences(all.size)}, davon ${all.count { it.critical }} bei Zahlen, Zeiten oder Verneinungen"
        }
        return Versions(
            quick = resultOf(record, textOf(record, TextVersion.QUICK, comparison), pcm),
            accurate = shown.copy(
                summary = shown.summary.copy(technicalDetails = shown.summary.technicalDetails + details),
                checked = CheckedText(open, record.words, listed)
            ),
            comparison = comparison,
            done = SecondPass.Done(open.differences.size, critical.size, text.questions.size)
        )
    }

    // --- What the user says about the text ---

    private val shownText: CorrectedText? get() = (_flow.value as? TldhUiState.Result)?.text

    /** Opens a place of the text on the screen, or another one instead. Null closes it, with what was typed for it. */
    fun openPlace(place: TextPlace?) {
        if (place != null) _change.value = null
        setDraft(place?.let { Draft(it) })
    }

    /** What is typed for the open place so far. Null goes back to only looking at it. */
    fun type(text: String?) {
        val draft = shownText?.let { _drafts.value.of(it.version) } ?: return
        setDraft(draft.copy(typed = text?.take(Correction.MAX_CHARS)))
    }

    /** What the other recognition understood at [place], unless it is the same. Null also without another one. */
    fun otherAt(place: TextPlace): List<TranscriptWord>? {
        val both = versions ?: return null
        val text = shownText ?: return null
        val there = both.comparison.links.counterpart(text.version, place.range).takeIf { it.whole } ?: return null
        val words = there.range.of(both.of(text.version.other).text.recognized)
        fun textOf(words: List<TranscriptWord>) = words.joinToString(" ") { it.text }
        return words.takeUnless { SpokenForm.same(textOf(it), textOf(text.wordsIn(place))) }
    }

    /** At the open place the user says what is said. Empty: nothing. */
    fun correctPlace(said: String) = changeAtPlace { text, corrections, place ->
        UiText.changed(text, place, Correction.clean(said)) to text.correct(corrections, place, said)
    }

    /** "Stimmt so" */
    fun confirmPlace() = changeAtPlace { text, corrections, place ->
        (if (text.wordsIn(place).isEmpty()) UiText.NOTHING_MISSING else UiText.CONFIRMED) to text.confirm(corrections, place)
    }

    /** "Zurücksetzen": what was recognized is back, in both texts. */
    fun resetPlace() = changeAtPlace { text, corrections, place ->
        UiText.reset(text, place) to corrections - text.unitsIn(place).mapNotNull { it.correction }.toSet()
    }

    /** The answer to "Deine Korrektur: …, übernehmen?" */
    fun answer(question: CorrectionQuestion, accept: Boolean) {
        val text = shownText ?: return
        val record = activeRecord ?: return
        if (question.correction !in record.corrections) return
        change(if (accept) UiText.ACCEPTED else UiText.DECLINED, text.answer(record.corrections, question, accept))
        // The list can be answered while something is being typed for another place.
        if (_drafts.value.of(text.version)?.typed == null) setDraft(null)
    }

    /** "Rückgängig" */
    fun undoChange() {
        val change = _change.value ?: return
        _change.value = null
        setCorrections(change.before)
    }

    fun forgetChange(change: TextChange) {
        _change.compareAndSet(change, null)
    }

    private fun changeAtPlace(change: (CorrectedText, List<Correction>, TextPlace) -> Pair<String, List<Correction>>) {
        val text = shownText ?: return
        val record = activeRecord ?: return
        val place = _drafts.value.of(text.version)?.place ?: return
        val (message, corrections) = change(text, record.corrections, place)
        change(message, corrections)
        // Only now: should the app end in between, what was typed is still there.
        setDraft(null)
    }

    private fun change(message: String, corrections: List<Correction>) {
        val before = (activeRecord ?: return).corrections
        if (corrections == before) return
        _change.value = TextChange(message, before)
        setCorrections(corrections)
    }

    /** Stored at once. The result follows from it off the main thread, and the text on the screen stays until then. */
    private fun setCorrections(corrections: List<Correction>) {
        val record = (activeRecord ?: return).copy(corrections = corrections)
        activeRecord = record
        scope.launch { if (!storeIfPossible(record)) _change.update { it?.copy(stored = false) } }
        rebuildResult()
    }

    private fun rebuildResult() {
        rebuildJob?.cancel()
        rebuildJob = scope.launch { rebuild() }
    }

    private suspend fun rebuild() {
        while (true) {
            val record = activeRecord ?: return
            val pcm = (_flow.value as? TldhUiState.Result ?: return).transcription.pcmFile
            val comparison = versions?.comparison
            val checked = record.check?.result != null
            val both = if (checked) withContext(Dispatchers.Default) { versionsOf(record, pcm, comparison) } else null
            val single = if (checked) null else withContext(Dispatchers.Default) { resultOf(record, textOf(record), pcm) }
            // The check has ended meanwhile; another correction starts this again anyway.
            if (activeRecord?.check?.result !== record.check?.result) continue
            val version = shownText?.version ?: return
            if (both != null) {
                versions = both
                _secondPass.value = both.done
            }
            _flow.value = both?.of(version) ?: single ?: return
            return
        }
    }

    private fun setDraft(draft: Draft?) {
        val version = shownText?.version ?: return
        val drafts = _drafts.value.with(version, draft)
        if (drafts == _drafts.value) return
        _drafts.value = drafts
        val id = (activeRecord ?: return).id
        // Of letters typed quickly one after the other, only the last state has to be written.
        draftsJob?.cancel()
        draftsJob = scope.launch {
            withContext(storing) {
                try {
                    jobStore.writeDrafts(id, drafts)
                } catch (error: Exception) {
                    Log.w(TAG, "Draft not stored: ${error.javaClass.simpleName}")
                }
            }
        }
    }

    /** What a restart does with the check of a stored result. */
    private fun checkAfterRestart(record: JobRecord): JobRecord {
        val check = record.check?.takeIf { it.status == CheckStatus.OPEN } ?: return record
        val stop = when {
            cancelWaiting -> CheckStop.CANCELLED
            check.attempts >= JobRecovery.MAX_ATTEMPTS -> CheckStop.INTERRUPTED
            else -> return record
        }
        return record.copy(check = CheckRecord(CheckStatus.STOPPED, check.attempts, stop))
    }

    /**
     * Ends the job only if the file itself is unusable (rejected or not decodable). Everything else
     * can work on another attempt: the job stays and the user decides.
     */
    private suspend fun afterFailure(error: Throwable): TldhUiState {
        Log.w(TAG, "Voice note failed: ${error.javaClass.simpleName}")
        val record = activeRecord
        if (error is PhoneNotReadyException) {
            val question = interrupted(record, RunFailures.describe(error))
                .copy(notReady = error.verdict, mayInsist = RunCheck.mayInsist(error.model.needs, error.verdict))
            val quickWorks = TinyAsrGerman.let { it in offeredModels && it !in _models.value.failed }
            return when {
                // No recognition is easier on a hot phone than waiting.
                error.verdict == RunVerdict.WAIT_UNTIL_COOLER -> question.copy(triedWith = null)
                // On a phone with little memory, Whisper would ask for every voice note.
                error.verdict == RunVerdict.TOO_LITTLE_MEMORY && error.model.engine == RecognitionEngine.WHISPER -> question.copy(quickInstead = quickWorks)
                else -> question
            }
        }
        return when {
            record?.status == JobStatus.DONE -> interrupted(record, RunFailures.RESULT_NOT_SHOWN)
            record != null && record.status != JobStatus.PREPARING ->
                interrupted(record, RunFailures.describe(error), damaged = error is DamagedModelException)
            RunFailures.isTemporary(error) -> interrupted(record, RunFailures.describe(error))
            else -> {
                endActiveJob()
                TldhUiState.Error(
                    "Diese Datei geht leider nicht",
                    (error as? AudioIngestException)?.message
                        ?: "tl;dh konnte die Aufnahme nicht lesen. Teile sie noch einmal oder öffne eine andere Datei."
                )
            }
        }
    }

    private fun interrupted(record: JobRecord?, problem: RunProblem, damaged: Boolean = false): TldhUiState.Interrupted {
        // Another recognition helps only once the recording is complete, and no more when there is a result.
        val open = record?.takeIf { it.status == JobStatus.READY || it.status == JobStatus.TRANSCRIBING }
        return TldhUiState.Interrupted(
            title = record?.title ?: unprepared?.let { UiText.title(it.origin) } ?: "Sprachnachricht",
            problem = problem,
            triedWith = open?.let { RecognitionModels.byId(it.modelId) ?: _models.value.first },
            damaged = damaged
        )
    }

    /** What [record] goes on with: the recognition it was started with, if it is still there. */
    private fun modelFor(record: JobRecord): RecognitionModel? =
        _models.value.let { models -> if (record.modelId == null) models.first else models.installed.firstOrNull { it.id == record.modelId } }

    /**
     * Transcribes a stored job again, from its working copy and with the model it was started with. If
     * that is gone, the user chooses in the setup.
     */
    private suspend fun resumeJob(record: JobRecord) {
        if (recognizers.isEmpty()) {
            _flow.value = notPossibleHere()
            return
        }
        val model = modelFor(record)
        if (model == null) {
            _flow.value = TldhUiState.NeedsModel
            return
        }
        // Counted before the screen changes and the service starts, so a crash in either counts too.
        // Without a stored count nothing starts: it could repeat on every start.
        val counted = try {
            countAttempt(record, model)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            _flow.value = interrupted(record, RunFailures.describe(error))
            return
        }
        val token = showProcessing(record.title, record.subtitle)
        runAndShow(token) { runTranscription(counted, model, token, prepareMs = null) }
    }

    /** Ends the current voice note: stops work, deletes audio and transcript, back to start. */
    fun endSession(message: String?) {
        processingJob?.cancel()
        endActiveJob()
        _flow.value = TldhUiState.Idle
        _toast.value = message
    }

    /**
     * The open job is over. Its folder leaves the job list with one rename; the files are removed
     * right after, off the main thread. A failed rename falls back to deleting the folder directly.
     *
     * The rename is the only access to voice-note files that stays on the main thread: when this
     * returns, the job must be out of the list. Done later, a new job could be created next to it, or
     * the app could be killed in between, and a voice note the user has just closed would be back on
     * the next start.
     */
    private fun endActiveJob() {
        unprepared = null
        insistedOn = emptySet()
        checkInsistedOn = emptySet()
        checkJob?.cancel()
        rebuildJob?.cancel()
        draftsJob?.cancel()
        _secondPass.value = null
        versions = null
        _drafts.value = Drafts()
        _change.value = null
        val ended = listOfNotNull(activeRecord?.id) + unreadable
        activeRecord = null
        unreadable = emptyList()
        if (ended.isEmpty()) return
        val left = ended.filterNot { jobStore.retire(it) }
        scope.launch(Dispatchers.IO) {
            left.forEach { jobStore.discard(it) }
            jobStore.purgeRetired()
        }
    }

    /**
     * Start-up: restores the job left by an earlier run. A finished result is shown at once, an
     * interrupted transcription runs again, and after two failed attempts the user is asked. The work
     * itself runs as [processingJob]; whoever waits for the restore only waits for the decision.
     */
    private suspend fun restoreOpenJob() {
        val recovered = try {
            readOpenJob()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Open job not readable: ${error.javaClass.simpleName}")
            unreadable = withContext(Dispatchers.IO) { jobStore.ids() }
            when {
                newNoteWaiting -> Unit
                cancelWaiting -> endSession(TOAST_CANCELLED)
                unreadable.isNotEmpty() -> _flow.value = interrupted(null, RunFailures.NOT_READABLE)
            }
            return
        }
        if (unreadable.isNotEmpty()) {
            // Read at the second try: whatever comes of it replaces the question.
            unreadable = emptyList()
            _flow.value = TldhUiState.Idle
        }
        if (recovered == null) return
        val record = checkAfterRestart(recovered.record)
        val action = recovered.action
        if (action is RecoveryAction.Discard) {
            _toast.value = when (action.reason) {
                DiscardReason.INCOMPLETE -> TOAST_INCOMPLETE
                DiscardReason.EXPIRED -> TOAST_EXPIRED
                DiscardReason.INVALID -> null
            }
            return
        }
        activeRecord = record
        when {
            // startVoiceNote is next and ends this job; don't start anything for it.
            newNoteWaiting -> Unit
            // "Abbrechen" in a notification of the earlier run. A finished result is not cancelled.
            cancelWaiting && record.status != JobStatus.DONE -> endSession(TOAST_CANCELLED)
            action == RecoveryAction.ShowResult -> processingJob = scope.launch { openStoredResult(record) }
            action == RecoveryAction.Resume -> {
                // A recognition that did not pass its test does not start on its own, or it could take the app down again.
                val failed = modelFor(record)?.let { model -> _models.value.tests[model]?.takeIf { !it.passed }?.let { model to it } }
                if (failed == null) processingJob = scope.launch { resumeJob(record) } else askAboutFailedTest(record, failed.first, failed.second)
            }
            else -> _flow.value = interrupted(
                record,
                if (record.status == JobStatus.DONE) RunFailures.RESULT_NOT_SHOWN else RunFailures.INTERRUPTED
            )
        }
    }

    private suspend fun readOpenJob(): Recovery? = withContext(Dispatchers.IO) {
        CliProcess.endLeftovers(recognizers.values.map { it.executable })
        jobStore.wipeLegacySessions(listOf(context.cacheDir, context.filesDir))
        jobStore.recover(System.currentTimeMillis())
    }

    /**
     * Shows a finished result again. Counted before, reset in [onResultShown]: if showing it kills the
     * app, the next starts notice and ask instead of crashing again.
     */
    private suspend fun openStoredResult(record: JobRecord) {
        val counted = record.copy(resultOpens = record.resultOpens + 1)
        activeRecord = counted
        storeIfPossible(counted)
        try {
            // Without a usable copy the text is still worth showing, only listening is off.
            val pcm = withContext(Dispatchers.IO) { jobStore.pcmFileOf(counted.id).takeIf { jobStore.pcmComplete(counted) } }
            val drafts = withContext(Dispatchers.IO) { jobStore.readDrafts(counted.id) }
            fun Draft.ifStillIn(text: CorrectedText) = takeIf { text.unitsIn(it.place).isNotEmpty() }
            if (counted.check?.status == CheckStatus.DONE) {
                val both = withContext(Dispatchers.Default) { versionsOf(counted, pcm) }
                _drafts.value = Drafts(drafts.quick?.ifStillIn(both.quick.text), drafts.accurate?.ifStillIn(both.accurate.text))
                versions = both
                _secondPass.value = both.done
                // Whoever was correcting the quick text goes on with that.
                _flow.value = if (_drafts.value.run { quick != null && accurate == null }) both.quick else both.accurate
            } else {
                val result = withContext(Dispatchers.Default) { resultOf(counted, textOf(counted), pcm) }
                _drafts.value = Drafts(quick = drafts.quick?.ifStillIn(result.text))
                showUnchecked(counted, result)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Stored result not readable: ${error.javaClass.simpleName}")
            _flow.value = interrupted(counted, RunFailures.RESULT_NOT_SHOWN)
        }
    }

    /** The result is on screen, so showing it does not crash the app. */
    fun onResultShown() {
        val record = activeRecord ?: return
        if (_flow.value !is TldhUiState.Result) return
        resultShown.value = true
        if (record.resultOpens > 0) scope.launch { store { it.copy(resultOpens = 0) } }
    }

    /** "Erneut versuchen": reads, prepares, transcribes or shows the voice note again, whatever is missing. */
    fun retryInterrupted() {
        if (_flow.value !is TldhUiState.Interrupted || processingJob?.isActive == true) return
        val pending = unprepared
        val record = activeRecord
        insistedOn = emptySet()
        when {
            unreadable.isNotEmpty() -> processingJob = scope.launch { restoreOpenJob() }
            pending != null -> process(pending)
            record == null -> endSession(null)
            record.status == JobStatus.DONE -> processingJob = scope.launch { openStoredResult(record) }
            else -> processingJob = scope.launch { resumeJob(record) }
        }
    }

    /**
     * "Trotzdem versuchen": the user knows that the phone is short of something. Too little memory is the same with
     * every voice note on a small phone, so that answer is kept for this recognition.
     */
    fun tryAnyway() {
        val state = _flow.value
        val record = activeRecord
        if (state !is TldhUiState.Interrupted || !state.mayInsist || record == null || processingJob?.isActive == true) return
        insistedOn = insistedOn + listOfNotNull(state.notReady)
        if (state.notReady == RunVerdict.TOO_LITTLE_MEMORY) state.triedWith?.let { setStartsAnyway(it, true) }
        processingJob = scope.launch { resumeJob(record) }
    }

    /** "Wieder fragen" in the settings. */
    fun askAboutMemoryAgain(model: RecognitionModel) = setStartsAnyway(model, false)

    private fun setStartsAnyway(model: RecognitionModel, anyway: Boolean) {
        prefs.edit().apply { if (anyway) putBoolean(startsAnywayKey(model), true) else remove(startsAnywayKey(model)) }.apply()
        _models.update { it.copy(startsAnyway = if (anyway) it.startsAnyway + model else it.startsAnyway - model) }
    }

    private fun startsAnywayKey(model: RecognitionModel) = "starts_anyway_${model.id}"

    /** The better way on a phone with little memory: "Schnell", loaded first if it is not there yet. */
    fun continueWithQuick() {
        val state = _flow.value
        if (state !is TldhUiState.Interrupted || !state.quickInstead || processingJob?.isActive == true) return
        _flow.value = TldhUiState.ChooseRecognition(state, reload = false)
        if (TinyAsrGerman in _models.value.installed) useInstalledModel(TinyAsrGerman) else downloadModel(TinyAsrGerman)
    }

    /** "Andere Erkennung wählen": the voice note stays as it is until one is picked. */
    fun chooseOtherRecognition() {
        val state = _flow.value
        if (state is TldhUiState.Interrupted && state.triedWith != null && processingJob?.isActive != true) {
            _flow.value = TldhUiState.ChooseRecognition(state, reload = false)
        }
    }

    /** "Neu laden" after the files of a recognition turned out to be damaged. */
    fun reloadRecognition() {
        val state = _flow.value
        if (state !is TldhUiState.Interrupted || !state.damaged || state.triedWith == null) return
        _flow.value = TldhUiState.ChooseRecognition(state, reload = true)
        downloadModel(state.triedWith)
    }

    /** Back to the question whether to retry or discard. */
    fun closeChoice() {
        _flow.update { if (it is TldhUiState.ChooseRecognition) it.interrupted else it }
    }

    /** "Verwerfen" */
    fun discardInterrupted() {
        endSession(TOAST_DISCARDED)
    }

    /** Thread-safe: recognizers report progress and text from threads of their own. */
    private fun updateProcessing(token: Int, change: (ProcessingInfo) -> ProcessingInfo) {
        _flow.update { current ->
            if (current is TldhUiState.Processing && current.info.token == token) TldhUiState.Processing(change(current.info)) else current
        }
    }

    /**
     * "Abbrechen" in the notification. Ends the voice note in every state before the finished result,
     * also while it only waits for the user (retry or discard, choosing a model). The notification can
     * be older than this process: then the job of the earlier run is ended as soon as it has been
     * read, instead of running again.
     *
     * @param voiceNote whether the notification was about a voice note; "Abbrechen" on a download
     * must not end a voice note that waits for it.
     */
    suspend fun cancelWork(voiceNote: Boolean) {
        downloadJob?.cancel()
        updates?.cancelDownload()
        if (!voiceNote) return
        if (restoreJob.isActive) {
            cancelWaiting = true
            restoreJob.join()
            cancelWaiting = false
        }
        if (_secondPass.value is SecondPass.Running) {
            cancelCheck()
            return
        }
        // Not only Processing: a resumed job counts its attempt before it shows up as that, and a job
        // that failed or was interrupted too often is waiting for an answer.
        val unfinished = (activeRecord != null || unprepared != null || unreadable.isNotEmpty()) && activeRecord?.status != JobStatus.DONE
        if (unfinished || _flow.value is TldhUiState.Processing) endSession(TOAST_CANCELLED)
    }

    fun consumeToast(message: String) {
        _toast.compareAndSet(message, null)
    }

    fun setThreadChoice(choice: Int) {
        _threadChoice.value = choice
        prefs.edit().putInt(KEY_THREADS, choice).apply()
    }

    /** Whoever picks "Genau" although "Schnell" is there as well wants to read only that. */
    fun activateModel(spec: RecognitionModel) {
        if (_models.value.testing != null) return
        if (spec == CohereNano && _models.value.canCheck) keepAutoCheck(false)
        modelStore.setActive(spec)
        _models.update { it.copy(active = spec, error = null) }
    }

    /** "Automatisch genau prüfen". Either way the text of "Schnell" comes first. */
    fun setAutoCheck(on: Boolean) {
        if (_models.value.testing != null) return
        activateModel(TinyAsrGerman)
        keepAutoCheck(on)
    }

    private fun keepAutoCheck(on: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CHECK, on).apply()
        _models.update { it.copy(autoCheck = on) }
    }

    fun useInstalledModel(spec: RecognitionModel) {
        activateModel(spec)
        continueAfterSetup()
    }

    fun deleteModels(models: List<RecognitionModel>) {
        if (_models.value.busy) return
        scope.launch(Dispatchers.IO) {
            models.forEach {
                modelStore.delete(it)
                testResults.remove(it)
                setStartsAnyway(it, false)
            }
            _models.update { it.copy(tests = it.tests - models.toSet()) }
            rereadModels()
        }
    }

    /** Looks at the model files again. Blocking: call from Dispatchers.IO. */
    private fun rereadModels() {
        val installed = modelStore.installed(offeredModels)
        val active = modelStore.active(offeredModels)
        val unfinished = modelStore.unfinished(offeredModels)
        _models.update { it.copy(installed = installed, active = active, unfinished = unfinished) }
    }

    /**
     * Loads [spec], tests it on this phone and then uses it, also for the voice note that waits for it. Until the test
     * is over, what was in use stays in use: a recognition that takes the app down must not be the one it starts with
     * next. If loading would take a lot of mobile data, it asks first ([ModelUiState.meteredQuestion]). Asking once is
     * enough: when the phone changes the network, the connection ends and so does the download.
     */
    fun downloadModel(spec: RecognitionModel, meteredAllowed: Boolean = false) {
        if (_models.value.busy) return
        val bytes = modelStore.missingBytes(spec)
        if (!meteredAllowed && bytes >= DeviceLimits.ASK_ON_METERED_FROM_BYTES && phone.onMeteredNetwork) {
            _models.update { it.copy(meteredQuestion = MeteredQuestion(spec, bytes), error = null) }
            return
        }
        // Written down: without a choice of the user, the files that are there decide, and [spec] is about to be one.
        _models.value.active?.let { modelStore.setActive(it) }
        _models.update { it.copy(download = ModelDownload(spec, 0f), error = null, meteredQuestion = null) }
        startWorkService()
        downloadJob = scope.launch {
            try {
                UpdateDownloadGuard(context).runGuardedDownload {
                    modelStore.download(spec) { progress ->
                        _models.update { models -> if (models.download?.spec == spec) models.copy(download = ModelDownload(spec, progress)) else models }
                    }
                }
                withContext(Dispatchers.IO) { rereadModels() }
                // Both at once, so the background service does not see a gap.
                _models.update { it.copy(download = null, testing = spec) }
                val result = testModel(spec)
                if (result == null || result.passed) {
                    // Chosen for a voice note that "Schnell" could not do: then it is not to come first again.
                    if ((_flow.value as? TldhUiState.ChooseRecognition)?.reload == false && spec == CohereNano && _models.value.canCheck) keepAutoCheck(false)
                    modelStore.setActive(spec)
                    _models.update { it.copy(active = spec) }
                    continueAfterSetup()
                } else {
                    afterFailedTest(spec, result)
                }
            } catch (cancelled: CancellationException) {
                _models.update { it.copy(download = null) }
                // Cancelled in the last moment, the model can already be complete.
                withContext(NonCancellable + Dispatchers.IO) { rereadModels() }
                throw cancelled
            } catch (error: Throwable) {
                Log.w(TAG, "Model download failed", error)
                withContext(Dispatchers.IO) { rereadModels() }
                _models.update { it.copy(download = null, error = RunFailures.describeDownload(error)) }
            }
        }
    }

    /** "Abbrechen" below the progress. What a large model has loaded so far stays for the next try. */
    fun cancelDownload() {
        if (_models.value.download != null) downloadJob?.cancel()
    }

    /** Mobile data stays untouched. */
    fun declineMetered() {
        _models.update { it.copy(meteredQuestion = null) }
    }

    /** Why something does not run on this phone at the moment. One sentence each, empty if all is well. */
    fun phoneNotes(): List<String> {
        val state = phone.state()
        val models = _models.value
        val verdicts = models.installed.associateWith { RunCheck.decide(it.needs, state, insisted = it in models.startsAnyway) }
        fun names(list: List<RecognitionModel>) = list.joinToString(" und ") { "„${it.qualityLabel}“" }
        return listOfNotNull(
            when {
                state.thermalStatus >= DeviceLimits.HOT -> "Dein Handy ist gerade zu warm. Neue Sprachnachrichten warten, bis es abgekühlt ist."
                state.thermalStatus >= DeviceLimits.WARM -> "Dein Handy ist gerade warm. tl;dh arbeitet deshalb etwas langsamer."
                else -> null
            },
            verdicts.filterValues { it == RunVerdict.TOO_LITTLE_MEMORY }.keys.toList().takeIf { it.isNotEmpty() }
                ?.let { "Für ${names(it)} ist gerade zu wenig Arbeitsspeicher frei." }
        )
    }

    /** What the settings say about this phone. */
    val phoneTier: DeviceTier get() = tier
    val phoneRamGb: Int get() = phone.hardware.soldWithGb

    /** "Messen" in the settings. */
    fun measureSpeed(spec: RecognitionModel) {
        if (_models.value.busy || spec !in _models.value.installed || _flow.value is TldhUiState.Processing || _secondPass.value is SecondPass.Running) return
        _models.update { it.copy(testing = spec, error = null) }
        startWorkService()
        downloadJob = scope.launch { testModel(spec) }
    }

    /** A voice note is stored and starts as soon as a recognition is chosen. */
    private val waitsForRecognition: Boolean
        get() = activeRecord != null && (_flow.value == TldhUiState.NeedsModel || _flow.value is TldhUiState.ChooseRecognition)

    /**
     * Tests [spec] and keeps the result. Null if there is none: the phone is short of something or has run out of
     * memory, a voice note came in between, or one waits and the test would take too long. Then the voice note shows
     * how it does.
     */
    private suspend fun testModel(spec: RecognitionModel): TestResult? {
        val earlier = _models.value.tests[spec]
        val job = scope.async {
            recognizing.withLock {
                val state = withContext(Dispatchers.IO) { phone.state() }
                if (RunCheck.decide(spec.needs, state) != RunVerdict.START) return@withLock null
                val hurry = waitsForRecognition
                val limit = if (hurry) DeviceLimits.TEST_MAX_MS_WITH_VOICE_NOTE else DeviceLimits.TEST_MAX_MS
                withContext(Dispatchers.IO) { testResults.started(spec) }
                var result: TestResult? = null
                try {
                    result = selfTest.run(spec.engine, recognizers.getValue(spec.engine), modelStore.filesOf(spec), threadsFor(spec.engine, state).count, limit)
                        ?.takeUnless { it.outcome == TestOutcome.TOO_SLOW && hurry }
                } finally {
                    // Also when it was cancelled: only the end of the app leaves the note that it has started.
                    if (result == null && earlier != null) testResults.put(spec, earlier)
                    if (result == null && earlier == null) testResults.remove(spec)
                }
                result
            }
        }
        testJob = job
        val result = try {
            job.await()
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            job.cancel()
            _models.update { it.copy(testing = null) }
        }
        result?.let { keepTestResult(spec, it) }
        return result
    }

    /** What was in use before stays in use. A waiting voice note stays too, and the user decides. */
    private suspend fun afterFailedTest(spec: RecognitionModel, result: TestResult) {
        val record = activeRecord
        if (record != null && waitsForRecognition) {
            askAboutFailedTest(record.copy(attempts = 0), spec, result)
            if (!uiVisible) WorkNotifications.notifyFinished(context, _flow.value)
        } else {
            _models.update { it.copy(error = RunFailures.testVerdict(spec, result.outcome)) }
        }
    }

    /** Stored with the recognition it is about, so the question is the same after a restart. */
    private suspend fun askAboutFailedTest(record: JobRecord, model: RecognitionModel, result: TestResult) {
        val waiting = record.copy(modelId = model.id)
        activeRecord = waiting
        _flow.value = interrupted(waiting, RunFailures.testFailed(model, result.outcome))
        storeIfPossible(waiting)
    }

    /** The user closed the setup and confirmed that the waiting voice note goes with it. */
    fun closeSetup() {
        if (_flow.value == TldhUiState.NeedsModel) endSession(TOAST_DISCARDED)
    }

    /** After setup: continue with the voice note that is waiting, with the model just chosen. */
    private fun continueAfterSetup() {
        val record = activeRecord ?: return
        if (processingJob?.isActive == true) return
        insistedOn = emptySet()
        val next = when (_flow.value) {
            TldhUiState.NeedsModel -> record.copy(modelId = null)
            // The failures so far were those of another recognition (or of damaged files).
            is TldhUiState.ChooseRecognition -> record.copy(modelId = null, attempts = 0)
            else -> return
        }
        activeRecord = next
        processingJob = scope.launch { resumeJob(next) }
    }

    private fun startWorkService() {
        // A plain start (not startForegroundService): the service then promotes itself and, if
        // Android refuses that, keeps running without crashing. startForegroundService would
        // require startForeground() to succeed, or Android kills the app. Refused while tl;dh is in
        // the background; onVisible then starts it when the user is back.
        runCatching { context.startService(Intent(context, TldhWorkService::class.java)) }
    }

    private fun workStatus(flow: TldhUiState, secondPass: SecondPass?, models: ModelUiState, update: UpdateUiState): WorkStatus? {
        if (flow is TldhUiState.Processing) {
            val info = flow.info
            if (info.cooling) return WorkStatus("Dein Handy ist zu warm", "Startet von selbst, wenn es abgekühlt ist", null, true, waiting = true)
            return when (info.stage) {
                ProcessingStage.Prepare -> WorkStatus("Wird vorbereitet", "Sprachnachricht", null, true)
                ProcessingStage.Transcribe -> WorkStatus(
                    UiText.progressTitle(info.progress, info.remainingSeconds, info.checkFollows),
                    "Sprachnachricht",
                    info.progress,
                    true
                )
                ProcessingStage.Summarize -> WorkStatus(if (info.checkFollows) "Gleich lesbar" else "Gleich fertig", "Sprachnachricht", null, true)
            }
        }
        if (secondPass is SecondPass.Running) {
            return WorkStatus(UiText.checking(secondPass.progress), "Der schnelle Text ist schon lesbar.", secondPass.progress, true)
        }
        models.download?.let { download ->
            val percent = (download.progress * 100).toInt()
            return WorkStatus("$percent % geladen", "Erkennungsmodell, ${download.spec.downloadLabel}", percent, false)
        }
        models.testing?.let { return WorkStatus("Kurzer Test", "Erkennung „${it.qualityLabel}“", null, false) }
        if (update is UpdateUiState.Downloading) {
            val percent = (update.progress * 100).toInt()
            return WorkStatus("$percent % geladen", "Update auf ${update.update.version}", percent, false)
        }
        return null
    }

    companion object {
        const val TOAST_SESSION_DELETED = "Session gelöscht. Audio und Transkript sind weg."
        const val TOAST_CANCELLED = "Abgebrochen. Nichts wurde gespeichert."
        const val TOAST_DISCARDED = "Verworfen. Nichts wurde gespeichert."
        const val TOAST_EXPIRED = "Die Sprachnachricht war älter als 24 Stunden und wurde gelöscht."
        const val TOAST_INCOMPLETE = "Die Sprachnachricht war noch nicht vollständig übernommen. Bitte noch einmal teilen."
        private const val TAG = "TldhEngine"
        private const val WAVEFORM_BARS = 72
        private const val FINISH_ANIMATION_MS = 650L
        private const val PREFS = "tldh_settings"
        private const val KEY_THREADS = "whisper_threads"
        private const val KEY_AUTO_CHECK = "auto_check"
        private const val JOBS_DIR = "jobs"
        private const val TEST_DIR = "self-test"
        private const val TEST_SENTENCE = "sentence-de.ulaw"
        private const val PCM_SAMPLE_RATE = 16_000
        private const val WAITING_SETTLED_MS = 1_000L

        /** If the result is not on the screen by then, something else is, and the check starts all the same. */
        private const val RESULT_SHOWN_MAX_MS = 5_000L

        @Volatile
        private var instance: TldhEngine? = null

        fun get(context: Context): TldhEngine =
            instance ?: synchronized(this) {
                instance ?: TldhEngine(context.applicationContext).also { instance = it }
            }
    }
}
