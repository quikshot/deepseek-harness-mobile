package com.labteto.dshmobile.ui.voice

import android.os.Handler
import android.os.Looper
import com.labteto.dshmobile.core.wire.DshApiClient
import com.labteto.dshmobile.core.wire.RpcError
import com.labteto.dshmobile.core.wire.RpcResult
import com.labteto.dshmobile.core.wire.TransportFailure
import com.labteto.dshmobile.core.wire.TransportFailures
import com.labteto.dshmobile.core.wire.dto.SpeechTranscriptionRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * One take's audio to the harness, and its text back.
 *
 * The seam is what makes the engine's rules testable without a connection: the real one is
 * [HarnessSpeechTranscriber]. Errors stay in [RpcResult.Err] rather than becoming exceptions,
 * because the mapping from a harness error to something a person can act on is the engine's job.
 */
internal interface SpeechTranscriber {
    /**
     * @param audioBase64 the whole recording, base64 of a canonical WAV as [PcmWav] writes it.
     * @param language the code to transcribe in, as the recognizer's roster spells it, or null to name
     *   no language at all and leave the host's configured one in charge. An empty string is not a
     *   language and the host refuses a take that names one, so it is never sent.
     * @return the text — blank means the recording held no speech — or the harness's own error.
     */
    suspend fun transcribe(audioBase64: String, language: String?): RpcResult<String>
}

/** `speech/transcribe` against one connected harness. */
internal class HarnessSpeechTranscriber(private val api: DshApiClient) : SpeechTranscriber {
    override suspend fun transcribe(audioBase64: String, language: String?): RpcResult<String> =
        when (val result = api.speechTranscribe(
            SpeechTranscriptionRequest(audioBase64 = audioBase64, language = language),
        )) {
            is RpcResult.Ok -> RpcResult.Ok(result.value.text)
            is RpcResult.Err -> result
        }
}

/**
 * Delivers something to the thread a screen lives on.
 *
 * A seam rather than a direct [Handler]: the engine's rules — what it caps, what it sends, which late
 * answer it drops — are worth testing off a device, and a `Handler` cannot be built there.
 */
internal interface MainPoster {
    fun post(action: () -> Unit)

    companion object {
        /** Android's main thread, which is where every [SpeechListener] is called from. */
        fun mainThread(): MainPoster = HandlerPoster(Handler(Looper.getMainLooper()))
    }
}

private class HandlerPoster(private val handler: Handler) : MainPoster {
    override fun post(action: () -> Unit) { handler.post(action) }
}

/**
 * Dictation that records on the phone and transcribes on the harness — the same speech Remote the
 * web UI uses, and therefore the same recognizer, the same model and the same person's configuration.
 *
 * It exists because the platform recogniser is not always there and not always good: a phone without
 * Google's services has no speech service at all, and the ones that do are the phone maker's online
 * service. A harness running Whisper, on the other hand, is on hardware someone chose, transcribes
 * Catalan properly, and is where the dictionary corrections already live.
 *
 * **Nothing streams.** `speech/transcribe` is one unary call over the whole recording, so this engine
 * has no partials to show: the screen shows the level, and the words arrive once, at the end. The
 * study in `ESTUDI-veu-streaming.md` works out what a streaming shape would take; the shapes the
 * harness offers today do not include one.
 *
 * What it does keep is the contract. The host re-checks the bytes it is handed — canonical base64, a
 * 44-byte WAV header saying 16 kHz mono PCM16, a length that matches, a duration inside its own cap —
 * so [PcmWav] writes exactly that and the take is cut at [SpeechLimits.maxPcmBytes] rather than sent
 * over the line to be refused. The one thing a person should not be able to do here is speak for two
 * minutes and then be told the harness wanted fewer bytes.
 *
 * And because the words come back only at the end, a take ends itself [SILENCE_MILLIS] after the voice
 * stops: the host has no idea where the speech stopped in a whole recording, so the pause is watched
 * here, in the same level band the listening indicator is drawn from. What crosses the link and what
 * the model runs over are then only as long as what was said.
 *
 * Threading: samples arrive on [MicrophonePcmCapture]'s reader thread, the transcript arrives on a
 * coroutine, and everything reaches [SpeechListener] on the main thread, like every other engine.
 */
