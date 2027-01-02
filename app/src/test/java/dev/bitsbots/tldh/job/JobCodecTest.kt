package dev.bitsbots.tldh.job

import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TranscriptWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JobCodecTest {
    private fun sample() = JobRecord(
        id = "6f1c2d3e-0000-4000-8000-000000000001",
        status = JobStatus.DONE,
        createdAtMs = 1_700_000_000_000L,
        attempts = 1,
        origin = "SHARE",
        title = "Sprachnachricht",
        subtitle = "Ogg Opus · 0:42 · transkribiert",
        meta = JobMeta(
            displayName = "PTT-20270101.opus",
            sizeBytes = 12_345L,
            mimeType = "audio/ogg",
            extension = "opus",
            durationMs = 42_000L,
            formatName = "OGG_OPUS",
            warnings = listOf("Länger als 3 Minuten")
        ),
        sampleRate = 16_000,
        pcmBytes = 1_344_000L,
        transcript = "Bohreraufsatz nicht vergessen",
        words = listOf(
            TranscriptWord("Bohreraufsatz", 1_000L, 2_100L, 0.35f),
            TranscriptWord("nicht", null, null, 0.99f)
        ),
        gaps = listOf(SpeechGap(4_000L, 9_500L), SpeechGap(30_000L, 42_000L)),
        possibleGaps = listOf(SpeechGap(12_000L, 13_100L)),
        performance = listOf("Display an: 12 s"),
        modelId = "tinyasr-fr-de",
        modelName = "Base (schnell)",
        elapsedMs = 9_000L,
        resultOpens = 2,
        corrections = mapOf(0 to "Bohreraufsatz"),
        check = CheckRecord(
            status = CheckStatus.DONE,
            attempts = 2,
            result = CheckResult(
                transcript = "Den Bohreraufsatz nicht vergessen",
                words = listOf(TranscriptWord("Den", 700L, 900L, 0.8f), TranscriptWord("Bohreraufsatz", 1_000L, 2_100L, 0.95f)),
                gaps = listOf(SpeechGap(4_000L, 9_500L)),
                possibleGaps = listOf(SpeechGap(12_000L, 13_100L)),
                performance = listOf("Display aus: 40 s"),
                modelId = "cohere-transcribe-2-nano",
                modelName = "Cohere (Genau)",
                elapsedMs = 41_000L
            )
        )
    )

    @Test
    fun roundTripKeepsEveryField() {
        val record = sample()
        assertEquals(record, JobCodec.decode(JobCodec.encode(record)))
    }

    @Test
    fun nullableFieldsSurviveRoundTrip() {
        val record = JobRecord(id = "abc", status = JobStatus.PREPARING, createdAtMs = 5L, origin = "FILE", title = "t", subtitle = "s")
        assertEquals(record, JobCodec.decode(JobCodec.encode(record)))
    }

    @Test
    fun stateFromBeforeTheModelWasStoredStaysReadable() {
        val old = org.json.JSONObject(JobCodec.encode(sample())).apply { remove("modelId") }.toString()
        assertEquals(sample().copy(modelId = null), JobCodec.decode(old))
    }

    @Test
    fun stateFromBeforeGapsWereStoredStaysReadable() {
        val old = org.json.JSONObject(JobCodec.encode(sample())).apply { remove("gaps") }.toString()
        assertEquals(sample().copy(gaps = emptyList()), JobCodec.decode(old))
        val older = org.json.JSONObject(JobCodec.encode(sample())).apply { remove("possibleGaps") }.toString()
        assertEquals(sample().copy(possibleGaps = emptyList()), JobCodec.decode(older))
    }

    @Test
    fun everyStateOfTheCheckSurvivesARoundTrip() {
        (listOf(CheckRecord(CheckStatus.OPEN, attempts = 1)) + CheckStop.entries.map { CheckRecord(CheckStatus.STOPPED, 2, it) } + null).forEach { check ->
            val record = sample().copy(check = check)
            assertEquals(record, JobCodec.decode(JobCodec.encode(record)))
        }
    }

    @Test
    fun stateFromBeforeTheSecondPassStaysReadable() {
        val old = org.json.JSONObject(JobCodec.encode(sample())).apply { remove("check") }.toString()
        assertEquals(sample().copy(check = null), JobCodec.decode(old))
    }

    @Test
    fun anUnreadableCheckDoesNotCostTheResult() {
        fun with(change: org.json.JSONObject.() -> Unit) = org.json.JSONObject(JobCodec.encode(sample())).apply { getJSONObject("check").change() }.toString()
        listOf(with { put("status", "later") }, with { remove("result") }, with { put("attempts", -1) }, with { getJSONObject("result").put("words", "none") })
            .forEach { assertEquals(sample().copy(check = null), JobCodec.decode(it)) }
    }

    @Test
    fun unreadableGapsAreDiscardedInsteadOfHidden() {
        assertNull(JobCodec.decode(org.json.JSONObject(JobCodec.encode(sample())).put("gaps", "none").toString()))
    }

    @Test
    fun unknownFormatVersionIsDiscarded() {
        val text = JobCodec.encode(sample()).replace("\"formatVersion\":1", "\"formatVersion\":2")
        assertNull(JobCodec.decode(text))
    }

    @Test
    fun unknownStatusIsDiscarded() {
        val text = JobCodec.encode(sample()).replace("\"status\":\"done\"", "\"status\":\"failed\"")
        assertNull(JobCodec.decode(text))
    }

    @Test
    fun malformedJsonIsDiscardedWithoutThrowing() {
        assertNull(JobCodec.decode("{ not json"))
        assertNull(JobCodec.decode(""))
        assertNull(JobCodec.decode("[]"))
    }

    @Test
    fun missingRequiredFieldIsDiscarded() {
        val json = org.json.JSONObject(JobCodec.encode(sample())).apply { remove("createdAtMs") }.toString()
        assertNull(JobCodec.decode(json))
    }

    @Test
    fun impossibleValuesAreDiscarded() {
        val negativeAttempts = JobCodec.encode(sample()).replace("\"attempts\":1", "\"attempts\":-1")
        assertNull(JobCodec.decode(negativeAttempts))
        val negativeOpens = JobCodec.encode(sample()).replace("\"resultOpens\":2", "\"resultOpens\":-1")
        assertNull(JobCodec.decode(negativeOpens))
        val zeroRate = JobCodec.encode(sample()).replace("\"sampleRate\":16000", "\"sampleRate\":0")
        assertNull(JobCodec.decode(zeroRate))
    }
}
