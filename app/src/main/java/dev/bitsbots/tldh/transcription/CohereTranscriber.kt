package dev.bitsbots.tldh.transcription

import android.content.Context
import java.io.File

/**
 * Runs cohere-cli (native/cohere-cli), the recognition behind "Genau". It cuts long recordings into pieces of up
 * to 30 s, so progress and text come piece by piece, as with TinyASR and in the same format.
 */
class CohereTranscriber(override val executable: File, private val variant: String) : SpeechRecognizer {
    override val details get() = variant

    override suspend fun recognize(request: RecognitionRequest, listener: RecognitionListener): RecognitionResult =
        TinyAsrOutput.of("cohere-cli", executable, listOf("--model", request.modelFiles.single().absolutePath), request, listener)

    companion object {
        /** The fastest build every core of this phone can run, or null if this build of the app has none. */
        fun locate(context: Context, cpu: CpuFeatures): CohereTranscriber? = listOfNotNull(
            ("libcohere_cli_i8mm.so" to "armv8.2-a+dotprod+fp16+i8mm").takeIf { cpu.supportsI8mmBuild },
            ("libcohere_cli_dotprod.so" to "armv8.2-a+dotprod+fp16").takeIf { cpu.supportsDotProdBuild },
            "libcohere_cli.so" to "armv8-a"
        ).firstNotNullOfOrNull { (name, variant) ->
            File(context.applicationInfo.nativeLibraryDir, name).takeIf { it.canExecute() }?.let { CohereTranscriber(it, variant) }
        }
    }
}
