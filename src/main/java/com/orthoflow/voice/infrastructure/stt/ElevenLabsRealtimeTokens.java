package com.orthoflow.voice.infrastructure.stt;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orthoflow.voice.application.dto.RealtimeTokenResponse;
import com.orthoflow.voice.infrastructure.provider.VoiceProviderProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Asks ElevenLabs for the single-use token with which a browser opens one live transcription stream. */
@Component
@Slf4j
public class ElevenLabsRealtimeTokens {

    private final SpeechToTextProperties properties;
    private final VoiceProviderProperties vendors;
    private final ElevenLabsTranscriptionClient client;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public ElevenLabsRealtimeTokens(SpeechToTextProperties properties, VoiceProviderProperties vendors,
                                    ElevenLabsTranscriptionClient client, ObjectMapper objectMapper) {
        this.properties = properties;
        this.vendors = vendors;
        this.client = client;
        this.objectMapper = objectMapper;
    }

    public boolean isConfigured() {
        return client.isConfigured();
    }

    public RealtimeTokenResponse open(String language) {
        String base = vendors.getElevenlabs().base();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/v1/single-use-token/realtime_scribe?max_session_duration_seconds="
                            + properties.getLiveMaxSessionSeconds()))
                    .timeout(Duration.ofSeconds(5))
                    .header("xi-api-key", vendors.keyFor("elevenlabs", properties.getProvider(), properties.getApiKey()))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            String token = response.statusCode() / 100 == 2
                    ? objectMapper.readTree(response.body()).path("token").asText("") : "";
            if (token.isBlank()) {
                // The body of a refusal names the missing permission or the exhausted quota; a token is never logged.
                log.warn("ElevenLabs refused a live transcription token: HTTP {}", response.statusCode());
                return RealtimeTokenResponse.unavailable("live-text-http-" + response.statusCode());
            }
            return new RealtimeTokenResponse(true, null, token, base.replaceFirst("^http", "ws") + "/v1/speech-to-text/realtime",
                    properties.getElevenlabsLiveModel(), client.languageCode(language), ClinicalKeyTerms.forLanguage(language));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return RealtimeTokenResponse.unavailable("live-text-interrupted");
        } catch (Exception e) {
            log.warn("No live transcription token: {}", e.toString());
            return RealtimeTokenResponse.unavailable("live-text-request-failed");
        }
    }
}
