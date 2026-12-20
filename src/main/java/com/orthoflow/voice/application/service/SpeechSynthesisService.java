package com.orthoflow.voice.application.service;

import com.orthoflow.voice.application.dto.SpeakRequest;
import com.orthoflow.voice.application.dto.SpeechVoice;
import com.orthoflow.voice.infrastructure.tts.ElevenLabsSpeechClient;
import com.orthoflow.voice.infrastructure.tts.TextToSpeechProperties;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Speaks the app's short answers. An empty answer is not an error: the browser then says the sentence
 * with the computer's own voice, as it does with this off.
 */
@Service
public class SpeechSynthesisService {

    /**
     * « Noté. », « Quelle dent ? », « Dent 16 : carie. » come back all day, so the latest are kept. In
     * memory only, about 10 KB each: nothing said about a patient is written to disk.
     */
    static final int CACHED = 300;

    private final TextToSpeechProperties properties;
    private final ElevenLabsSpeechClient client;
    private final Map<String, byte[]> cache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
            return size() > CACHED;
        }
    };

    public SpeechSynthesisService(TextToSpeechProperties properties, ElevenLabsSpeechClient client) {
        this.properties = properties;
        this.client = client;
    }

    public List<SpeechVoice> voices() {
        return properties.isEnabled() && client.isConfigured() ? properties.voiceList() : List.of();
    }

    public Optional<byte[]> speak(SpeakRequest request) {
        List<SpeechVoice> voices = voices();
        if (voices.isEmpty()) return Optional.empty();
        String voice = voices.stream().map(SpeechVoice::id).filter(id -> id.equals(request.voice()))
                .findFirst().orElse(voices.get(0).id());
        String language = request.language() == null || request.language().isBlank() ? "fr"
                : request.language().trim().toLowerCase(Locale.ROOT).split("[-_]")[0];
        String key = voice + "|" + language + "|" + request.text().trim();
        synchronized (cache) {
            byte[] known = cache.get(key);
            if (known != null) return Optional.of(known);
        }
        Optional<byte[]> audio = client.speak(request.text().trim(), language, voice);
        audio.ifPresent(bytes -> {
            synchronized (cache) {
                cache.put(key, bytes);
            }
        });
        return audio;
    }
}
