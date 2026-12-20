package com.orthoflow.voice.infrastructure.tts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orthoflow.voice.infrastructure.provider.VoiceProviderProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/** ElevenLabs text-to-speech: one sentence in, one small MP3 out. */
@Component
@RequiredArgsConstructor
@Slf4j
public class ElevenLabsSpeechClient {

    private final TextToSpeechProperties properties;
    private final VoiceProviderProperties vendors;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public boolean isConfigured() {
        return vendors.getElevenlabs().hasKey();
    }

    /** @param language two-letter code, so that « seize » is read in French whatever the voice */
    public Optional<byte[]> speak(String text, String language, String voice) {
        if (!isConfigured()) return Optional.empty();
        try {
            String body = objectMapper.writeValueAsString(Map.of(
                    "text", text, "model_id", properties.getModel(), "language_code", language));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(vendors.getElevenlabs().base() + "/v1/text-to-speech/" + voice + "?output_format=mp3_22050_32"))
                    .timeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .header("xi-api-key", vendors.getElevenlabs().getApiKey().trim())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() / 100 != 2 || response.body().length == 0) {
                log.warn("ElevenLabs text-to-speech returned HTTP {}; the computer's voice answers instead", response.statusCode());
                return Optional.empty();
            }
            return Optional.of(response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            log.warn("ElevenLabs text-to-speech failed: {}", e.toString());
            return Optional.empty();
        }
    }
}
