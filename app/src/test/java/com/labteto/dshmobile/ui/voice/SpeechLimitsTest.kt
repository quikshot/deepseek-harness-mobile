package com.labteto.dshmobile.ui.voice

import com.labteto.dshmobile.core.wire.dto.SpeechCatalog
import com.labteto.dshmobile.core.wire.dto.SpeechPreparationState
import com.labteto.dshmobile.core.wire.dto.SpeechProviderView
import com.labteto.dshmobile.core.wire.dto.SpeechSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The caps read off `speech/catalog`, in the units the recorder works in.
 *
 * The host refuses a take that is too long or too big only after it has been sent, so the app has to
 * know the numbers before the microphone opens; this is where a host's statement becomes a byte
 * budget, and where a host that states nothing still gets its own documented defaults.
 */
class SpeechLimitsTest {
    private fun provider(
        id: String,
        languages: List<String> = emptyList(),
        phase: String = "prepared",
    ) = SpeechProviderView(
        id = id,
        name = id,
        languages = languages,
        preparation = SpeechPreparationState(phase = phase),
    )

    private fun catalog(
        providers: List<SpeechProviderView>,
        chosen: String = "",
        maxAudioBytes: Long = 0,
        maxDurationSeconds: Double = 0.0,
    ) = SpeechCatalog(
        providers = providers,
        selection = SpeechSelection(providerId = chosen),
        maxAudioBytes = maxAudioBytes,
        maxDurationSeconds = maxDurationSeconds,
    )

    // ---- is there a recognizer at all ----

    @Test fun noCatalogMeansNoHarnessSpeech() {
        assertNull(speechLimitsOf(null))
    }

    @Test fun aHarnessWithNoProviderHasNothingToTranscribeWith() {
        assertNull(speechLimitsOf(catalog(emptyList())))
    }

    @Test fun aProviderWhoseModelFailedToPrepareIsNotOffered() {
        assertNull(speechLimitsOf(catalog(listOf(provider("whisper-local", phase = "failed")))))
    }

    @Test fun aProviderStillDownloadingIsKeptBecausePreparingItIsTheHostsBusiness() {
        assertNotNull(speechLimitsOf(catalog(listOf(provider("whisper-local", phase = "downloading")))))
    }

    @Test fun theLimitsBelongToTheProviderTheHostHasChosen() {
        val limits = speechLimitsOf(
            catalog(
                listOf(
                    provider("first", languages = listOf("de")),
                    provider("whisper-local", languages = listOf("CA", "ca-ES")),
                ),
                chosen = "whisper-local",
            ),
        )!!
        assertEquals(listOf("ca", "ca-es"), limits.languages)
    }

    @Test fun aSelectionTheHostDidNotExplainFallsBackToTheFirstProvider() {
        val limits = speechLimitsOf(catalog(listOf(provider("only", languages = listOf("fi"))), chosen = "gone"))!!
        assertEquals(listOf("fi"), limits.languages)
    }

    // ---- the byte budget ----

    @Test fun aHostThatStatesNothingGetsItsOwnDefaults() {
        val limits = speechLimitsOf(catalog(listOf(provider("whisper-local"))))!!
        assertEquals(120.0, limits.maxDurationSeconds, 0.0)
        assertEquals(4L * 1024 * 1024, limits.maxAudioBytes)
        // 120 s of 16 kHz mono PCM16, which is what the host's duration check computes from the file.
        assertEquals(3_840_000, limits.maxPcmBytes)
    }

    @Test fun theShorterOfTheTwoCapsWins() {
        val short = speechLimitsOf(
            catalog(listOf(provider("whisper-local")), maxDurationSeconds = 10.0, maxAudioBytes = 4L * 1024 * 1024),
        )!!
        assertEquals(320_000, short.maxPcmBytes)

        val small = speechLimitsOf(
            catalog(listOf(provider("whisper-local")), maxDurationSeconds = 120.0, maxAudioBytes = 100_000),
        )!!
        // The header is paid for out of the same budget, because the host counts the whole file.
        assertEquals(100_000 - PcmWav.HEADER_BYTES, small.maxPcmBytes)
    }

