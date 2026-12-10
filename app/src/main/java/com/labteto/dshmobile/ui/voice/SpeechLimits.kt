package com.labteto.dshmobile.ui.voice

import com.labteto.dshmobile.core.wire.dto.SpeechCatalog
import java.util.Locale

/**
 * What one take to the harness has to respect, read off `speech/catalog`.
 *
 * The host enforces these itself and says so with `speech/invalid-audio`, but a person only hears
 * that after speaking into the microphone for two minutes, which is the worst moment to learn it.
 * So the app stops the take at the cap and never sends what the host would refuse.
 */
data class SpeechLimits(
    /** Longest take, in seconds of [PcmWav.SAMPLE_RATE] mono PCM16. */
    val maxDurationSeconds: Double,
    /** Most WAV bytes the host decodes, header included. */
    val maxAudioBytes: Long,
    /** Language codes the recognizer the harness has chosen accepts; empty when it states none. */
    val languages: List<String>,
) {
    /**
     * PCM bytes a take may hold: whichever cap is tighter, with the 44-byte header paid for out of
     * the byte budget and the length kept to a whole sample.
     */
    val maxPcmBytes: Int
        get() {
            val bySeconds = PcmWav.bytesForSeconds(maxDurationSeconds)
            val byBytes = if (maxAudioBytes > PcmWav.HEADER_BYTES) maxAudioBytes - PcmWav.HEADER_BYTES else 0L
            val capped = minOf(bySeconds, byBytes).coerceAtMost(Int.MAX_VALUE.toLong() - 1)
            return (capped - capped % 2).toInt()
        }
}

/**
 * The limits for the harness in [catalog], or null when it has no recognizer to transcribe with.
 *
 * A provider that reported `failed` counts as none: the microphone would only run the person into a
 * wall at the end of the take, and the Settings screen already says what is available. A provider
 * that is merely unprepared is kept, because preparing it is the harness's business and may already
 * be under way from the web UI; a take against it fails as "not available right now" instead.
 *
 * A catalog that states no limits falls back to the host's own defaults (120 s, 4 MiB) rather than
 * to no limit at all: sending more than the host accepts is a bug in this app, and a missing field
 * is not a licence for it.
 */
fun speechLimitsOf(catalog: SpeechCatalog?): SpeechLimits? {
    val snapshot = catalog ?: return null
    if (snapshot.providers.isEmpty()) return null
    val chosen = snapshot.providers.firstOrNull { it.id == snapshot.selection.providerId }
        ?: snapshot.providers.first()
    if (chosen.preparation.phase == "failed") return null
    return SpeechLimits(
        maxDurationSeconds = if (snapshot.maxDurationSeconds > 0.0) snapshot.maxDurationSeconds
        else DEFAULT_MAX_DURATION_SECONDS,
        maxAudioBytes = if (snapshot.maxAudioBytes > 0) snapshot.maxAudioBytes else DEFAULT_MAX_AUDIO_BYTES,
        languages = chosen.languages.map { it.lowercase(Locale.ROOT) },
    )
}

/** The language code a provider's roster is written in, from a BCP 47 tag: `ca-ES` is `ca`. */
fun speechLanguageCode(tag: String): String =
    tag.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')

/**
 * Whether the recognizer named in [languages] can be asked for [tag].
 *
 * A roster that was never declared accepts anything — the host's default then decides. `auto` in a
 * roster is not a wildcard: it is the provider's own detection, which is what a take goes to when
 * the language is not in the list, so it does not make other languages available.
 */
fun supportsSpeechLanguage(languages: List<String>, tag: String): Boolean =
    languages.isEmpty() || speechLanguageCode(tag) in languages

/** A take with no language asked for: let the recognizer detect it, rather than impose the app's. */
const val SPEECH_LANGUAGE_AUTO: String = ""

/** How long the app waits for a take it already sent, and what it sends when the host says nothing. */
private const val DEFAULT_MAX_DURATION_SECONDS = 120.0
private const val DEFAULT_MAX_AUDIO_BYTES = 4L * 1024 * 1024
