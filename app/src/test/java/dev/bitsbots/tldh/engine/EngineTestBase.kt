package dev.bitsbots.tldh.engine

import android.app.ActivityManager
import android.app.Application
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.net.Uri
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import dev.bitsbots.tldh.job.JobMeta
import dev.bitsbots.tldh.job.JobRecord
import dev.bitsbots.tldh.job.JobStatus
import dev.bitsbots.tldh.job.JobStore
import dev.bitsbots.tldh.share.SharedAudio
import dev.bitsbots.tldh.transcription.ModelFile
import dev.bitsbots.tldh.transcription.RecognitionModel
import dev.bitsbots.tldh.transcription.RecognitionModelStore
import dev.bitsbots.tldh.transcription.RecognitionModels
import dev.bitsbots.tldh.transcription.TranscriptWord
import dev.bitsbots.tldh.transcription.WhisperModelCatalog
import dev.bitsbots.tldh.ui.AudioOrigin
import dev.bitsbots.tldh.ui.PendingAudio
import dev.bitsbots.tldh.updates.Checksum
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowMediaExtractor
import org.robolectric.shadows.ShadowNetworkInfo
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Runs the real [TldhEngine] on Robolectric with real files and a real child process that stands in
 * for whisper-cli, tinyasr-cli and cohere-cli. "Process death" means: the engine and its work are gone, the files
 * stay. Only a Whisper model is installed, as after an update from an earlier version.
 */
abstract class EngineTestBase {
    protected lateinit var app: Application
    protected lateinit var jobs: File
    private lateinit var lib: File

    @Before
    fun setUpEngine() {
        app = ApplicationProvider.getApplicationContext()
        lib = File(app.cacheDir, "fake-lib").apply { mkdirs() }
        FakeWhisper.installTo(File(lib, "libwhisper_cli.so"))
        FakeWhisper.installTo(File(lib, "libtinyasr_cli.so"))
        FakeWhisper.installTo(File(lib, "libcohere_cli.so"))
        quickOutput(QUICK_WORDS, QUICK_DONE)
        selfTestOutput(SELF_TEST_WORDS, QUICK_DONE)
        accurateOutput(QUICK_WORDS, QUICK_DONE)
        File(lib, "cohere-self-test.txt").writeText("$SELF_TEST_WORDS\n$QUICK_DONE")
        app.applicationInfo.nativeLibraryDir = lib.absolutePath
        jobs = File(app.noBackupFilesDir, "jobs")
        RecognitionModelStore.checksum = { file ->
            if (file in damagedFiles) "changed" else RecognitionModels.all.flatMap { it.files }.first { it.fileName == file.name }.sha256
        }
        installModel()
        phone()
        whisper("ok")
        killProcess()
    }

    @After
    fun tearDownEngine() {
        killProcess()
        RecognitionModelStore.checksum = Checksum::sha256
    }

    protected val engine: TldhEngine get() = TldhEngine.get(app)
    protected val state get() = engine.flow.value

    protected fun killProcess() {
        val field = TldhEngine::class.java.getDeclaredField("instance").apply { isAccessible = true }
        (field.get(null) as TldhEngine?)?.let { old ->
            val scope = TldhEngine::class.java.getDeclaredField("scope").apply { isAccessible = true }.get(old) as CoroutineScope
            scope.cancel()
            settle()
        }
        field.set(null, null)
        shadowOf(app).clearStartedServices()
    }

    /** What the phone reports. Without arguments one with 8 GB of which half is free, cool and not saving power. */
    protected fun phone(ramGb: Double = 7.4, freeMb: Long = 4_000, lowMemory: Boolean = false, heat: Int = 0, powerSave: Boolean = false) {
        shadowOf(app.getSystemService(ActivityManager::class.java)).setMemoryInfo(
            ActivityManager.MemoryInfo().also {
                it.totalMem = (ramGb * 1024 * 1024 * 1024).toLong()
                it.availMem = freeMb * 1024 * 1024
                it.lowMemory = lowMemory
                it.threshold = 216L * 1024 * 1024
            }
        )
        ShadowBuild.setSupportedAbis(arrayOf("arm64-v8a"))
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        power.setCurrentThermalStatus(heat)
        power.setIsPowerSaveMode(powerSave)
    }

    /** Files of the right size without content; [RecognitionModelStore.checksum] takes them for the real ones. */
    protected fun installModel(model: RecognitionModel = WhisperModelCatalog.base) = model.files.forEach { file ->
        val target = modelFile(model, file).apply { parentFile!!.mkdirs() }
        RandomAccessFile(target, "rw").use { it.setLength(file.sizeBytes) }
        damagedFiles -= target
    }

    /** The first file of [model] keeps its size but not its content. */
    protected fun damageModel(model: RecognitionModel): File = modelFile(model, model.files.first()).also { damagedFiles += it }

