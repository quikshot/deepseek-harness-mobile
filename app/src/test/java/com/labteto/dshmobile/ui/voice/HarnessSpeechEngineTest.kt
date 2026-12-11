package com.labteto.dshmobile.ui.voice

import com.labteto.dshmobile.core.wire.RpcError
import com.labteto.dshmobile.core.wire.RpcResult
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** A microphone a test drives frame by frame, and can refuse to open. */
private class FakeCapture : PcmCapture {
    var sink: PcmSink? = null
    var starts = 0
    var stops = 0
    var released = 0
    var canStart = true

    override fun start(sink: PcmSink): Boolean {
        starts++
        this.sink = sink
        return canStart
    }

    override fun stop() { stops++ }

    override fun release() { released++ }

    /** [bytes] of near-silence, as the reader thread would hand them over. */
    fun frame(bytes: Int = 3_200) {
        sink?.onFrame(ByteArray(bytes) { (it % 7).toByte() }, bytes)
    }

    /**
     * [bytes] of a voice: a 1 kHz tone at the level a microphone at arm's length carries, which is
     * well inside the band the engine reads as speech. [at] is the sample offset, so consecutive
     * frames do not click into each other.
     */
    fun voiceFrame(bytes: Int = 3_200, at: Int = 0) = toneFrame(12_000.0, bytes, at)

    /**
     * [bytes] of a 1 kHz tone of [amplitude], at sample offset [at]. The way to draw a level the
     * engine can be asked about: full scale is 0 dBFS, and a sine of this amplitude reads
     * `20·log10(amplitude/√2/32768)` points below it, before the engine's own offset.
     */
    fun toneFrame(amplitude: Double, bytes: Int = 3_200, at: Int = 0) {
        val buffer = ByteArray(bytes)
        for (index in 0 until bytes / 2) {
            val sample = (amplitude * sin(2.0 * PI * 1_000.0 * (at + index) / 16_000.0)).toInt().toShort()
            buffer[2 * index] = (sample.toInt() and 0xFF).toByte()
            buffer[2 * index + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
        }
        sink?.onFrame(buffer, bytes)
    }
}

/** Every report the engine made, in order, as one line each. */
private class RecordingListener : SpeechListener {
    val events = mutableListOf<String>()

    override fun onReady() { events += "ready" }

    override fun onLevel(rmsDb: Float) { events += "level" }

    override fun onEndOfSpeech() { events += "end" }

    override fun onPartial(stable: String?, unstable: String?) { events += "partial" }

    override fun onResults(results: List<String>) { events += "results:${results.joinToString("|")}" }

    override fun onProblem(problem: DictationProblem) { events += "problem:$problem" }
}

/** Queues posted work until the test runs it, the way a main looper does. */
private class StepPoster : MainPoster {
    private val queued = ArrayDeque<() -> Unit>()

    // The engine's worker hands work over from its own thread while the test is draining it, and a real
    // looper accepts that from anywhere, so the queue has to be taken as one step: reading it first and
    // taking from it afterwards loses an item — or, with an empty one, throws — exactly when the engine
    // finishes a take on its own.
    private fun take(): (() -> Unit)? = synchronized(queued) { queued.removeFirstOrNull() }

    private fun empty(): Boolean = synchronized(queued) { queued.isEmpty() }

    override fun post(action: () -> Unit) {
        synchronized(queued) { queued.add(action) }
    }

    fun drain() {
        while (true) {
            val action = take() ?: break
            action.invoke()
        }
    }

    /** Runs what is queued, waiting for the engine's worker to catch up, until two passes are idle. */
    fun settle() {
        var idle = 0
        while (idle < 2) {
            if (empty()) {
                Thread.sleep(20)
                idle++
            } else {
                drain()
                idle = 0
            }
        }
        drain()
    }
}

/** The harness side: what it was asked for, and what it answers. */
private class FakeTranscriber(
    var answer: RpcResult<String> = RpcResult.Ok("hola món"),
    /** Held inside the call until the test opens it, to stand in for a slow model. */
    private val gate: CountDownLatch? = null,
) : SpeechTranscriber {
    val sent = mutableListOf<String>()
    val asked = mutableListOf<String?>()
    val called = CountDownLatch(1)

    override suspend fun transcribe(audioBase64: String, language: String?): RpcResult<String> {
        sent += audioBase64
        asked += language
        called.countDown()
        gate?.await(2, TimeUnit.SECONDS)
        return answer
    }
}

/**
 * The rules of a take sent to the harness: what may be recorded, how much of it, what goes over the
 * line, and what an answer or a refusal becomes.
 *
 * The connection is a [FakeTranscriber] and the microphone a [FakeCapture], because the interesting
 * parts are the engine's own decisions — the caps, the stale take, the error mapping — and none of
 * them need a socket or a device.
 */
class HarnessSpeechEngineTest {
    private val capture = FakeCapture()
    private val poster = StepPoster()
    private val listener = RecordingListener()

