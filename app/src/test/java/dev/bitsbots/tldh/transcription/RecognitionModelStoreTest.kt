package dev.bitsbots.tldh.transcription

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import dev.bitsbots.tldh.device.PhoneNeeds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

/** Downloads from a real HTTP server on this machine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecognitionModelStoreTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val store = RecognitionModelStore(app)
    private val dir = File(app.filesDir, "test-models")

    /** What the server sends per path; null stands for an error 503. */
    private val served = mutableMapOf<String, ByteArray?>()
    private val requests = mutableListOf<String>()

    /** Sends only the first half of a file until this is open. */
    @Volatile
    private var rest = CountDownLatch(0)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { exchange ->
            val path = exchange.requestURI.path
            synchronized(requests) { requests += path }
            val body = served[path]
            if (body == null) {
                exchange.sendResponseHeaders(503, -1)
            } else {
                exchange.sendResponseHeaders(200, body.size.toLong())
                runCatching {
                    exchange.responseBody.write(body, 0, body.size / 2)
                    exchange.responseBody.flush()
                    rest.await(20, TimeUnit.SECONDS)
                    exchange.responseBody.write(body, body.size / 2, body.size - body.size / 2)
                }
            }
            exchange.close()
        }
    }

    private val speech = Random(1).nextBytes(700_000)
    private val pauses = Random(2).nextBytes(90_000)

    private class TestModel(override val files: List<ModelFile>) : RecognitionModel {
        override val id = "test"
        override val engine = RecognitionEngine.TINYASR
        override val displayName = "Test"
        override val qualityLabel = "Test"
        override val description = ""
        override val directory = "test-models"
        override val needs = PhoneNeeds(memory = 0)
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun gzip(bytes: ByteArray) = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    private fun modelFile(name: String, content: ByteArray, packed: Boolean = true): ModelFile {
        val sent = if (packed) gzip(content) else content
        served["/$name"] = sent
        return ModelFile(
            name, "http://127.0.0.1:${server.address.port}/$name", sha256(content), content.size.toLong(),
            if (packed) PackedFile(sha256(sent), sent.size.toLong()) else null
        )
    }

    private lateinit var model: TestModel

    @Before
    fun start() {
        server.start()
        model = TestModel(listOf(modelFile("speech", speech), modelFile("pauses", pauses)))
    }

    @After
    fun stop() {
        rest.countDown()
        server.stop(0)
    }

    private fun download(store: RecognitionModelStore = this.store, onProgress: (Float) -> Unit = {}) =
        runBlocking { runCatching { store.download(model, onProgress) }.exceptionOrNull() }

    private fun filesOnDisk() = dir.list().orEmpty().toSet()

    @Test
    fun loadsUnpacksAndChecksEveryFile() {
        val progress = mutableListOf<Float>()
        assertNull(download { progress += it })
        assertTrue(store.isInstalled(model))
        assertEquals(setOf("speech", "pauses"), filesOnDisk())
        assertTrue(store.filesOf(model)[0].readBytes().contentEquals(speech))
        assertTrue(store.filesOf(model)[1].readBytes().contentEquals(pauses))
        assertEquals(progress.sorted(), progress)
        assertEquals(1f, progress.last(), 0f)
    }

    @Test
    fun loadsFilesThatAreNotPacked() {
        model = TestModel(listOf(modelFile("plain", speech, packed = false)))
        assertNull(download())
        assertTrue(store.filesOf(model).single().readBytes().contentEquals(speech))
    }

    @Test
    fun aChangedFileIsRefusedBeforeItIsUnpacked() {
        served["/speech"] = served["/speech"]!!.clone().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        val error = download()
        assertTrue("$error", error is ModelDownloadException && error.message!!.contains("beschädigt"))
        assertFalse(store.isInstalled(model))
        assertEquals(emptySet<String>(), filesOnDisk())
    }

    @Test
    fun aFileWithTheWrongContentIsRefusedAfterUnpacking() {
        val good = model.files[0]
        listOf(good.copy(sha256 = "0".repeat(64)), good.copy(sizeBytes = good.sizeBytes - 1)).forEach { expected ->
            model = TestModel(listOf(expected, model.files[1]))
            val error = download()
            assertTrue("$error", error is ModelDownloadException && error.message!!.contains("beschädigt"))
            assertEquals(emptySet<String>(), filesOnDisk())
        }
    }

    @Test
    fun anInterruptedDownloadContinuesWithTheMissingFile() {
        val whole = served["/pauses"]!!
        served["/pauses"] = whole.copyOf(whole.size - 1)
        val error = download()
        assertTrue("$error", error is IOException && error !is ModelDownloadException)
        assertFalse(store.isInstalled(model))
        assertEquals(setOf("speech"), filesOnDisk())

        served["/pauses"] = whole
        requests.clear()
        val progress = mutableListOf<Float>()
        assertNull(download { progress += it })
        assertTrue(store.isInstalled(model))
        assertEquals(listOf("/pauses"), requests)
        assertTrue("Starts with what is already there", progress.first() > 0.8f)
    }

    @Test
    fun aServerErrorIsNamed() {
        served["/speech"] = null
        val error = download()
        assertTrue("$error", error is ModelDownloadException && error.message!!.contains("503"))
        assertFalse(store.isInstalled(model))
    }

    /** Cancels a download that hangs, once [hanging] says so. Nobody helps it along: the server stays silent. */
    private fun assertCancelsAtOnce(store: RecognitionModelStore, hanging: suspend (started: CompletableDeferred<Unit>) -> Unit) = runBlocking {
        val started = CompletableDeferred<Unit>()
        // Not a child of this block, which would otherwise wait for it as long as it hangs.
        val running = CoroutineScope(Dispatchers.Default).launch { store.download(model) { started.complete(Unit) } }
        withTimeout(20_000) { hanging(started) }
        running.cancel()
        assertNotNull("Still not cancelled after 2 s", withTimeoutOrNull(2_000) { running.join() })
        assertEquals(emptySet<String>(), filesOnDisk())
        assertFalse(store.isInstalled(model))
    }

    @Test
    fun cancellingWhileTheServerStopsSendingWorksAtOnceAndTheNextTryToo() {
        rest = CountDownLatch(1)
        assertCancelsAtOnce(store) { started ->
            started.await()
            assertTrue(filesOnDisk().toString(), filesOnDisk().single().endsWith(".part"))
        }
        // The first transfer is still open and must not get in the way.
        rest = CountDownLatch(0)
        assertNull(download())
        assertTrue(store.isInstalled(model))
    }

    @Test
    fun cancellingWhileTheServerDoesNotAnswerWorksAtOnce() {
        // Accepts the connection (the system does that) and never says anything.
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { silent ->
            model = TestModel(listOf(model.files[0].copy(url = "http://127.0.0.1:${silent.localPort}/speech")))
            assertCancelsAtOnce(store) { silent.accept().getInputStream().read() }
        }
    }

    @Test
    fun cancellingWhileThereIsNoConnectionYetWorksAtOnce() {
        val connecting = CompletableDeferred<Unit>()
        val never = CountDownLatch(1)
        // Connecting reacts neither to an interrupt nor to disconnect, like a phone that waits for a dead network.
        val offline = RecognitionModelStore(app, open = { url ->
            object : HttpURLConnection(URL(url)) {
                override fun connect() = Unit
                override fun usingProxy() = false
                override fun disconnect() = waitForever()
                override fun getResponseCode(): Int = -1.also { waitForever() }

                private fun waitForever() {
                    connecting.complete(Unit)
                    while (never.count > 0) runCatching { never.await() }
                }
            }
        })
        assertCancelsAtOnce(offline) { connecting.await() }
        never.countDown()
    }

    @Test
    fun aFileThatChangedOnThePhoneIsFoundDeletedAndLoadedAgain() {
        assertNull(download())
        assertFalse(store.removeDamaged(model))
        assertTrue(store.isInstalled(model))

        RandomAccessFile(store.filesOf(model)[0], "rw").use { file ->
            file.seek(350_000)
            val byte = file.read()
            file.seek(350_000)
            file.write(byte xor 1)
        }
        assertTrue("Same size, so it looks complete", store.isInstalled(model))
        assertTrue(store.removeDamaged(model))
        assertEquals(setOf("pauses"), filesOnDisk())
        assertEquals(mapOf<RecognitionModel, Long>(model to pauses.size.toLong()), store.unfinished(listOf(model)))

        requests.clear()
        assertNull(download())
        assertEquals(listOf("/speech"), requests)
        assertFalse(store.removeDamaged(model))
        assertEquals(emptyMap<RecognitionModel, Long>(), store.unfinished(listOf(model)))
    }

    @Test
    fun withoutEnoughSpaceNothingIsLoaded() {
        val full = RecognitionModelStore(app, freeBytes = { 100_000 })
        val error = download(full)
        assertTrue("$error", error is ModelDownloadException && error.message!!.contains("Zu wenig Speicherplatz"))
        assertTrue(requests.isEmpty())
        // Some file systems do not say how much is free.
        assertNull(download(RecognitionModelStore(app, freeBytes = { 0 })))
    }

    @Test
    fun whatAKilledDownloadLeftIsRemoved() {
        dir.mkdirs()
        File(dir, "speech.part").writeBytes(ByteArray(10))
        File(dir, "speech.unpacked.part").writeBytes(ByteArray(10))
        assertFalse(store.isInstalled(model))
        assertNull(download())
        assertEquals(setOf("speech", "pauses"), filesOnDisk())
        store.delete(model)
        assertEquals(emptySet<String>(), filesOnDisk())
    }

    // --- Which model is used ---

    private fun install(model: RecognitionModel) = store.filesOf(model).zip(model.files).forEach { (file, spec) ->
        file.parentFile!!.mkdirs()
        RandomAccessFile(file, "rw").use { it.setLength(spec.sizeBytes) }
    }

    @Test
    fun aNewInstallationHasNoModelUntilOneIsLoaded() {
        assertNull(store.active(RecognitionModels.all))
        install(TinyAsrGerman)
        assertSame(TinyAsrGerman, store.active(RecognitionModels.all))
    }

    @Test
    fun anUpdateKeepsTheWhisperModelTheUserChose() {
        install(WhisperModelCatalog.base)
        install(WhisperModelCatalog.small)
        // Written by earlier versions.
        app.getSharedPreferences("tldh_settings", 0).edit().putString("whisper_model_id", "small-q5_1").apply()
        assertEquals(WhisperModelCatalog.small, store.active(RecognitionModels.all))
        store.setActive(TinyAsrGerman)
        assertEquals("Not loaded yet", WhisperModelCatalog.base, store.active(RecognitionModels.all))
        install(TinyAsrGerman)
        assertSame(TinyAsrGerman, store.active(RecognitionModels.all))
    }

    @Test
    fun quickNeedsBothOfItsFiles() {
        install(TinyAsrGerman)
        assertTrue(store.filesOf(TinyAsrGerman)[1].delete())
        assertFalse(store.isInstalled(TinyAsrGerman))
        assertNull(store.active(RecognitionModels.all))
    }
}