class HarnessSpeechEngine internal constructor(
    private val capture: PcmCapture,
    private val transcriber: SpeechTranscriber,
    /** Read at the start of every take, so a catalog that arrived or went away is honoured. */
    private val limitsSource: () -> SpeechLimits?,
    private val poster: MainPoster = MainPoster.mainThread(),
) : SpeechEngine {

    private val job = SupervisorJob()
    private val engineScope = CoroutineScope(Dispatchers.Default + job)

    private var listener: SpeechListener? = null

    /** Bumped whenever a take ends, so a late transcript from the harness finds itself out of date. */
    private var session = 0

    /** The code sent for the running take; null names no language and leaves it to the host. */
    private var language: String? = null

    /** Cleared when the take ends; the reader thread tests it before delivering each frame. */
    @Volatile private var capturing = false

    /** The take's samples so far, PCM16 only; the header is written at the end, once. */
    private val pcm = ByteArrayOutputStream()

    /** Where this take stops, decided from the catalog when it starts and not re-read after. */
    private var maxPcmBytes = 0

    /**
     * Which take has already been handed to the harness, so a second stop of the same take sends
     * nothing. A take that ended on its own — the host's cap, or the pause described above — leaves the
     * person tapping a microphone that is already down, and the empty take that second tap would report
     * would bury the transcript that is on its way.
     */
    private var submittedFor = -1

    private var disposed = false

    /**
     * Whether the harness has a recognizer at all. Read live, unlike the platform engine's constant,
     * because the catalog arrives with the connection and an optional bundle can go away.
     */
    override val available: Boolean get() = limitsSource() != null

    /**
     * How long a finished take may wait for its text.
     *
     * A recognizer on the host's hardware can take longer over a long recording than a phone's own
     * service ever does, so this is the ceiling the host itself puts on one provider request — the
     * `timeoutMs` of a Whisper-style endpoint, 60 s by default — and [SpeechLimits]'s cap on the
     * recording is what keeps the wait short in practice. The carrier is told to give
     * `speech/transcribe` room for it (see `UNBOUNDED_READ_PATHS`); waiting past the host's own
     * deadline would only replace its explanation with this app's.
     */
    override val finishDeadlineMs: Long get() = 60_000L

    override fun start(language: String?, listener: SpeechListener) {
        endTake()
        if (disposed) return
        val limits = limitsSource()
        if (limits == null) {
            listener.onProblem(DictationProblem.Service)
            return
        }
        // The host holds the take's `language` to the same roster the catalog states and refuses the
        // bytes if the code is not in it, so the code is chosen here and not hoped for later. A
        // language the recognizer does not list goes to its own detection when it offers that; only a
        // roster with neither the language nor detection is a dead end, and that reads as a language
        // error so the controller can retry the take naming nothing — which the host answers in its
        // own configured language rather than not at all.
        if (!speechCanAskFor(limits.languages, language)) {
            listener.onProblem(DictationProblem.Language)
            return
        }
        this.language = speechLanguageAsk(limits.languages, language)
        // A host configured with no room for a take is not a person's mistake to discover halfway
        // through speaking, so it is reported as the unusable recognizer it is.
        if (limits.maxPcmBytes < MIN_TAKE_BYTES) {
            listener.onProblem(DictationProblem.Service)
            return
        }
        maxPcmBytes = limits.maxPcmBytes
        synchronized(pcm) { pcm.reset() }
        this.listener = listener
        val id = session
        capturing = true
        if (!capture.start(Frames(id))) {
            capturing = false
            this.listener = null
            listener.onProblem(DictationProblem.Audio)
            return
        }
        listener.onReady()
    }

    override fun stopListening() {
        val id = session
        capturing = false
        stopAndSubmit(id)
    }

    override fun cancel() = endTake()

    override fun release() {
        disposed = true
        endTake()
        // The screen disposes the engine when the mode or the host changes, and this is the only
        // place the microphone itself is handed back.
        capture.release()
        job.cancel()
    }

    /** Ends whatever is running: no more frames, nothing sent, nothing more reported. */
    private fun endTake() {
        session++
        capturing = false
        capture.stop()
        synchronized(pcm) { pcm.reset() }
    }

    /** Samples for one take. A frame from a take that has ended is dropped. */
    private inner class Frames(private val id: Int) : PcmSink {

        /** Milliseconds of quiet since the voice stopped; ignored until there was a voice. */
        private var quietFor = 0L

        /** Whether this take has heard anything worth transcribing yet. */
        private var heardSpeech = false

        /** Loudest and quietest levels this take has itself produced, the yardsticks of its own voice. */
        private var peakLevel = Float.NEGATIVE_INFINITY
        private var floorLevel = Float.POSITIVE_INFINITY

        override fun onFrame(buffer: ByteArray, size: Int) {
            if (!capturing || id != session) return
            var filled = false
            synchronized(pcm) {
                val room = maxPcmBytes - pcm.size()
                if (room <= 0) filled = true
                else if (size >= room) {
                    pcm.write(buffer, 0, room - room % 2)
                    filled = true
                } else pcm.write(buffer, 0, size)
            }
            var ended = false
            if (capturing) {
                val level = levelOf(buffer, size)
                if (level.isFinite()) {
                    if (level > peakLevel) peakLevel = level
                    if (level < floorLevel) floorLevel = level
                }
                // A voice is either loud on the band the indicator uses, or a level this take has
                // itself lifted over the room tone it recorded: the second reading is what a
                // microphone carrying a quiet speaker never reaches on the band alone.
                val lifted = floorLevel.isFinite() && level > floorLevel + SPEECH_RISE
                val voice = heardSpeech ||
                    (peakLevel.isFinite() && floorLevel.isFinite() &&
                        peakLevel > floorLevel + SPEECH_RISE)
                if (level > SILENCE_LEVEL || lifted) {
                    heardSpeech = true
                    quietFor = 0L
                } else if (voice && level < SILENCE_LEVEL &&
                    (!floorLevel.isFinite() || level < floorLevel + SPEECH_HANG)
                ) {
                    // Silence is measured in the bytes of the frame, not in frames: the reader's frames
                    // are whole only until the microphone runs out of buffered samples.
                    quietFor += size * 1000L / PcmWav.BYTES_PER_SECOND
                    if (quietFor >= SILENCE_MILLIS) ended = true
                } else {
                    // Neither a voice nor the end of one: what had been counted as quiet is not a pause.
                    quietFor = 0L
                }
                post(id) { it.onLevel(level) }
            }
            if (filled || ended) {
                // Either the host's cap or a stop of one's own accord: the take is over, and this is
                // exactly where a tap on the microphone would lead.
                capturing = false
                post(id) {
                    if (id != session) return@post
                    it.onEndOfSpeech()
                    stopAndSubmit(id)
                }
            }
        }

        override fun onInterrupted() {
            if (!capturing || id != session) return
            capturing = false
            post(id) { if (id == session) it.onProblem(DictationProblem.Audio) }
        }
    }

    /**
     * Gives the microphone back, encodes what was captured and asks the harness for it.
     *
     * Away from the main thread, because giving the microphone back joins the reader and waits for
     * the samples still in the device's buffer — the one part of a stop that is not instantaneous.
     * Everything reported afterwards goes back through [post], so the listener still only ever hears
     * the main thread.
     */
    private fun stopAndSubmit(id: Int) {
        engineScope.launch {
            capture.stop()
            if (disposed || id != session) return@launch
            val samples = synchronized(pcm) {
                if (submittedFor == id) return@launch
                submittedFor = id
                val bytes = pcm.toByteArray()
                pcm.reset()
                bytes
            }
            if (samples.size < MIN_TAKE_BYTES) {
                // Less than a fifth of a second is not a phrase, and the host refuses a WAV with no
                // data chunk anyway. It reads as the phone engine's "nothing recognized".
                post(id) { it.onResults(emptyList()) }
                return@launch
            }
            val audio = runCatching {
                Base64.getEncoder().encodeToString(PcmWav.encode(samples))
            }.getOrNull()
            if (audio == null) {
                post(id) { it.onProblem(DictationProblem.Failed) }
                return@launch
            }
            val ask = language
            val outcome = runCatching { transcriber.transcribe(audio, ask) }
            post(id) { target ->
                outcome.fold(
                    onSuccess = { result ->
                        when (result) {
                            // Blank text is the harness saying it heard no speech, which is not the
                            // same failure as a broken connection and gets a different message.
                            is RpcResult.Ok -> target.onResults(
                                if (result.value.isBlank()) emptyList() else listOf(result.value),
                            )
                            is RpcResult.Err -> target.onProblem(dictationProblemForSpeech(result.error))
                        }
                    },
                    onFailure = { error ->
                        target.onProblem(
                            if (error is CancellationException) DictationProblem.Interrupted
                            else DictationProblem.Failed,
                        )
                    },
                )
            }
        }
    }

    /** Reports to the current take's listener, on the main thread, if the take is still the current one. */
    private fun post(id: Int, action: (SpeechListener) -> Unit) {
        poster.post {
            if (disposed || id != session) return@post
            listener?.let(action)
        }
    }
}

