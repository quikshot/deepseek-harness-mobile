package com.labteto.dshmobile.ui.voice

import com.labteto.dshmobile.core.wire.RpcError
import com.labteto.dshmobile.core.wire.TransportFailure
import com.labteto.dshmobile.core.wire.TransportFailures
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What each way a harness speech call can fail turns into on screen.
 *
 * Two of these codes come from the speech service itself, everything else is the carrier's verdict
 * riding in the error's details. The mapping matters because the messages a person gets are written
 * per [DictationProblem]: a model that has not been downloaded must not read as "check your wifi",
 * and a lost connection must not read as "this harness has no speech".
 */
class SpeechProblemTest {
    private fun transport(kind: TransportFailure) = RpcError(
        code = "internal",
        message = "the call did not survive the connection",
        details = TransportFailures.details(kind),
    )

    private fun speech(code: String, message: String = "", reason: String? = null) = RpcError(
        code = code,
        message = message,
        details = if (reason == null) buildJsonObject { } else buildJsonObject { put("reason", reason) },
    )

    @Test fun aConnectionThatNeverArrivedIsANetworkProblem() {
        for (kind in listOf(
            TransportFailure.REFUSED,
            TransportFailure.TIMEOUT,
            TransportFailure.DNS,
            TransportFailure.UNREACHABLE,
            TransportFailure.TLS,
            TransportFailure.CERTIFICATE_PIN,
            TransportFailure.UPSTREAM_DOWN,
        )) {
            assertEquals(kind.name, DictationProblem.Network, dictationProblemForSpeech(transport(kind)))
        }
    }

    @Test fun atharnessThatRejectedThisClientIsNotAMissingModel() {
        // Both of these read as "the address is right and this device is not let in", which the
        // pairing hints cover; neither means the speech feature is absent.
        assertEquals(DictationProblem.Network, dictationProblemForSpeech(transport(TransportFailure.UNAUTHENTICATED)))
        assertEquals(DictationProblem.Network, dictationProblemForSpeech(transport(TransportFailure.TRUST_FENCE)))
    }

    @Test fun beingThrottledIsWaitingNotBroken() {
        assertEquals(DictationProblem.Busy, dictationProblemForSpeech(transport(TransportFailure.RATE_LIMITED)))
    }

    @Test fun aRouteThatWentAwayIsTheService() {
        assertEquals(DictationProblem.Service, dictationProblemForSpeech(transport(TransportFailure.NOT_FOUND)))
        // The same verdict for the gateway's own "this harness does not export that", which is what
        // a harness without the speech bundle answers.
        assertEquals(DictationProblem.Service, dictationProblemForSpeech(RpcError("capability-unavailable", "no such method")))
    }

    @Test fun aBodyTooBigOrAHostThatIsNotAHostIsJustAFailure() {
        assertEquals(DictationProblem.Failed, dictationProblemForSpeech(transport(TransportFailure.TOO_LARGE)))
        assertEquals(DictationProblem.Failed, dictationProblemForSpeech(transport(TransportFailure.NOT_A_HARNESS)))
        assertEquals(DictationProblem.Failed, dictationProblemForSpeech(transport(TransportFailure.OTHER)))
    }

    // ---- the speech service's own two codes ----

    @Test fun bytesTheHostRefusedShouldNotHappenAndAreAFailure() {
        assertEquals(
            DictationProblem.Failed,
            dictationProblemForSpeech(
                speech("speech/invalid-audio", "Audio is invalid or exceeds the configured byte limit", "encoding-or-size"),
            ),
        )
    }

    @Test fun alanguageTheModelCannotHearIsALanguageProblem() {
        assertEquals(
            DictationProblem.Language,
            dictationProblemForSpeech(speech("speech/transcription-failed", "the model has no support for that language")),
        )
        assertEquals(DictationProblem.Language, dictationProblemForSpeech(speech("speech/transcription-failed", reason = "bad language")))
    }

    @Test fun theHostsOwnSentenceAboutALanguageIsNotBlamedOnThePerson() {
        // Word for word what the host's speech service throws over a `language` its provider does not
        // declare — including the empty one this app used to send for "detect it". The name of the
        // provider is in the sentence too, and it must still read as a language and not as a service.
        val sentence = "Speech provider whisper-local does not support language: "
        assertEquals(
            DictationProblem.Language,
            dictationProblemForSpeech(speech("speech/transcription-failed", sentence, sentence)),
        )
    }

    @Test fun amissingOrUnfinishedModelIsSomethingToFixInTheHarness() {
        for (message in listOf("the model is not prepared", "model download failed", "no model for that provider")) {
            assertEquals(message, DictationProblem.Service, dictationProblemForSpeech(speech("speech/transcription-failed", message)))
        }
        assertEquals(
            DictationProblem.Service,
            dictationProblemForSpeech(speech("speech/transcription-failed", "No speech provider is prepared")),
        )
    }

    @Test fun aModelWhoseOwnUpstreamFailedIsANetworkProblem() {
        for (message in listOf("connect timeout", "ECONNREFUSED", "network unreachable while loading")) {
            assertEquals(message, DictationProblem.Network, dictationProblemForSpeech(speech("speech/transcription-failed", message)))
        }
        // How Node spells a request that never got an answer, which is what a Whisper endpoint that
        // is asleep or gone reads as.
        for (message in listOf("fetch failed", "socket hang up", "ETIMEDOUT talking to the endpoint")) {
            assertEquals(message, DictationProblem.Network, dictationProblemForSpeech(speech("speech/transcription-failed", message)))
        }
    }

    @Test fun aFailureTheHostSaidNothingAboutIsStillReported() {
        assertEquals(DictationProblem.Failed, dictationProblemForSpeech(speech("speech/transcription-failed", "segmentation fault")))
        assertEquals(DictationProblem.Failed, dictationProblemForSpeech(RpcError("internal", "something else entirely")))
    }
}
