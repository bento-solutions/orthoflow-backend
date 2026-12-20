package com.orthoflow.voice.infrastructure.tts;

import com.orthoflow.voice.application.dto.SpeechVoice;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * The app's own voice for its short answers. Off by default: the computer reads them. The vendor key
 * and its attestation are the ones under {@code orthoflow.voice.providers.elevenlabs}.
 */
@Component
@ConfigurationProperties(prefix = "orthoflow.voice.tts")
@Getter
@Setter
public class TextToSpeechProperties {

    private boolean enabled = false;

    /** The fastest of the vendor's models: the doctor is waiting for the answer. */
    private String model = "eleven_flash_v2_5";

    /** {@code id:name}, the first being the default. */
    private List<String> voices = new ArrayList<>(List.of("JBFqnCBsd6RMkjVDRZzb:George"));

    private int timeoutMs = 4000;

    public List<SpeechVoice> voiceList() {
        return voices.stream().map(String::trim).filter(v -> !v.isEmpty()).map(v -> {
            int colon = v.indexOf(':');
            return colon < 0 ? new SpeechVoice(v, v) : new SpeechVoice(v.substring(0, colon).trim(), v.substring(colon + 1).trim());
        }).filter(v -> v.id().matches("[A-Za-z0-9]{8,40}")).toList();
    }
}
