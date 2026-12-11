package com.labteto.dshmobile.core.wire

import com.labteto.dshmobile.core.wire.dto.SpeechCatalog
import com.labteto.dshmobile.core.wire.dto.SpeechTranscriptionRequest
import com.labteto.dshmobile.core.wire.dto.SpeechTranscript
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The speech wire shapes, decoded from JSON written the way the harness writes it.
 *
 * The speech Remote belongs to an optional bundle whose types live on the host, so the only thing
 * keeping this side honest is a fixture that spells the fields as `types.ts` does — including the
 * ones this app does not read yet, and a couple it has never heard of. A renamed field would
 * otherwise decode into a silent default, which reads as "the harness has no recognizer".
 */
class SpeechWireTest {

    private val catalogJson = """
        {
          "providers": [
            {
              "id": "whisper-local",
              "name": "Whisper (local)",
              "location": "host-local",
              "languages": ["auto", "ca", "es", "en"],
              "preparation": {
                "phase": "downloading",
                "resource": "model",
                "completedBytes": 1546188224,
                "totalBytes": 1546292224,
                "step": "model",
                "steps": [
                  { "kind": "check", "status": "complete" },
                  { "kind": "model", "status": "running", "startedAt": 1764000000000 }
                ]
              },
              "setupEstimate": {
                "recommendedDiskBytes": 3221225472,
                "expectedMemoryBytes": 2147483648,
                "minimumMinutes": 0.5,
                "maximumMinutes": 3.0
              },
              "downloadSources": ["cdn", "huggingface"],
              "tokenizerVocabulary": "unheard-of-on-the-phone"
            },
            { "id": "bundled", "name": "Bundled", "preparation": { "phase": "ready" } }
          ],
          "selection": { "providerId": "whisper-local", "language": "ca" },
          "maxAudioBytes": 4194304,
          "maxDurationSeconds": 120,
          "preparationDefaults": { "ignored": true }
        }
    """.trimIndent()

    @Test
    fun theCatalogKeepsEveryProviderAndTheHostsOwnLimits() {
        val catalog = WireJson.decodeFromString<SpeechCatalog>(catalogJson)
        assertEquals(2, catalog.providers.size)
        assertEquals(listOf("whisper-local", "bundled"), catalog.providers.map { it.id })
        assertEquals(4194304L, catalog.maxAudioBytes)
        assertEquals(120.0, catalog.maxDurationSeconds)
        assertEquals("whisper-local", catalog.selection.providerId)
        assertEquals("ca", catalog.selection.language)
    }

    @Test
    fun aProviderThatHasNotBeenPreparedStillReadsAsAPossibility() {
        val catalog = WireJson.decodeFromString<SpeechCatalog>(catalogJson)
        val provider = catalog.providers.first { it.id == "whisper-local" }
        assertEquals("host-local", provider.location)
        assertEquals(listOf("auto", "ca", "es", "en"), provider.languages)
        assertEquals(listOf("cdn", "huggingface"), provider.downloadSources)
        assertEquals("downloading", provider.preparation.phase)
        assertEquals(1546188224L, provider.preparation.completedBytes)
        assertEquals(1546292224L, provider.preparation.totalBytes)
        assertEquals("model", provider.preparation.step)
        assertEquals(2, provider.preparation.steps.size)
        assertEquals(1764000000000L, provider.preparation.steps[1].startedAt)
        assertEquals(3221225472L, provider.setupEstimate?.recommendedDiskBytes)
        assertEquals(3.0, provider.setupEstimate?.maximumMinutes)

        val spare = catalog.providers.first { it.id == "bundled" }
        assertEquals("ready", spare.preparation.phase)
        assertEquals(emptyList(), spare.languages)
        assertNull(spare.setupEstimate)
        assertEquals(0L, spare.preparation.completedBytes)
    }

    @Test
    fun afailedPreparationCarriesTheHostsOwnWords() {
        val catalog = WireJson.decodeFromString<SpeechCatalog>(
            """{"providers":[{"id":"m","name":"M","preparation":{
               "phase":"failed","message":"the model download failed","download":{"resource":"model","source":"cdn","reason":"dns"}}}]}"""
                .trimIndent(),
        )
        val preparation = catalog.providers.single().preparation
        assertEquals("failed", preparation.phase)
        assertEquals("the model download failed", preparation.message)
        assertTrue(catalog.providers.single().downloadSources.isEmpty())
    }

    @Test
    fun aTranscriptIsTextAndTheTwoTimingsTheHostMeasures() {
        val transcript = WireJson.decodeFromString<SpeechTranscript>(
            """{"text":"Bon dia, món","audioSeconds":3.2,"inferenceSeconds":1.04}""",
        )
        assertEquals("Bon dia, món", transcript.text)
        assertEquals(3.2, transcript.audioSeconds)
        assertEquals(1.04, transcript.inferenceSeconds)
        // Empty text is the host's way of saying there was no speech, not an error.
        assertEquals("", WireJson.decodeFromString<SpeechTranscript>("{}").text)
    }

    @Test
    fun aTranscriptionRequestCarriesTheAudioAndOmitsWhatItIsNotAskingFor() {
        val json = WireJson.encodeToString(
            SpeechTranscriptionRequest.serializer(),
            SpeechTranscriptionRequest(audioBase64 = "UklGRg=="),
        )
        assertTrue(json.contains("\"audioBase64\":\"UklGRg==\""))
        // A `language` key that is absent leaves the host's configured language in charge. An empty
        // string must never go out as one: the host holds the field to the provider's roster, reads
        // `""` as a language it has never heard of, and refuses the recording over it. An unset
        // provider is omitted too, because the host then uses the recognizer it selected itself.
        assertTrue(!json.contains("language"))
        assertTrue(!json.contains("providerId"))
    }

    @Test
    fun aLanguageAskedForGoesOverTheLineAsTheRosterSpellsIt() {
        val json = WireJson.encodeToString(
            SpeechTranscriptionRequest.serializer(),
            SpeechTranscriptionRequest(audioBase64 = "UklGRg==", providerId = "whisper-local", language = "auto"),
        )
        // `auto` is how a roster writes detection, which is why detection is spelled that way and not
        // by sending nothing at all — the provider behind it drops it before its own model sees one.
        assertTrue(json.contains("\"language\":\"auto\""))
        assertTrue(json.contains("\"providerId\":\"whisper-local\""))
    }
}