/**
 * What a harness speech failure means to a person.
 *
 * The host reports two things of its own — `speech/invalid-audio` for bytes it would not accept and
 * `speech/transcription-failed` for everything after that, with the provider's reason in the message
 * — and everything else arrives as a carrier failure classified by [TransportFailures]. Matching the
 * reason text is as precise as the host allows; it publishes no error taxonomy beyond those two codes.
 */
internal fun dictationProblemForSpeech(error: RpcError): DictationProblem {
    TransportFailures.of(error)?.let { transport ->
        return when (transport) {
            TransportFailure.REFUSED, TransportFailure.TIMEOUT, TransportFailure.DNS,
            TransportFailure.UNREACHABLE, TransportFailure.TLS, TransportFailure.CERTIFICATE_PIN,
            TransportFailure.UPSTREAM_DOWN, TransportFailure.UNAUTHENTICATED,
            TransportFailure.TRUST_FENCE,
            -> DictationProblem.Network

            TransportFailure.RATE_LIMITED -> DictationProblem.Busy
            // The route was there when the catalog was read and is not now: the bundle went away.
            TransportFailure.NOT_FOUND -> DictationProblem.Service
            TransportFailure.TOO_LARGE, TransportFailure.NOT_A_HARNESS, TransportFailure.OTHER ->
                DictationProblem.Failed
        }
    }
    return when (error.code) {
        "capability-unavailable" -> DictationProblem.Service
        "speech/invalid-audio" -> DictationProblem.Failed
        "speech/transcription-failed" -> {
            // The host wraps whatever the provider threw, so its words are the only taxonomy there
            // is. Order matters: the refusal a language produces names the provider too, and a
            // provider that is not up yet is not a person's choice of language.
            val reason = speechReason(error)
            when {
                "language" in reason -> DictationProblem.Language
                "prepared" in reason || "model" in reason || "download" in reason ||
                    "provider" in reason -> DictationProblem.Service

                "timeout" in reason || "etimedout" in reason || "network" in reason ||
                    "refused" in reason || "econn" in reason || "fetch failed" in reason ||
                    "hang up" in reason || "dns" in reason -> DictationProblem.Network

                else -> DictationProblem.Failed
            }
        }

        else -> DictationProblem.Failed
    }
}

