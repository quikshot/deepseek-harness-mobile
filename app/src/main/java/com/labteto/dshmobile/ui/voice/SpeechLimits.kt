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

/** How a roster spells "listen for whatever is spoken", which is a code like any other. */
const val SPEECH_ROSTER_AUTO: String = "auto"

/** The code a person asked for, or null when nothing was asked for; a blank tag never names one. */
private fun wantedCode(tag: String?): String? = tag?.let(::speechLanguageCode)?.takeIf { it.isNotEmpty() }

/**
 * The code to name in a take's `language` field, from the [tag] a person asked for and the [roster]
 * of codes the recognizer the harness has chosen declares.
 *
 * The host checks that field against the same roster the catalog published — `snapshot()` hands out
 * the provider's own `info.languages`, and `transcribe` refuses a take over a code that is not in it
 * — and an empty string is not a code, so naming one that was asked for by mistake, or naming nothing
 * in the hope of detection, costs the person the recording they already made. Hence:
 *  - the wanted code, only when the roster has it;
 *  - otherwise the roster's own `auto`, because a recognizer that looks for any language usually gets
 *    the one that was asked for, while the host's configured default would force another one on it;
 *  - otherwise null: name nothing and let the host answer with the language it is configured for.
 *
 * A roster that is empty confirms nothing, which is not the same as permitting anything: the host
 * would refuse a name it cannot find, so the safe reading is to name nothing.
 *
 * An empty or blank [tag] counts as naming nothing, never as a code: a `language` field holding an
 * empty string is a language the host has never heard of, and refusing it costs the recording.
 */
fun speechLanguageAsk(roster: List<String>, tag: String?): String? {
    val codes = roster.map { it.lowercase(Locale.ROOT) }
    val wanted = wantedCode(tag)
    if (wanted != null && wanted in codes) return wanted
    return if (SPEECH_ROSTER_AUTO in codes) SPEECH_ROSTER_AUTO else null
}

/**
 * Whether a take can be asked for [tag] at all.
 *
 * Only false when the recognizer states a roster that has neither the wanted language nor its own
 * detection: then nothing the app sends would be honoured, so the take should not be recorded. An
 * empty roster states nothing, so it cannot refuse either — the take goes ahead naming no language.
 */
fun speechCanAskFor(roster: List<String>, tag: String?): Boolean {
    val codes = roster.map { it.lowercase(Locale.ROOT) }
    if (codes.isEmpty()) return true
    val wanted = wantedCode(tag) ?: return true
    return wanted in codes || SPEECH_ROSTER_AUTO in codes
}

/** How long the app waits for a take it already sent, and what it sends when the host says nothing. */
private const val DEFAULT_MAX_DURATION_SECONDS = 120.0
private const val DEFAULT_MAX_AUDIO_BYTES = 4L * 1024 * 1024