    private val damagedFiles = mutableSetOf<File>()

    protected fun removeModel(model: RecognitionModel = WhisperModelCatalog.base) =
        model.files.forEach { assertTrue(modelFile(model, it).delete()) }

    protected fun modelFile(model: RecognitionModel, file: ModelFile) = File(app.filesDir, "${model.directory}/${file.fileName}")

    /** What the fake tinyasr-cli prints, line by line. */
    protected fun quickOutput(vararg lines: String) = File(lib, "tinyasr-output.txt").writeText(lines.joinToString("\n"))

    /** The same for the sentence on which the app tries a new recognition. */
    protected fun selfTestOutput(vararg lines: String) = File(lib, "tinyasr-self-test.txt").writeText(lines.joinToString("\n"))

    /** Whether a tinyasr-cli has run to its end instead of being killed. */
    protected fun quickEnded() = File(lib, "tinyasr-ended").isFile

    /** The same for cohere-cli. */
    protected fun accurateOutput(vararg lines: String) = File(lib, "cohere-output.txt").writeText(lines.joinToString("\n"))

    protected fun accurateEnded() = File(lib, "cohere-ended").isFile

    /** Robolectric's phone is on mobile data unless told otherwise; that only matters for large downloads. */
    protected fun network(wifi: Boolean) {
        val type = if (wifi) ConnectivityManager.TYPE_WIFI else ConnectivityManager.TYPE_MOBILE
        shadowOf(app.getSystemService(ConnectivityManager::class.java))
            .setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED))
    }

    /** ok, hold (until [releaseWhisper]), killed, crashed, no-output, empty, block-state: see resources/fake-whisper. */
    protected fun whisper(mode: String) {
        File(lib, "release").delete()
        File(lib, "mode.txt").writeText(mode)
    }

    /** The same for cohere-cli alone, so that "Genau" can hold or fail after "Schnell" has worked. */
    protected fun accurate(mode: String) {
        File(lib, "release").delete()
        File(lib, "cohere-mode.txt").writeText(mode)
    }

    protected fun releaseWhisper() = File(lib, "release").writeText("")

    /** One output path per started whisper process; for the others "tinyasr " or "cohere " and the path of the input. */
    protected fun runs(): List<String> = File(lib, "runs.txt").takeIf { it.isFile }?.readLines().orEmpty()

    /** Lets the main thread and the IO threads work until [condition] holds. */
    protected fun await(what: String, condition: () -> Boolean) {
        val deadline = deadline(20)
        while (true) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            if (condition()) return
            assertTrue("Timed out waiting for: $what (state: ${describe(TldhEngine.get(app).flow.value)}, files: ${files()})", realNanos() < deadline)
            Thread.sleep(10)
        }
    }

    protected inline fun <reified T> awaitState(): T {
        await(T::class.java.simpleName) { state is T }
        return state as T
    }

    /** Time for things that must not happen. */
    protected fun settle(ms: Long = 400) {
        val deadline = realNanos() + TimeUnit.MILLISECONDS.toNanos(ms)
        while (realNanos() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    /** Robolectric replaces the System clocks in the code it loads; java.time keeps the real one. */
    private fun realNanos() = Duration.between(Instant.EPOCH, Instant.now()).toNanos()

    private fun deadline(seconds: Long) = realNanos() + TimeUnit.SECONDS.toNanos(seconds)

    private fun describe(value: Any) = value.toString().take(160)

    /** Everything in the job list. Entries may vanish while this runs. */
    protected fun files(dir: File = jobs): List<String> =
        dir.listFiles().orEmpty().flatMap { listOf(it.relativeTo(jobs).invariantSeparatorsPath) + files(it) }

    protected fun awaitNoJobFiles() = await("no job files") { files().isEmpty() }

    protected fun onDisk(): JobRecord = JobStore(jobs).read(jobs.list()!!.single())!!

    /** A job as an earlier process left it. */
    protected fun storedJob(
        status: JobStatus,
        attempts: Int = 0,
        resultOpens: Int = 0,
        createdAtMs: Long = System.currentTimeMillis(),
        withAudio: Boolean = true,
        modelId: String? = null,
        pcm: ByteArray = ByteArray(PCM_BYTES) { (it % 7).toByte() }
    ): JobRecord {
        val store = JobStore(jobs)
        val created = store.create("SHARE", "Sprachnachricht", "WhatsApp")
        if (withAudio) store.pcmFileOf(created.id).writeBytes(pcm)
        val record = if (status == JobStatus.PREPARING) {
            created.copy(createdAtMs = createdAtMs)
        } else {
            created.copy(
                status = status,
                attempts = attempts,
                resultOpens = resultOpens,
                modelId = modelId,
                createdAtMs = createdAtMs,
                meta = JobMeta("PTT-20270101-WA0001.opus", 4_000, "audio/ogg", "opus", 2_000, "OGG_OPUS", emptyList()),
                pcmBytes = pcm.size.toLong(),
                transcript = "Ich komme nicht um 17 Uhr.".takeIf { status == JobStatus.DONE },
                words = if (status == JobStatus.DONE) {
                    "Ich komme nicht um 17 Uhr.".split(" ").mapIndexed { i, word -> TranscriptWord(word, i * 300L, i * 300L + 200L, if (word == "nicht") 0.3f else 0.95f) }
                } else {
                    emptyList()
                }
            )
        }
        store.write(record)
        return record
    }

    /** A voice note in the messenger's folder, readable through its URI like a shared one. */
    protected fun voiceNote(name: String = "PTT-20270101-WA0001.opus", open: (File) -> InputStream = { it.inputStream() }): File {
        val file = File(app.cacheDir, "messenger/$name").apply { parentFile!!.mkdirs() }
        file.writeBytes("OggS".toByteArray() + ByteArray(24) + "OpusHead".toByteArray() + ByteArray(4_000) { it.toByte() })
        val uri = uriOf(file)
        ShadowMediaExtractor.addTrack(
            DataSource.toDataSource(app, uri, null),
            MediaFormat.createAudioFormat("audio/opus", 16_000, 1),
            ByteArray(6_400) { (it % 50).toByte() }
        )
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { open(file) }
        return file
    }

    protected fun share(file: File) = engine.process(PendingAudio(SharedAudio(uriOf(file), "audio/ogg"), AudioOrigin.SHARE))

    /** Ends with the name of the file on Windows, too. [Uri.fromFile] takes a whole path with backslashes for the name. */
    private fun uriOf(file: File): Uri = Uri.parse("file:///" + file.invariantSeparatorsPath.trimStart('/'))

    protected fun startedServices(): Int {
        var count = 0
        while (shadowOf(app).nextStartedService != null) count++
        return count
    }

    protected companion object {
        /** Two seconds. */
        const val PCM_BYTES = 64_000
        const val QUICK_WORDS = """{"type":"words","position":1.00,"words":[""" +
            """{"text":"Grüße,","start":0.12,"end":0.48,"p":0.9500},{"text":"bis","start":0.48,"end":0.60,"p":0.9900},""" +
            """{"text":"17:30","start":0.60,"end":0.88,"p":0.2100},{"text":"Uhr.","start":0.88,"end":1.00,"p":0.9100}]}"""
        const val QUICK_DONE = """{"type":"done"}"""
        const val SELF_TEST_WORDS = """{"type":"words","position":12.00,"words":[""" +
            """{"text":"Er","start":0.1,"end":0.2,"p":0.99},{"text":"schrieb","start":0.2,"end":0.5,"p":0.99},""" +
            """{"text":"Geschichten,","start":0.5,"end":1.0,"p":0.99},{"text":"wunderbare","start":1.0,"end":1.5,"p":0.99},""" +
            """{"text":"Geschichten","start":1.5,"end":2.0,"p":0.99},{"text":"zu","start":2.0,"end":2.1,"p":0.99},""" +
            """{"text":"ihren","start":2.1,"end":2.3,"p":0.99},{"text":"Bildern.","start":2.3,"end":2.9,"p":0.99}]}"""
        const val DAY_MS = 24L * 60L * 60L * 1000L
    }
}

/** The fake recognizers: a shell script, or on Windows a small program built with the system's C# compiler. */
private object FakeWhisper {
    private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    private val program: File by lazy {
        val dir = Files.createTempDirectory("fake-whisper").toFile()
        if (windows) buildForWindows(dir) else File(dir, "fake-whisper.sh").also { copyResource("fake-whisper.sh", it) }
    }

    fun installTo(target: File) {
        program.copyTo(target, overwrite = true)
        assertTrue(target.setExecutable(true))
    }

    private fun buildForWindows(dir: File): File {
        val compiler = File(System.getenv("WINDIR") ?: "C:\\Windows", "Microsoft.NET\\Framework64\\v4.0.30319\\csc.exe")
        assumeTrue("C# compiler for the fake whisper-cli not found", compiler.isFile)
        val source = File(dir, "FakeWhisper.cs").also { copyResource("FakeWhisper.cs", it) }
        val exe = File(dir, "fake-whisper.exe")
        val build = ProcessBuilder(compiler.path, "/nologo", "/out:${exe.path}", source.path).redirectErrorStream(true).start()
        val output = build.inputStream.bufferedReader().readText()
        assertEquals(output, 0, build.waitFor())
        return exe
    }

    private fun copyResource(name: String, target: File) =
        requireNotNull(javaClass.getResourceAsStream("/fake-whisper/$name")).use { input -> target.outputStream().use { input.copyTo(it) } }
}