/** The host's own words about a failed transcription, from the message and the `reason` detail. */
private fun speechReason(error: RpcError): String {
    val detail = (error.details as? JsonObject)?.get("reason")?.jsonPrimitive?.content.orEmpty()
    return "${error.message} $detail".lowercase()
}

/**
 * The take's input level, in the decibel band the listening indicator expects.
 *
 * `SpeechRecognizer` reports -2 for silence up to 10 for loud speech, which is what
 * [normalizeRms] is calibrated to; a raw dBFS reading from `AudioRecord` sits far below that band and
 * would leave the indicator flat. The offset is chosen so that a voice at a normal distance lands
 * partway up the scale and silence falls below it, which is all the indicator asks of a level.
 */
private fun levelOf(buffer: ByteArray, size: Int): Float {
    var sum = 0.0
    var samples = 0
    var at = 0
    while (at + 1 < size) {
        val sample = ((buffer[at].toInt() and 0xFF) or (buffer[at + 1].toInt() shl 8)).toShort()
        sum += sample.toDouble() * sample.toDouble()
        samples++
        at += 2
    }
    if (samples == 0) return Float.NEGATIVE_INFINITY
    val rms = sqrt(sum / samples) / 32_768.0
    if (rms <= 0.0) return Float.NEGATIVE_INFINITY
    return (20.0 * log10(rms) + LEVEL_OFFSET).toFloat()
}

