package com.orthoflow.voice.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orthoflow.voice.application.dto.SpeakRequest;
import com.orthoflow.voice.application.dto.SpeechVoice;
import com.orthoflow.voice.infrastructure.provider.VoiceProviderProperties;
import com.orthoflow.voice.infrastructure.tts.ElevenLabsSpeechClient;
import com.orthoflow.voice.infrastructure.tts.TextToSpeechProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The app's own voice, over a real socket: what is asked for, what is cached, and when the computer speaks instead. */
class SpeechSynthesisServiceTest {

    private final List<String> asked = new ArrayList<>();
    private final TextToSpeechProperties properties = new TextToSpeechProperties();
    private final VoiceProviderProperties vendors = new VoiceProviderProperties();
    private HttpServer server;
    private int status = 200;
    private SpeechSynthesisService service;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            asked.add(exchange.getRequestURI() + " " + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(status, 3);
            exchange.getResponseBody().write(new byte[] {'I', 'D', '3'});
            exchange.close();
        });
        server.start();
        properties.setEnabled(true);
        properties.setVoices(List.of("voiceAAAAAAAA:Ana", " voiceBBBBBBBB:Bo ", "../x:bad"));
        vendors.getElevenlabs().setApiKey("el-key");
        vendors.getElevenlabs().setDataProtected(true);
        vendors.getElevenlabs().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        service = new SpeechSynthesisService(properties, new ElevenLabsSpeechClient(properties, vendors, new ObjectMapper()));
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void anAnswerIsSpokenOnceAndThenRemembered() {
        SpeakRequest request = new SpeakRequest("Dent 16 : carie.", "fr-FR", "voiceBBBBBBBB");
        assertThat(service.speak(request)).hasValueSatisfying(audio -> assertThat(audio).startsWith('I', 'D', '3'));
        service.speak(request);

        assertThat(asked).hasSize(1);
        assertThat(asked.get(0)).startsWith("/v1/text-to-speech/voiceBBBBBBBB?output_format=mp3_22050_32")
                .contains("\"language_code\":\"fr\"", "Dent 16 : carie.");
    }

    @Test
    void onlyTheVoicesOfferedAreUsed() {
        assertThat(service.voices()).containsExactly(new SpeechVoice("voiceAAAAAAAA", "Ana"), new SpeechVoice("voiceBBBBBBBB", "Bo"));
        service.speak(new SpeakRequest("Noté.", null, "someoneElse1"));
        assertThat(asked.get(0)).startsWith("/v1/text-to-speech/voiceAAAAAAAA");
    }

    @Test
    void theComputerSpeaksWhenItIsOffRefusedOrNotAttested() {
        status = 401;
        assertThat(service.speak(new SpeakRequest("Noté.", "fr", null))).isEmpty();
        status = 200;
        assertThat(service.speak(new SpeakRequest("Noté.", "fr", null))).as("a refusal is not remembered").isPresent();

        vendors.getElevenlabs().setDataProtected(false);
        assertThat(service.voices()).isEmpty();
        vendors.getElevenlabs().setDataProtected(true);
        properties.setEnabled(false);
        assertThat(service.speak(new SpeakRequest("Noté.", "fr", null))).isEmpty();
        assertThat(asked).hasSize(2);
    }
}