    private fun engine(
        limits: SpeechLimits? = SpeechLimits(120.0, 4L * 1024 * 1024, emptyList()),
        transcriber: FakeTranscriber = FakeTranscriber(),
    ): Pair<HarnessSpeechEngine, FakeTranscriber> =
        HarnessSpeechEngine(capture, transcriber, { limits }, poster) to transcriber

    private fun wavBytes(sent: String): ByteArray = Base64.getDecoder().decode(sent)

    private fun int32(bytes: ByteArray, at: Int): Int =
        ByteBuffer.wrap(bytes, at, 4).order(ByteOrder.LITTLE_ENDIAN).int

    // ---- whether a take is possible at all ----

    @Test fun aHarnessWithoutASpeechModelNeverOpensTheMicrophone() {
        val (engine, _) = engine(limits = null)
        assertFalse(engine.available)
        engine.start("ca-ES", listener)
        poster.drain()
        assertEquals(listOf("problem:Service"), listener.events)
        assertEquals(0, capture.starts)
    }

    @Test fun aLanguageTheModelDoesNotListIsRefusedBeforeAnyAudio() {
        val limits = SpeechLimits(120.0, 4L * 1024 * 1024, listOf("ca", "es"))
        val (engine, _) = engine(limits = limits)
        assertTrue(engine.available)
        engine.start("de-DE", listener)
        poster.drain()
        assertEquals(listOf("problem:Language"), listener.events)
        assertEquals(0, capture.starts)
        // The retry the controller makes with no language is detection, not the phone's default.
        engine.start(null, listener)
        poster.drain()
        assertEquals(listOf("problem:Language", "ready"), listener.events)
        assertEquals(1, capture.starts)
    }

    @Test fun aHostWithNoRoomForATakeIsTheServiceFailing() {
        val (engine, _) = engine(limits = SpeechLimits(0.05, 4L * 1024 * 1024, emptyList()))
        engine.start("ca", listener)
        poster.drain()
        assertEquals(listOf("problem:Service"), listener.events)
        assertEquals(0, capture.starts)
    }

    @Test fun amicrophoneThatWillNotOpenSaysSoAsAudio() {
        capture.canStart = false
        val (engine, _) = engine()
        engine.start("ca", listener)
        poster.drain()
        assertEquals(listOf("problem:Audio"), listener.events)
    }

    @Test fun aHarnessModelIsGivenFarLongerToAnswerThanThePhone() {
        val (engine, _) = engine()
        // The ceiling a provider puts on itself, so the explanation that arrives is the host's and not
        // this app's; the carrier is told to give the route room for it.
        assertEquals(60_000L, engine.finishDeadlineMs)
    }

    // ---- what a take becomes ----

    @Test fun theTakeGoesAsOneCanonicalWavAndTheHostsOwnLanguageCode() {
        val (engine, transcriber) = engine(
            // A code the recognizer listed is the only one worth naming; the roster is the same one the
            // host checks the take against.
            limits = SpeechLimits(120.0, 4L * 1024 * 1024, listOf("ca", "es")),
            transcriber = FakeTranscriber(answer = RpcResult.Ok("hola món")),
        )
        engine.start("ca-ES", listener)
        poster.drain()
        repeat(2) { capture.frame(3_200) }
        engine.stopListening()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        poster.settle()

        assertEquals(listOf("ca"), transcriber.asked)
        assertEquals(1, transcriber.sent.size)
        val wav = wavBytes(transcriber.sent.single())
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(6_400, int32(wav, 40))
        assertEquals(PcmWav.HEADER_BYTES + 6_400, wav.size)
        assertEquals(listOf("ready", "level", "level", "results:hola món"), listener.events)
    }

    @Test fun anAskingWithNoLanguageAndNoRosterNamesNoLanguage() {
        val (engine, transcriber) = engine()
        engine.start(null, listener)
        repeat(4) { capture.frame(3_200) }
        engine.stopListening()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        poster.settle()
        // Nothing named at all, so the host answers in the language it was configured for. What must
        // never go over the line is an empty string: the host reads that as a language it has never
        // heard of and refuses the recording the person already made.
        assertEquals(listOf<String?>(null), transcriber.asked)
    }

    @Test fun detectionIsAskedForInTheWordsTheRosterItselfUses() {
        val limits = SpeechLimits(120.0, 4L * 1024 * 1024, listOf("auto", "ca", "es"))
        val (engine, transcriber) = engine(limits = limits)
        engine.start(null, listener)
        repeat(4) { capture.frame(3_200) }
        engine.stopListening()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        poster.settle()
        assertEquals(listOf<String?>("auto"), transcriber.asked)
    }