/** Moves a dBFS reading into the band [normalizeRms] reads, where a speaking voice is around 6. */
private const val LEVEL_OFFSET = 26.0f

/**
 * A level above this is a voice on its own, in the band the listening indicator uses.
 *
 * The band's own floor is -2 and a voice at a normal distance lands several points above it, so the
 * line sits a little under the floor on purpose. It is read with two others, [SPEECH_RISE] and
 * [SPEECH_HANG], because a microphone carrying less than this band asks for hears a whole sentence
 * underneath it.
 */
private const val SILENCE_LEVEL = -4.0f

/**
 * How far above the quietest frame of a take a level has to be to count as a voice there — and, taken
 * between the quietest and the loudest frame, how far that take has to swing to have held one at all.
 *
 * A person holding the phone at arm's length, or a device whose own gain is low, never crosses
 * [SILENCE_LEVEL] with a sentence, and then nothing ends the take: it runs to the host's cap and the
 * person has to tap the microphone, which is what this reading exists to avoid. It is measured inside
 * one take against the room tone that take itself recorded, so a room tone that never changes — which
 * [SILENCE_LEVEL] already calls silence — is not read as a voice by this one either.
 */
private const val SPEECH_RISE = 10.0f

/**
 * How far above that same room tone a level still counts as a voice going on, and so where a pause
 * begins.
 *
 * It sits under [SPEECH_RISE] on purpose, which is the ordinary hysteresis: the level has to climb
 * further to be heard than to be still going. Reading the pause from the peak instead — from a drop of
 * a few decibels below the loudest frame — cuts a sentence apart, because the loudest frame of a
 * sentence is one syllable and the words after it are quieter than it. What is paid for the pair is
 * that a room whose noise sinks by itself for long enough ends a take nobody has spoken into, and the
 * platform's recogniser pays the same with any sound it hears.
 */
private const val SPEECH_HANG = 5.0f

/**
 * How long the microphone keeps listening after the voice stops.
 *
 * The platform recogniser is asked for 2.0-2.5 s of the same thing (see `AndroidSpeechEngine`), so a
 * take to the harness ends on the pause a person already knows. It matters more here than there:
 * everything after the pause is bytes that cross the link and bytes the model has to run over, and
 * the answer only comes at the end either way.
 */
private const val SILENCE_MILLIS = 2_500L

/** Shorter than this and there is no phrase in it: 0.2 s of [PcmWav.SAMPLE_RATE] mono PCM16. */
private const val MIN_TAKE_BYTES = 6_400
