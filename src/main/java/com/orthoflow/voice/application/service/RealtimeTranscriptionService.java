package com.orthoflow.voice.application.service;

import com.orthoflow.voice.application.dto.RealtimeTokenResponse;
import com.orthoflow.voice.infrastructure.stt.ElevenLabsRealtimeTokens;
import com.orthoflow.voice.infrastructure.stt.SpeechToTextProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Lets the browser show words while they are being said. Display only; see {@link SpeechToTextProperties#isLiveText()}. */
@Service
@RequiredArgsConstructor
public class RealtimeTranscriptionService {

    private final SpeechToTextProperties properties;
    private final ElevenLabsRealtimeTokens tokens;

    public boolean available() {
        return properties.isEnabled() && properties.isLiveText() && tokens.isConfigured();
    }

    public RealtimeTokenResponse open(String language) {
        return available() ? tokens.open(language) : RealtimeTokenResponse.unavailable("live-text-off");
    }
}
