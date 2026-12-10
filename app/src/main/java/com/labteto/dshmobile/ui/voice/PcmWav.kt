package com.labteto.dshmobile.ui.voice

/**
 * The one recording format the harness accepts from a person's microphone.
 *
 * `speech/transcribe` checks the bytes itself (`validateWave` in
 * `packages/experimental/speech-to-text/src/wave.ts`): a RIFF/WAVE file with exactly one `fmt ` chunk
 * of 16 bytes describing PCM (format 1), one channel, 16 kHz, 16 bits, a byte rate of 32 000, a block
 * alignment of 2, then one `data` chunk whose length is the rest of the file, and nothing else — no
 * LIST chunk, no fact chunk, no trailing padding byte. Anything else comes back as
 * `speech/invalid-audio`, which is why the header is written out here field by field rather than
 * produced by some encoder that likes to add an extension.
 *
 * 16 kHz mono PCM16 is 32 000 bytes a second, which is also what the harness assumes when it turns a
 * byte count into a duration; recording at any other rate would make the app's idea of a take's
 * length disagree with the host's.
 */
object PcmWav {
    /** Samples per second the harness requires. */
    const val SAMPLE_RATE = 16_000

    /** Bytes of PCM per second at [SAMPLE_RATE]: mono, 16 bits. */
    const val BYTES_PER_SECOND = SAMPLE_RATE * 2

    /** The fixed header [encode] writes, before the samples. */
    const val HEADER_BYTES = 44

    /** PCM bytes [seconds] of recording is worth, for a cap the host can check the same way. */
    fun bytesForSeconds(seconds: Double): Long =
        if (seconds.isNaN() || seconds <= 0.0) 0L else (seconds * BYTES_PER_SECOND).toLong()

    /**
     * [pcm] as a canonical WAV of [SAMPLE_RATE] mono PCM16: [HEADER_BYTES] of header and then the
     * samples, unchanged. An odd length is refused rather than silently padded, because the host
     * requires the data chunk to be a whole number of samples.
     */
    fun encode(pcm: ByteArray): ByteArray {
        require(pcm.size % 2 == 0) { "PCM16 needs a whole number of samples" }
        val out = ByteArray(HEADER_BYTES + pcm.size)
        writeAscii(out, 0, "RIFF")
        writeInt32(out, 4, out.size - 8)
        writeAscii(out, 8, "WAVE")
        writeAscii(out, 12, "fmt ")
        writeInt32(out, 16, 16)                 // `fmt ` chunk size, the only one the host accepts
        writeInt16(out, 20, 1)                  // PCM
        writeInt16(out, 22, 1)                  // mono
        writeInt32(out, 24, SAMPLE_RATE)
        writeInt32(out, 28, BYTES_PER_SECOND)   // byte rate
        writeInt16(out, 32, 2)                  // block alignment
        writeInt16(out, 34, 16)                 // bits per sample
        writeAscii(out, 36, "data")
        writeInt32(out, 40, pcm.size)
        pcm.copyInto(out, HEADER_BYTES)
        return out
    }

    private fun writeAscii(out: ByteArray, at: Int, text: String) {
        text.forEachIndexed { index, char -> out[at + index] = char.code.toByte() }
    }

    private fun writeInt32(out: ByteArray, at: Int, value: Int) {
        out[at] = (value and 0xFF).toByte()
        out[at + 1] = (value ushr 8 and 0xFF).toByte()
        out[at + 2] = (value ushr 16 and 0xFF).toByte()
        out[at + 3] = (value ushr 24 and 0xFF).toByte()
    }

    private fun writeInt16(out: ByteArray, at: Int, value: Int) {
        out[at] = (value and 0xFF).toByte()
        out[at + 1] = (value ushr 8 and 0xFF).toByte()
    }
}
