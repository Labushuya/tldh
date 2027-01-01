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

    override suspend fun recognize(request: RecognitionRequest, listener: RecognitionListener): RecognitionResult = withContext(Dispatchers.IO) {
        require(request.sampleRate == 16_000) { "TinyASR braucht 16 kHz." }
        val started = System.currentTimeMillis()
        val (model, voiceActivity) = request.modelFiles
        val audioMs = request.audioMs.coerceAtLeast(1)
        val output = TinyAsrOutput()
        CliProcess.run(
            name = "tinyasr-cli",
            command = listOf(
                executable.absolutePath,
                "--model", model.absolutePath,
                "--vad", voiceActivity.absolutePath,
                "--pcm", request.pcmFile.absolutePath,
                "--lang", "de",
                "--threads", request.threads.toString()
            ),
            request = request,
            onStarted = listener.onStarted,
            onStdout = { line ->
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
            elapsedMs = System.currentTimeMillis() - started
        )
    }
}

/** Collects what tinyasr-cli prints, one JSON object per line; the format is described in its main.rs. */
internal class TinyAsrOutput {
    class Piece(val text: String, val positionMs: Long)

    private val words = mutableListOf<TranscriptWord>()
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
                    val array = json.getJSONArray("words")
                    val piece = List(array.length()) { word(array.getJSONObject(it)) }.filter { it.text.isNotEmpty() }
                    val position = milliseconds(json, "position") ?: 0L
                    words += piece
                    Piece(piece.joinToString(" ") { it.text }, position)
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
