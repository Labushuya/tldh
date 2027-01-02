package dev.bitsbots.tldh.job

import dev.bitsbots.tldh.analysis.Correction
import dev.bitsbots.tldh.analysis.TextPlace
import dev.bitsbots.tldh.analysis.WordRange
import dev.bitsbots.tldh.transcription.SpeechGap
import dev.bitsbots.tldh.transcription.TimeSpan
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
        corrections = listOf(
            Correction(quick = WordRange(0, 1), accurate = null, text = "Bohraufsatz", span = TimeSpan(1_000, 2_100)),
            Correction(quick = null, accurate = WordRange(2, 2), text = "", span = null, confirmed = true),
            Correction(quick = WordRange(1, 2), accurate = null, text = "", span = TimeSpan(2_100, 2_400), declined = true)
        ),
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

    /** Without the second text, a place in it means nothing. */
    private fun unchecked() = sample().run { copy(check = null, corrections = corrections.map { it.copy(accurate = null) }) }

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

    private fun changed(change: org.json.JSONObject.() -> Unit) = JobCodec.decode(org.json.JSONObject(JobCodec.encode(sample())).apply(change).toString())

    /** Until now the field was only reserved: an empty object in every file, or missing. */
    @Test
    fun stateFromBeforeThereWereCorrectionsStaysReadable() {
        assertEquals(sample().copy(corrections = emptyList()), changed { put("corrections", org.json.JSONObject()) })
        assertEquals(sample().copy(corrections = emptyList()), changed { remove("corrections") })
    }

    @Test
    fun anUnreadableCorrectionCostsNeitherTheTextNorTheOthers() {
        assertEquals(sample().copy(corrections = emptyList()), changed { put("corrections", "later") })
        val all = sample().corrections
        listOf<org.json.JSONObject.() -> Unit>(
            { remove("text") },
            { put("quick", org.json.JSONArray(listOf(3))) },
            { put("quick", org.json.JSONArray(listOf(5, 2))) },
            { put("quick", org.json.JSONArray(listOf(-1, 2))) },
            { put("time", org.json.JSONArray(listOf(9, 1))) }
        ).forEach { damage ->
            assertEquals(sample().copy(corrections = all.drop(1)), changed { getJSONArray("corrections").getJSONObject(0).damage() })
        }
        assertEquals(sample().copy(corrections = all.take(2)), changed { getJSONArray("corrections").put(2, 7) })
    }

    /** Then the user is asked where it belongs, instead of it landing at some other words. */
    @Test
    fun aCorrectionWhoseWordsAreGoneLosesItsPlaceButNotItsText() {
        val (first, second, third) = sample().corrections
        assertEquals(
            unchecked().copy(corrections = listOf(first, second.copy(accurate = null), third)),
            changed { getJSONObject("check").put("status", "later") }
        )
        assertEquals(first.copy(quick = null), changed { getJSONArray("corrections").getJSONObject(0).put("quick", org.json.JSONArray(listOf(7, 8))) }!!.corrections.first())
    }

    @Test
    fun whatIsBeingTypedSurvivesARoundTrip() {
        val drafts = Drafts(quick = Draft(TextPlace(WordRange(3, 5), TimeSpan(900, 1_400)), typed = "fünf\n Uhr"), accurate = Draft(TextPlace(WordRange(2, 2), null)))
        assertEquals(drafts, DraftCodec.decode(DraftCodec.encode(drafts)!!))
        assertEquals(Drafts(), DraftCodec.decode("{ not json"))
        assertNull("Nothing to keep", DraftCodec.encode(Drafts()))
        val half = org.json.JSONObject(DraftCodec.encode(drafts)!!).apply { getJSONObject("QUICK").remove("words") }.toString()
        assertEquals(Drafts(accurate = drafts.accurate), DraftCodec.decode(half))
    }

    @Test
    fun everyStateOfTheCheckSurvivesARoundTrip() {
        (listOf(CheckRecord(CheckStatus.OPEN, attempts = 1)) + CheckStop.entries.map { CheckRecord(CheckStatus.STOPPED, 2, it) } + null).forEach { check ->
            val record = sample().copy(check = check, corrections = emptyList())
            assertEquals(record, JobCodec.decode(JobCodec.encode(record)))
        }
    }

    @Test
    fun stateFromBeforeTheSecondPassStaysReadable() {
        val old = org.json.JSONObject(JobCodec.encode(sample())).apply { remove("check") }.toString()
        assertEquals(unchecked(), JobCodec.decode(old))
    }

    @Test
    fun anUnreadableCheckDoesNotCostTheResult() {
        fun with(change: org.json.JSONObject.() -> Unit) = org.json.JSONObject(JobCodec.encode(sample())).apply { getJSONObject("check").change() }.toString()
        listOf(with { put("status", "later") }, with { remove("result") }, with { put("attempts", -1) }, with { getJSONObject("result").put("words", "none") })
            .forEach { assertEquals(unchecked(), JobCodec.decode(it)) }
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