    @Test fun aBudgetTooSmallForAHeaderIsNoBudgetAtAll() {
        val limits = speechLimitsOf(
            catalog(listOf(provider("whisper-local")), maxDurationSeconds = 120.0, maxAudioBytes = 44),
        )!!
        assertEquals(0, limits.maxPcmBytes)
    }

    @Test fun theBudgetIsAlwaysAWholeSample() {
        val limits = speechLimitsOf(
            catalog(listOf(provider("whisper-local")), maxDurationSeconds = 0.7, maxAudioBytes = 999_999),
        )!!
        assertEquals(0, limits.maxPcmBytes % 2)
        assertEquals(22_400, limits.maxPcmBytes)
    }

    // ---- languages ----

    @Test fun aTagBecomesTheCodeTheProviderRosterIsWrittenIn() {
        assertEquals("ca", speechLanguageCode("ca-ES"))
        assertEquals("pt", speechLanguageCode("PT_br"))
        assertEquals("zh", speechLanguageCode("zh-Hans-CN"))
        assertEquals("en", speechLanguageCode("  en-US  "))
        assertEquals("", speechLanguageCode(""))
    }

    @Test fun anUndeclaredRosterNamesNoLanguageRatherThanAnUnconfirmedOne() {
        // The catalog publishes the same roster the host checks a take against, so an empty one is not
        // an open invitation: it is a recognizer that has told us nothing, and a code it cannot find is
        // the one thing the host refuses outright, after the recording is already made. The take goes
        // ahead naming nothing, which leaves the host's own configured language in charge.
        assertNull(speechLanguageAsk(emptyList(), "cy"))
        assertTrue(speechCanAskFor(emptyList(), "cy"))
    }

    @Test fun aProviderIsAskedForALanguageItListedUnderAnyTag() {
        val roster = listOf("ca", "es", "en")
        assertEquals("ca", speechLanguageAsk(roster, "ca-ES"))
        assertEquals("es", speechLanguageAsk(roster, "ES"))
    }

    @Test fun detectionIsAskedForInTheWordsTheRosterItselfUses() {
        // An empty `language` is not detection: the host reads it as a language it has never heard of
        // and refuses the recording. The roster's own token is the only way to ask.
        assertEquals("auto", speechLanguageAsk(listOf("auto", "ca", "es"), null))
    }

    @Test fun aLanguageTheProviderDoesNotListGoesToItsOwnDetection() {
        val roster = listOf("auto", "ca")
        assertEquals("auto", speechLanguageAsk(roster, "de-DE"))
        assertTrue(speechCanAskFor(roster, "de-DE"))
    }

    @Test fun aRosterWithNeitherTheLanguageNorDetectionIsRefusedBeforeRecording() {
        val roster = listOf("ca", "es")
        assertNull(speechLanguageAsk(roster, "de-DE"))
        assertFalse(speechCanAskFor(roster, "de-DE"))
        // Naming nothing is still open, and the host answers in the language it was configured for.
        assertTrue(speechCanAskFor(roster, null))
    }

    @Test fun namingNothingToAProviderWithNoDetectionNamesNothing() {
        assertNull(speechLanguageAsk(listOf("ca", "es"), null))
        assertNull(speechLanguageAsk(emptyList(), null))
    }

    @Test fun aBlankChoiceNeverBecomesAnEmptyLanguage() {
        assertNull(speechLanguageAsk(listOf("ca"), ""))
        assertNull(speechLanguageAsk(listOf("ca"), "   "))
        assertTrue(speechCanAskFor(listOf("ca"), "   "))
    }

    @Test fun aRosterWrittenInAnyCaseStillMatches() {
        assertEquals("ca", speechLanguageAsk(listOf("CA"), "ca-ES"))
        assertEquals("auto", speechLanguageAsk(listOf("AUTO", "ca"), "de"))
    }
}
