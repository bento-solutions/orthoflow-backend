package com.orthoflow.voice.infrastructure.stt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orthoflow.voice.infrastructure.provider.VoiceProviderProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Locale;

/**
 * Speech-to-text backed by ElevenLabs' Scribe v3.
 *
 * <p>Measured against AssemblyAI on French dental dictation with the same clips and the same key
 * terms (December 2026, synthetic voices, clean and with machine noise): more tooth numbers kept
 * in noise (93 of 108 against 80), fewer wrong ones written (6 against 10), and an answer in
 * 0.43 s against 0.69 s. From noise alone it returns nothing.
 *
 * <p>The language is a hint, not a filter: told French, it still writes Arabic speech in Arabic
 * script, which is what the browser's language filter needs to tell a patient's Darija from a
 * command.
 *
 * <p>What it does not give is a warning: a wrong tooth number comes back as confident as a right
 * one, so the confidence floor below only catches speech drowned in noise.
 *
 * <p>ElevenLabs keeps the audio and the text it is sent unless the workspace is on an Enterprise
 * plan with zero retention, so this vendor stays unattested ({@code data-protected=false}) and
 * unused until an operator decides otherwise.
 */
@Component
@Slf4j
public class ElevenLabsTranscriptionClient implements TranscriptionProvider {

    private final SpeechToTextProperties properties;
    private final VoiceProviderProperties vendors;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public ElevenLabsTranscriptionClient(SpeechToTextProperties properties, VoiceProviderProperties vendors,
                                         ObjectMapper objectMapper) {
        this.properties = properties;
        this.vendors = vendors;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Override
    public String name() {
        return "elevenlabs";
    }

    @Override
    public String model() {
        return properties.getElevenlabsModel();
    }

    @Override
    public boolean isConfigured() {
        return !apiKey().isBlank() && !vendors.getElevenlabs().base().isBlank();
    }

    private String apiKey() {
        return vendors.keyFor(name(), properties.getProvider(), properties.getApiKey());
    }

    @Override
    public TranscriptionResult transcribe(byte[] audio, String filename, String contentType,
                                          String languageOverride, String prompt) {
        if (!isConfigured()) {
            return TranscriptionResult.ofError("stt-not-configured");
        }
        try {
            String boundary = "----orthoflow" + Long.toHexString(System.nanoTime());
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(vendors.getElevenlabs().base() + "/v1/speech-to-text"))
                    .timeout(Duration.ofMillis(properties.getFallbackTimeoutMs()))
                    .header("xi-api-key", apiKey())
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(
                            body(boundary, audio, filename, contentType, languageOverride)))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                log.warn("ElevenLabs speech-to-text returned HTTP {} — body: {}",
                        response.statusCode(), truncate(response.body()));
                return TranscriptionResult.ofError(errorTag(response.statusCode(), response.body()));
            }
            return parse(objectMapper.readTree(response.body()), languageOverride);

        } catch (HttpTimeoutException e) {
            log.warn("ElevenLabs speech-to-text timed out after {} ms", properties.getFallbackTimeoutMs());
            return TranscriptionResult.ofError("stt-timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return TranscriptionResult.ofError("stt-interrupted");
        } catch (Exception e) {
            log.warn("ElevenLabs speech-to-text call failed: {}", e.toString());
            return TranscriptionResult.ofError("stt-request-failed");
        }
    }

    /**
     * The browser's hint is not sent: the key terms are fixed clinical words, so nothing about the
     * patient can reach the vendor beside the audio itself.
     */
    private byte[] body(String boundary, byte[] audio, String filename, String contentType, String language) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        Multipart.field(body, boundary, "model_id", model());
        String code = languageCode(language);
        if (code != null) {
            Multipart.field(body, boundary, "language_code", code);
        }
        // On by default upstream: a cough or a drill would come back as words, "(bruit)".
        Multipart.field(body, boundary, "tag_audio_events", "false");
        Multipart.field(body, boundary, "timestamps_granularity", "word");
        Multipart.field(body, boundary, "temperature", "0");
        for (String term : ClinicalKeyTerms.forLanguage(language)) {
            Multipart.field(body, boundary, "keyterms", term);
        }
        String mime = GeminiTranscriptionClient.mimeType(contentType, filename);
        Multipart.part(body, boundary, "file", "utterance." + mime.substring(mime.indexOf('/') + 1), mime, audio);
        Multipart.end(body, boundary);
        return body.toByteArray();
    }

    /** The two-letter code of what the browser asked for, else the configured hint, else null to detect. */
    private String languageCode(String language) {
        String wanted = language != null && !language.isBlank() ? language : properties.getLanguage();
        if (wanted == null || wanted.isBlank()) return null;
        String code = wanted.trim().toLowerCase(Locale.ROOT).split("[-_]")[0];
        return code.matches("[a-z]{2,3}") ? code : null;
    }

    /**
     * An exhausted quota comes back as a 401, like a bad key. It is reported as an overload, so the
     * chain skips this vendor for a while instead of paying a failed round trip on every clip.
     */
    private static String errorTag(int status, String body) {
        return body != null && body.contains("quota_exceeded") ? "stt-http-429" : "stt-http-" + status;
    }

    TranscriptionResult parse(JsonNode root, String language) {
        String text = root.path("text").asText("").trim();
        Double duration = root.hasNonNull("audio_duration_secs") ? root.get("audio_duration_secs").asDouble() : null;
        if (text.isEmpty()) {
            return TranscriptionResult.ofText("", null, language, duration, model());
        }
        // Speech drowned in noise comes back as a fluent sentence nobody said, at a low
        // log-probability. Dropping it is safe: the dentist hears nothing and repeats.
        double sum = 0;
        int words = 0;
        for (JsonNode word : root.path("words")) {
            if ("word".equals(word.path("type").asText()) && word.hasNonNull("logprob")) {
                sum += word.get("logprob").asDouble();
                words++;
            }
        }
        if (words > 0 && sum / words < properties.getElevenlabsMinLogprob()) {
            log.info("ElevenLabs transcript dropped at mean log-probability {} (floor {})",
                    String.format(Locale.ROOT, "%.2f", sum / words), properties.getElevenlabsMinLogprob());
            return TranscriptionResult.ofText("", null, language, duration, model());
        }
        return TranscriptionResult.ofText(text, null, language, duration, model());
    }

    private static String truncate(String s) {
        if (s == null) return "";
        return s.length() <= 300 ? s : s.substring(0, 300) + "…";
    }
}