    @Test fun aLanguageTheRosterLacksGoesToItsDetectionInsteadOfBeingRefused() {
        val limits = SpeechLimits(120.0, 4L * 1024 * 1024, listOf("auto", "ca"))
        val (engine, transcriber) = engine(limits = limits)
        engine.start("ja-JP", listener)
        assertEquals(listOf("ready"), listener.events)
        repeat(4) { capture.frame(3_200) }
        engine.stopListening()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        poster.settle()
        // A recognizer that looks for any language has a better chance at Japanese than the host's
        // configured Catalan does, so the take is kept and the language is not.
        assertEquals(listOf<String?>("auto"), transcriber.asked)
    }

    @Test fun aTakeTooShortToBeAPhraseIsNeverSent() {
        val (engine, transcriber) = engine()
        engine.start("ca", listener)
        capture.frame(3_200)
        engine.stopListening()
        poster.settle()
        assertEquals(0, transcriber.sent.size)
        assertEquals("results:", listener.events.last())
    }

    @Test fun blankTextIsNothingRecognizedAndNotAFailure() {
        val (engine, transcriber) = engine(transcriber = FakeTranscriber(answer = RpcResult.Ok("   ")))
        engine.start("ca", listener)
        repeat(4) { capture.frame(3_200) }
        engine.stopListening()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        poster.settle()
        assertEquals("results:", listener.events.last())
        assertFalse(listener.events.any { it.startsWith("problem:") })
    }

    @Test fun theHostsOwnCapEndsTheTakeInsteadOfRefusingItLater() {
        val (engine, transcriber) = engine(limits = SpeechLimits(1.0, 4L * 1024 * 1024, emptyList()))
        engine.start("ca", listener)
        // Twenty 100 ms frames: two seconds of speech into a one second allowance.
        repeat(20) { capture.frame(3_200) }
        // The cap's own report is what submits the take, so the queue has to run before it happens.
        poster.drain()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        poster.settle()

        assertTrue("the cap reports the take as over", listener.events.contains("end"))
        assertEquals(1, transcriber.sent.size)
        // Exactly the allowance, not one frame more.
        assertEquals(32_000, int32(wavBytes(transcriber.sent.single()), 40))
    }

    @Test fun apauseOfItsOwnEndsTheTakeLikeThePhoneEngineDoes() {
        val (engine, transcriber) = engine()
        engine.start("ca", listener)
        // Half a second of voice, then three seconds of an empty room.
        repeat(5) { index -> capture.voiceFrame(3_200, at = index * 1_600) }
        repeat(30) { capture.frame(3_200) }
        // No tap: the engine's own reading of the level closes the take, and the queue has to run for
        // that report to be what submits it.
        poster.drain()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        poster.settle()

        assertTrue("a pause reports the take as over", listener.events.contains("end"))
        assertEquals(1, transcriber.sent.size)
        // Five frames of voice and the twenty-five that prove it stopped: nothing after that is sent,
        // so neither the link nor the model pays for the room being quiet.
        assertEquals(96_000, int32(wavBytes(transcriber.sent.single()), 40))
    }

    @Test fun aVoiceTooQuietForTheBandStillEndsItsOwnTake() {
        val (engine, transcriber) = engine()
        engine.start("ca", listener)
        // An amplitude of 900 reads a little under the band's floor and 130 a room that is genuinely
        // quiet, so nothing here crosses SILENCE_LEVEL: the only thing that says a voice was heard is
        // the 17 dB the take itself swings over. A phone carried at arm's length, or one whose own gain
        // is low, records a whole sentence like this.
        repeat(5) { index -> capture.toneFrame(900.0, at = index * 1_600) }
        repeat(30) { capture.toneFrame(130.0) }
        poster.drain()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        poster.settle()

        assertTrue("a quiet voice gets its own pause read as an end", listener.events.contains("end"))
        assertEquals(1, transcriber.sent.size)
        assertEquals(96_000, int32(wavBytes(transcriber.sent.single()), 40))
    }

    @Test fun asoftsentencegoingondoesnotcutthetake() {
        val (engine, transcriber) = engine()
        engine.start("ca", listener)
        // The room first, so the take learns what its own silence sounds like, and then two and a half
        // seconds of a voice at arm's length: not one frame of it reaches the band's line, and every
        // frame of it stands well over the room tone of the same take. Reading the pause as a drop from
        // the loudest syllable cut exactly this in half, because the words that follow a loud one are
        // quieter than it.
        repeat(2) { index -> capture.toneFrame(130.0, at = index * 1_600) }
        repeat(25) { index ->
            capture.toneFrame(if (index % 2 == 0) 900.0 else 700.0, at = (index + 2) * 1_600)
        }
        poster.drain()
        assertEquals(0, transcriber.sent.size)
        assertFalse(listener.events.contains("end"))
    }

