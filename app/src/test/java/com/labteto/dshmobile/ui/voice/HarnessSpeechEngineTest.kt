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

    /** [bytes] of silence, as the reader thread would hand them over. */
    fun frame(bytes: Int = 3_200) {
        sink?.onFrame(ByteArray(bytes) { (it % 7).toByte() }, bytes)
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

    override fun post(action: () -> Unit) { queued.add(action) }

    fun drain() {
        while (queued.isNotEmpty()) queued.removeFirst().invoke()
    }

    /** Runs what is queued, waiting for the engine's worker to catch up, until two passes are idle. */
    fun settle() {
        var idle = 0
        while (idle < 2) {
            if (queued.isEmpty()) {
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
    val asked = mutableListOf<String>()
    val called = CountDownLatch(1)

    override suspend fun transcribe(audioBase64: String, language: String): RpcResult<String> {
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
        assertEquals(25_000L, engine.finishDeadlineMs)
    }

    // ---- what a take becomes ----

    @Test fun theTakeGoesAsOneCanonicalWavAndTheHostsOwnLanguageCode() {
        val (engine, transcriber) = engine(transcriber = FakeTranscriber(answer = RpcResult.Ok("hola món")))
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

    @Test fun anAskingWithNoLanguageLetsTheModelDetectIt() {
        val (engine, transcriber) = engine()
        engine.start(null, listener)
        repeat(4) { capture.frame(3_200) }
        engine.stopListening()
        assertTrue(transcriber.called.await(2, TimeUnit.SECONDS))
        poster.settle()
        assertEquals(listOf(SPEECH_LANGUAGE_AUTO), transcriber.asked)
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
