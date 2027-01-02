package dev.bitsbots.tldh.transcription

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Runs tinyasr-cli (native/tinyasr-cli), the recognition behind "Schnell". It reads the working copy
 * directly and prints its result, so a run leaves no files behind.
 */
class TinyAsrTranscriber(override val executable: File) : SpeechRecognizer {
    override val details = "Modell fr-de"

    override suspend fun recognize(request: RecognitionRequest, listener: RecognitionListener): RecognitionResult {
        val (model, voiceActivity) = request.modelFiles
        return TinyAsrOutput.of("tinyasr-cli", executable, listOf("--model", model.absolutePath, "--vad", voiceActivity.absolutePath), request, listener)
    }
}

/** Collects what tinyasr-cli and cohere-cli print, one JSON object per line; the format is described in their sources. */
internal class TinyAsrOutput {
    class Piece(val text: String, val positionMs: Long)

    companion object {
        const val READY = """{"type":"ready"}"""

        /** Runs one of them on the working copy, which it reads directly. It leaves no files behind. */
        suspend fun of(
            name: String,
            executable: File,
            modelArguments: List<String>,
            request: RecognitionRequest,
            listener: RecognitionListener
        ): RecognitionResult = withContext(Dispatchers.IO) {
            require(request.sampleRate == 16_000) { "$name braucht 16 kHz." }
            val started = System.currentTimeMillis()
            val audioMs = request.audioMs.coerceAtLeast(1)
            val output = TinyAsrOutput()
            CliProcess.run(
                name = name,
                command = listOf(executable.absolutePath) + modelArguments +
                    listOf("--pcm", request.pcmFile.absolutePath, "--lang", "de", "--threads", request.threads.toString()),
                request = request,
                onStarted = listener.onStarted,
                onStdout = { line ->
                    if (line == READY) listener.onReady()
                    output.accept(line)?.let { piece ->
                        if (piece.text.isNotEmpty()) listener.onText(piece.text)
                        listener.onProgress((piece.positionMs * 100 / audioMs).toInt().coerceIn(0, 100))
                    }
                }
            )
            val words = output.result()
            RecognitionResult(
                transcript = words.joinToString(" ") { it.text },
                words = words,
                elapsedMs = System.currentTimeMillis() - started,
                speech = output.speech()
            )
        }
    }

    private val words = mutableListOf<TranscriptWord>()
    private var speech: List<TimeSpan>? = null
    private var damaged = false
    private var done = false

    /** The words of this line and how far the recording is recognized, or null if it holds none of that. */
    @Synchronized
    fun accept(line: String): Piece? {
        if (line.isBlank()) return null
        return try {
            val json = JSONObject(line)
            when (json.getString("type")) {
                "done" -> null.also { done = true }
                "words" -> {
                    val piece = words(json)
                    val position = milliseconds(json, "position") ?: 0L
                    words += piece
                    Piece(piece.joinToString(" ") { it.text }, position)
                }
                // Left out at first and found in a second try: these belong between words already read.
                "found" -> {
                    val found = words(json)
                    val start = found.firstNotNullOfOrNull { it.startMs } ?: 0L
                    val place = words.indexOfFirst { (it.startMs ?: -1L) >= start }.takeIf { it >= 0 } ?: words.size
                    words.addAll(place, found)
                    null
                }
                "speech" -> {
                    val array = json.getJSONArray("sections")
                    speech = List(array.length()) { i ->
                        array.getJSONArray(i).let { TimeSpan(Math.round(it.getDouble(0) * 1000), Math.round(it.getDouble(1) * 1000)) }
                    }
                    null
                }
                else -> null
            }
        } catch (_: Exception) {
            // Words are missing here. That must not pass as a complete transcript.
            damaged = true
            null
        }
    }

    /** All words, or an error if the output was cut off: a shortened transcript must never look complete. */
    @Synchronized
    fun result(): List<TranscriptWord> {
        if (!done || damaged) throw RecognizerOutputException("Die Ausgabe der Erkennung ist unvollständig.")
        return words.toList()
    }

    @Synchronized
    fun speech(): List<TimeSpan>? = speech

    private fun words(json: JSONObject): List<TranscriptWord> {
        val array = json.getJSONArray("words")
        return List(array.length()) { word(array.getJSONObject(it)) }.filter { it.text.isNotEmpty() }
    }

    private fun word(json: JSONObject) = TranscriptWord(
        text = json.getString("text").trim(),
        startMs = milliseconds(json, "start"),
        endMs = milliseconds(json, "end"),
        // Not knowing how sure a word is counts as unsure.
        probability = json.optDouble("p").takeIf { it.isFinite() }?.toFloat()?.coerceIn(0f, 1f) ?: 0f
    )

    private fun milliseconds(json: JSONObject, key: String): Long? =
        json.optDouble(key).takeIf { it.isFinite() }?.let { Math.round(it * 1000) }
}
