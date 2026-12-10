package com.labteto.dshmobile.ui.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.concurrent.thread

/**
 * Frames of one take, delivered away from the main thread until the capture is stopped.
 *
 * The engine, not the capture, decides when a take is over: [onFrame] is where the byte cap that
 * keeps a recording inside what the harness accepts is measured.
 */
internal interface PcmSink {
    /** [size] bytes of PCM16 at [SAMPLE_RATE] mono, from [buffer]'s start. */
    fun onFrame(buffer: ByteArray, size: Int)

    /** Capture stopped by itself — another app took the microphone, or the device stopped delivering. */
    fun onInterrupted()
}

/**
 * A microphone that produces exactly the samples the harness wants: 16 kHz, mono, PCM16, no
 * resampling and no encoding in between.
 *
 * A seam rather than a nest of `AudioRecord` calls inside the engine, so the engine's own rules —
 * the cap, the levels, what a failure becomes — are testable without a device.
 */
internal interface PcmCapture {
    /** Begin capturing for one take, or return false when the microphone cannot be opened. */
    fun start(sink: PcmSink): Boolean

    /** End capture. Safe more than once, and safe from the capture thread itself. */
    fun stop()

    /** Give the microphone back. The capture is not reused after this. */
    fun release()
}

/** [PcmCapture] over `AudioRecord`, on its own reader thread. */
internal class MicrophonePcmCapture : PcmCapture {
    private var record: AudioRecord? = null
    private var reader: Thread? = null

    /** Cleared before the reader is asked to finish, so a half-filled last frame is not delivered. */
    @Volatile private var capturing = false

    /**
     * `VOICE_RECOGNITION`, which is what the platform's own recogniser asks for: it is the only
     * source that reliably leaves the signal alone — `MIC` applies whatever tuning the maker likes,
     * including noise suppression that eats consonants.
     *
     * RECORD_AUDIO is the caller's business: the controller asks for it before a take starts, and a
     * missing permission surfaces as the `SecurityException` caught below.
     */
    override fun start(sink: PcmSink): Boolean {
        stop()
        val minimum = AudioRecord.getMinBufferSize(
            PcmWav.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minimum <= 0) return false
        // A full second of samples, so a thread that is a moment late does not drop audio.
        // Spelled as a catch rather than `runCatching` because the missing permission is a real,
        // expected outcome here: `DictationHost` asks for RECORD_AUDIO before a take starts, but a
        // system that revoked it in the meantime answers with this exception instead of a device.
        val created = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                PcmWav.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minimum.coerceAtLeast(PcmWav.BYTES_PER_SECOND),
            )
        } catch (denied: SecurityException) {
            null
        }
        if (created == null || created.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { created?.release() }
            return false
        }
        // 100 ms of samples: short enough that the listening indicator moves, long enough that the
        // level it carries is a real average rather than one syllable.
        val frame = ByteArray(FRAME_BYTES)
        record = created
        capturing = true
        runCatching { created.startRecording() }.onFailure {
            capturing = false
            runCatching { created.release() }
            record = null
            sink.onInterrupted()
            return false
        }
        if (created.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            capturing = false
            runCatching { created.release() }
            record = null
            sink.onInterrupted()
            return false
        }
        reader = thread(name = "dsh-dictation") {
            var interrupted = false
            while (capturing) {
                val read = runCatching { created.read(frame, 0, frame.size) }.getOrDefault(-1)
                if (!capturing) break
                if (read > 0) sink.onFrame(frame, read)
                // A negative code is the device or the handle failing, not a short read: a take that
                // ends early because it filled up clears `capturing` instead.
                else if (read < 0) {
                    interrupted = true
                    break
                }
            }
            runCatching { created.stop() }
            if (interrupted) sink.onInterrupted()
        }
        return true
    }

    override fun stop() {
        capturing = false
        val waiting = reader
        reader = null
        // Joined so the samples already in the device's buffer are in the take before it is encoded.
        // From the reader's own thread there is nothing to wait for.
        if (waiting != null && waiting !== Thread.currentThread()) {
            runCatching { waiting.join(JOIN_MILLIS) }
        }
        val ending = record
        record = null
        if (ending != null) runCatching { ending.release() }
    }

    override fun release() = stop()

    private companion object {
        /** 100 ms of samples at [PcmWav.SAMPLE_RATE]. */
        const val FRAME_BYTES = 3_200

        /** How long stopping waits for the reader; the device's buffer holds about a second. */
        const val JOIN_MILLIS = 300L
    }
}
