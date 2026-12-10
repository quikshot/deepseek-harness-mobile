package com.labteto.dshmobile.core.wire.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Speech-domain DTOs, ported from `packages/experimental/api-speech-to-text/src/types.ts` and
 * `packages/experimental/speech-to-text/src/types.ts` (harness 0.2.2).
 *
 * The speech Remote is an optional bundle. A harness without it answers `speech/catalog` with
 * `gateway/definition-unavailable`, which [com.labteto.dshmobile.core.wire.classifyCapability]
 * folds into `capability-unavailable`; that is how the app learns whether the phone should record
 * for the harness or transcribe on itself.
 *
 * The shapes are read-only here on purpose. Preparation (a model download that can run for many
 * minutes on the host) belongs to the web UI, which is where a person chooses a download origin;
 * the phone only reads readiness to decide whether a take would work, and asks for one transcript.
 */

/** Provider planning estimates, from `SpeechSetupEstimate`. Not measured progress. */
@Serializable
data class SpeechSetupEstimate(
    @SerialName("recommendedDiskBytes") val recommendedDiskBytes: Long = 0,
    @SerialName("expectedMemoryBytes") val expectedMemoryBytes: Long = 0,
    @SerialName("minimumMinutes") val minimumMinutes: Double = 0.0,
    @SerialName("maximumMinutes") val maximumMinutes: Double = 0.0,
)

/** One resource-preparation operation, from `SpeechPreparationStep`. */
@Serializable
data class SpeechPreparationStep(
    /** 'check' | 'model' | 'vad' | 'verify' | 'load'. */
    @SerialName("kind") val kind: String = "",
    /** 'pending' | 'running' | 'complete' | 'failed' | 'cancelled'. */
    @SerialName("status") val status: String = "pending",
    @SerialName("startedAt") val startedAt: Long? = null,
)

/**
 * Host-owned readiness of one recognizer, from `SpeechPreparationState`.
 *
 * A tagged union on the host, so [phase] decides which of the other fields mean anything:
 * `downloading` carries [resource]/[completedBytes]/[totalBytes], `checking`/`loading`/`waking`/
 * `cancelling` carry [startedAt], and `failed` carries [message]. The plain states — `unprepared`,
 * `ready`, `standby`, `cancelled` — carry nothing.
 */
@Serializable
data class SpeechPreparationState(
    @SerialName("phase") val phase: String = "unprepared",
    @SerialName("resource") val resource: String? = null,
    @SerialName("completedBytes") val completedBytes: Long = 0,
    @SerialName("totalBytes") val totalBytes: Long? = null,
    @SerialName("startedAt") val startedAt: Long? = null,
    @SerialName("message") val message: String? = null,
    @SerialName("step") val step: String? = null,
    @SerialName("steps") val steps: List<SpeechPreparationStep> = emptyList(),
)

/** One recognizer the harness can transcribe with, from `SpeechProviderView`. */
@Serializable
data class SpeechProviderView(
    @SerialName("id") val id: String = "",
    @SerialName("name") val name: String = "",
    /** 'host-local' (runs where the harness runs) or 'cloud'. */
    @SerialName("location") val location: String = "host-local",
    /** Accepted language hints; 'auto' means the provider detects the language itself. */
    @SerialName("languages") val languages: List<String> = emptyList(),
    @SerialName("preparation") val preparation: SpeechPreparationState = SpeechPreparationState(),
    @SerialName("setupEstimate") val setupEstimate: SpeechSetupEstimate? = null,
    @SerialName("downloadSources") val downloadSources: List<String> = emptyList(),
)

/** The harness's persisted choice, from `SpeechSelection`. An empty [language] means "detect it". */
@Serializable
data class SpeechSelection(
    @SerialName("providerId") val providerId: String = "",
    @SerialName("language") val language: String = "",
)

/**
 * `speech/catalog`'s value: `SpeechSnapshot` plus the controller's own limits, which the host
 * spreads into the same object (`{...snapshot, ...config}`).
 */
@Serializable
data class SpeechCatalog(
    @SerialName("providers") val providers: List<SpeechProviderView> = emptyList(),
    @SerialName("selection") val selection: SpeechSelection = SpeechSelection(),
    /** Most decoded WAV bytes one request may carry. */
    @SerialName("maxAudioBytes") val maxAudioBytes: Long = 0,
    /** Longest recording the host accepts, in seconds of 16 kHz mono PCM16. */
    @SerialName("maxDurationSeconds") val maxDurationSeconds: Double = 0.0,
)

/** `speech/transcribe`'s request, from `TranscriptionRequest`. */
@Serializable
data class SpeechTranscriptionRequest(
    /** The whole recording, base64 of a canonical WAV the host re-checks byte for byte. */
    @SerialName("audioBase64") val audioBase64: String,
    /** Omit to let the harness use its selected recognizer. */
    @SerialName("providerId") val providerId: String? = null,
    /** Omit to let the harness use its own default; '' asks for automatic detection. */
    @SerialName("language") val language: String? = null,
)

/**
 * `speech/transcribe`'s value, from `Transcript`.
 *
 * An empty [text] is not an error: it means the recording held no speech, which the composer reports
 * as "nothing recognized" rather than inserting an empty draft.
 */
@Serializable
data class SpeechTranscript(
    @SerialName("text") val text: String = "",
    @SerialName("audioSeconds") val audioSeconds: Double = 0.0,
    @SerialName("inferenceSeconds") val inferenceSeconds: Double = 0.0,
)
