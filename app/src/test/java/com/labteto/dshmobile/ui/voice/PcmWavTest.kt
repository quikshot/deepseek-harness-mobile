package com.labteto.dshmobile.ui.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The recording format `speech/transcribe` accepts, checked the way the host checks it.
 *
 * `validateWave` in `packages/experimental/speech-to-text/src/wave.ts` reads a list of fixed offsets
 * and nothing else, and refuses anything it was not given: a `LIST` chunk, a `fact` chunk, a trailing
 * padding byte or a length that disagrees with the file all come back as `speech/invalid-audio`. A
 * general-purpose encoder would produce some of those, and a decoder in a test would forgive all of
 * them, so the offsets are asserted one by one here instead.
 */
class PcmWavTest {
    private fun ascii(bytes: ByteArray, at: Int): String = String(bytes, at, 4, Charsets.US_ASCII)

    private fun int32(bytes: ByteArray, at: Int): Int =
        ByteBuffer.wrap(bytes, at, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun int16(bytes: ByteArray, at: Int): Int =
        ByteBuffer.wrap(bytes, at, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()

    /** A tenth of a second of a rising tone: 1 600 samples, 3 200 bytes, little-endian like the mic. */
    private fun tone(): ByteArray {
        val out = ByteArray(3_200)
        var sample = 0
        var at = 0
        while (at + 1 < out.size) {
            out[at] = (sample and 0xFF).toByte()
            out[at + 1] = (sample shr 8 and 0xFF).toByte()
            sample += 8
            at += 2
        }
        return out
    }

    @Test fun theHeaderSaysSixteenKilohertzMonoPcm16() {
        val out = PcmWav.encode(tone())
        assertEquals("RIFF", ascii(out, 0))
        assertEquals("WAVE", ascii(out, 8))
        assertEquals("fmt ", ascii(out, 12))
        assertEquals(16, int32(out, 16))
        assertEquals(1, int16(out, 20))
        assertEquals(1, int16(out, 22))
        assertEquals(16_000, int32(out, 24))
        assertEquals(32_000, int32(out, 28))
        assertEquals(2, int16(out, 32))
        assertEquals(16, int16(out, 34))
        assertEquals("data", ascii(out, 36))
    }

    @Test fun everyLengthFieldAgreesWithTheFile() {
        val out = PcmWav.encode(tone())
        // readUInt32LE(4) === length - 8 and readUInt32LE(40) === length - 44, the two checks that
        // catch a file whose chunks do not add up.
        assertEquals(out.size - 8, int32(out, 4))
        assertEquals(out.size - PcmWav.HEADER_BYTES, int32(out, 40))
        assertEquals(0, (out.size - PcmWav.HEADER_BYTES) % 2)
        // The duration the host works out from the byte count, which must stay inside its own cap.
        assertEquals(0.1, (out.size - PcmWav.HEADER_BYTES) / 32_000.0, 1e-9)
    }

    @Test fun nothingIsWrittenAfterTheSamples() {
        val pcm = tone()
        val out = PcmWav.encode(pcm)
        assertEquals(PcmWav.HEADER_BYTES + pcm.size, out.size)
        assertArrayEquals(pcm, out.copyOfRange(PcmWav.HEADER_BYTES, out.size))
    }

    @Test fun aHalfSampleIsRefusedRatherThanPadded() {
        // A padding byte would make the data chunk a length the host rejects, and silently adding one
        // would put a click at the end of the take.
        try {
            PcmWav.encode(ByteArray(3))
            throw AssertionError("an odd number of bytes should not encode")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test fun anEmptyTakeStillProducesAWholeHeader() {
        val out = PcmWav.encode(ByteArray(0))
        assertEquals(PcmWav.HEADER_BYTES, out.size)
        assertEquals(0, int32(out, 40))
    }

    @Test fun bytesForSecondsUsesTheSameArithmeticAsTheHost() {
        assertEquals(32_000L, PcmWav.bytesForSeconds(1.0))
        assertEquals(3_840_000L, PcmWav.bytesForSeconds(120.0))
        assertEquals(0L, PcmWav.bytesForSeconds(0.0))
        assertEquals(0L, PcmWav.bytesForSeconds(-5.0))
        assertEquals(0L, PcmWav.bytesForSeconds(Double.NaN))
        // An unbounded duration saturates rather than overflowing; the byte cap is what trims it.
        assertEquals(Long.MAX_VALUE, PcmWav.bytesForSeconds(Double.POSITIVE_INFINITY))
    }
}
