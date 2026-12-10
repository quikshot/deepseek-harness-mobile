package com.labteto.dshmobile.connection

/**
 * Which recogniser turns a dictation take into text.
 *
 * `device` is the phone's own speech service, which is what dictation has always been and what a
 * phone uses when nobody has chosen otherwise. `harness` records on the phone and sends the
 * recording to the harness's speech Remote — the same recognizer, model and language the web UI
 * dictates into, on hardware someone chose rather than whatever the phone's maker ships.
 *
 * The choice is per device, not per host, because it describes the phone's arrangement with its
 * microphone. It only means anything while the connected harness actually has a speech Remote, which
 * is what the `speech/catalog` probe says; without one, the app dictates on the phone whatever this
 * says.
 */
object DictationEngine {
    const val DEVICE: String = "device"
    const val HARNESS: String = "harness"

    /** Anything unstored or unrecognised is the phone's own service, as it was before this existed. */
    fun normalize(value: String?): String = if (value == HARNESS) HARNESS else DEVICE
}