    @Test fun stoppingAMicrophoneThatIsAlreadyDownSendsNothingAndBuriesNothing() {
        val (engine, transcriber) = engine()
        engine.start("ca", listener)
        repeat(5) { index -> capture.voiceFrame(3_200, at = index * 1_600) }
        repeat(30) { capture.frame(3_200) }
        poster.drain()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        // A moment later the person taps the microphone anyway, not knowing the take ended itself. What
        // that tap would hand over now is an empty take, and its "nothing recognized" would arrive
        // before the text the harness is still working out.
        engine.stopListening()
        poster.settle()
        assertEquals(1, transcriber.sent.size)
        assertEquals(1, listener.events.count { it.startsWith("results:") })
        assertEquals("results:hola món", listener.events.last())
    }

    @Test fun anEmptyRoomBeforeAnyVoiceNeverEndsATake() {
        val (engine, transcriber) = engine()
        engine.start("ca", listener)
        // Four seconds with nobody speaking: a take that has not started cannot be ended by silence.
        repeat(40) { capture.frame(3_200) }
        poster.drain()
        assertEquals(0, transcriber.sent.size)
        assertFalse(listener.events.contains("end"))
    }

    @Test fun abroadPauseInTheMiddleOfASentenceIsNotTheEndOfOne() {
        val (engine, transcriber) = engine()
        engine.start("ca", listener)
        // Two and a quarter seconds of voice, a pause just short of the gate, and voice again.
        repeat(10) { index -> capture.voiceFrame(3_200, at = index * 1_600) }
        repeat(22) { capture.frame(3_200) }
        repeat(3) { index -> capture.voiceFrame(3_200, at = index * 1_600) }
        poster.drain()
        assertEquals(0, transcriber.sent.size)
        assertFalse(listener.events.contains("end"))
    }

    // ---- takes that end before the answer ----

    @Test fun acancelEndsTheTakeAndNothingRecordedAfterItIsUsed() {
        val (engine, transcriber) = engine()
        engine.start("ca", listener)
        repeat(2) { capture.frame(3_200) }
        engine.cancel()
        repeat(4) { capture.frame(3_200) }
        engine.stopListening()
        poster.settle()
        assertEquals(0, transcriber.sent.size)
        assertEquals("results:", listener.events.last())
    }

    @Test fun aTranscriptThatArrivesAfterTheTakeWasReplacedIsDropped() {
        val gate = CountDownLatch(1)
        val transcriber = FakeTranscriber(gate = gate)
        val (engine, _) = engine(transcriber = transcriber)
        engine.start("ca", listener)
        repeat(4) { capture.frame(3_200) }
        engine.stopListening()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        engine.cancel()
        gate.countDown()
        poster.settle()
        assertEquals(0, listener.events.filter { it.startsWith("results:") || it.startsWith("problem:") }.size)
    }

    @Test fun releasingHandsTheMicrophoneBackAndEndsTheEngine() {
        val (engine, _) = engine()
        engine.start("ca", listener)
        poster.drain()
        assertEquals(listOf("ready"), listener.events)
        engine.release()
        assertEquals(1, capture.released)
        // A released engine is not restarted by a tap: the screen builds a new one.
        listener.events.clear()
        engine.start("ca", listener)
        poster.drain()
        assertEquals(emptyList<String>(), listener.events)
        assertEquals(1, capture.starts)
    }

    // ---- what the harness's refusals become ----

    @Test fun aModelThatIsNotReadyIsReportedAsUnavailable() {
        val (engine, transcriber) = engine(
            transcriber = FakeTranscriber(
                answer = RpcResult.Err(RpcError("speech/transcription-failed", "the model is not prepared")),
            ),
        )
        engine.start("ca", listener)
        repeat(4) { capture.frame(3_200) }
        engine.stopListening()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        poster.settle()
        assertEquals("problem:Service", listener.events.last())
    }

    @Test fun bytesTheHostWouldNotAcceptAreNotSentTwice() {
        val (engine, transcriber) = engine(
            transcriber = FakeTranscriber(
                answer = RpcResult.Err(RpcError("speech/invalid-audio", "Audio exceeds the byte limit")),
            ),
        )
        engine.start("ca", listener)
        repeat(4) { capture.frame(3_200) }
        engine.stopListening()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        poster.settle()
        assertEquals("problem:Failed", listener.events.last())
    }
}
