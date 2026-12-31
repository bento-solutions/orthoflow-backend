package com.orthoflow.voice.infrastructure.stt;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orthoflow.voice.application.dto.RealtimeTokenResponse;
import com.orthoflow.voice.infrastructure.provider.VoiceProviderProperties;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What is sent to ElevenLabs, over a real socket, and what is made of its answers. */
class ElevenLabsTranscriptionClientTest {

    private final AtomicReference<String> sentBody = new AtomicReference<>();
    private final AtomicReference<String> sentKey = new AtomicReference<>();
    private final AtomicReference<String> sentPath = new AtomicReference<>();
    private HttpServer server;
    private int status = 200;
    private String answer = answer("Dent 16, carie.", -0.02);

    private SpeechToTextProperties properties;
    private VoiceProviderProperties vendors;
    private ElevenLabsTranscriptionClient client;

    private static String answer(String text, double logprob) {
        return "{\"language_code\":\"fra\",\"text\":\"" + text + "\",\"audio_duration_secs\":2.5,\"words\":["
                + "{\"text\":\"a\",\"type\":\"word\",\"logprob\":" + logprob + "},"
                + "{\"text\":\" \",\"type\":\"spacing\",\"logprob\":-9},"
                + "{\"text\":\"b\",\"type\":\"word\",\"logprob\":" + logprob + "}]}";
    }

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            sentBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            sentKey.set(exchange.getRequestHeaders().getFirst("xi-api-key"));
            sentPath.set(exchange.getRequestURI().toString());
            byte[] out = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();

        properties = new SpeechToTextProperties();
        vendors = new VoiceProviderProperties();
        vendors.getElevenlabs().setApiKey("el-key");
        vendors.getElevenlabs().setDataProtected(true);
        vendors.getElevenlabs().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        client = new ElevenLabsTranscriptionClient(properties, vendors, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private TranscriptionResult send(String language) {
        return client.transcribe("RIFFdata".getBytes(StandardCharsets.UTF_8), "utterance.wav", "audio/wav",
                language, "Calypso; patient Karim Benali; dent 16");
    }

    private static String field(String name, String value) {
        return "name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
    }

    @Test
    void aClipIsSentAsScribeExpectsIt() {
        TranscriptionResult result = send("fr");

        assertThat(result.error()).isNull();
        assertThat(result.text()).isEqualTo("Dent 16, carie.");
        assertThat(result.durationSeconds()).isEqualTo(2.5);
        assertThat(result.model()).isEqualTo("scribe_v3");
        assertThat(sentPath.get()).isEqualTo("/v1/speech-to-text");
        assertThat(sentKey.get()).isEqualTo("el-key");
        assertThat(sentBody.get())
                .contains(field("model_id", "scribe_v3"), field("language_code", "fr"),
                        field("tag_audio_events", "false"), field("keyterms", "mésio-occlusale"))
                .contains("name=\"file\"; filename=\"utterance.wav\"\r\nContent-Type: audio/wav\r\n\r\nRIFFdata\r\n");
    }

    @Test
    void nothingAboutThePatientIsSentBesideTheAudio() {
        send("fr");

        assertThat(sentBody.get()).doesNotContain("Karim").doesNotContain("Benali");
    }

    @Test
    void englishDictationGetsEnglishTermsAndNoLanguageMeansDetection() {
        send("en");
        assertThat(sentBody.get()).contains(field("language_code", "en"), field("keyterms", "recurrent caries"))
                .doesNotContain("carie récurrente");

        send(null);
        assertThat(sentBody.get()).doesNotContain("language_code").contains("carie récurrente");

        properties.setLanguage("fr-MA");
        send("");
        assertThat(sentBody.get()).contains(field("language_code", "fr"));
    }

    @Test
    void aRequestToTheAssistantIsHeardInWhicheverLanguageItIsSpoken() {
        properties.setLanguage("fr");
        send(TranscriptionProvider.ANY_LANGUAGE);

        assertThat(sentBody.get()).doesNotContain("language_code").doesNotContain("carie récurrente")
                .contains(field("keyterms", "devis"), field("keyterms", "الدوسي"));
    }

    @Test
    void aFluentSentenceHeardInNoiseIsDroppedAndQuietSpeechIsKept() {
        answer = answer("Bonjour, madame, monsieur.", -1.25);
        TranscriptionResult noise = send("fr");
        assertThat(noise.error()).isNull();
        assertThat(noise.text()).isEmpty();

        // The worst usable answer of the benchmark.
        answer = answer("Dent 16, carie.", -0.36);
        assertThat(send("fr").text()).isEqualTo("Dent 16, carie.");
    }

    @Test
    void silenceIsAnEmptyTranscriptNotAnError() {
        answer = "{\"language_code\":\"fra\",\"text\":\"\",\"words\":[]}";
        TranscriptionResult result = send("fr");

        assertThat(result.error()).isNull();
        assertThat(result.text()).isEmpty();
    }

    @Test
    void anExhaustedQuotaCoolsTheVendorDownAndABadKeyIsReportedAsSuch() {
        status = 401;
        answer = "{\"detail\":{\"status\":\"quota_exceeded\",\"message\":\"…\"}}";
        assertThat(send("fr").error()).isEqualTo("stt-http-429");

        answer = "{\"detail\":{\"status\":\"missing_permissions\"}}";
        assertThat(send("fr").error()).isEqualTo("stt-http-401");
    }

    @Test
    void anUnattestedVendorIsNeverCalled() {
        vendors.getElevenlabs().setDataProtected(false);

        assertThat(client.isConfigured()).isFalse();
        assertThat(send("fr").error()).isEqualTo("stt-not-configured");
        assertThat(sentBody.get()).isNull();

        vendors.getElevenlabs().setDataProtected(true);
        vendors.setAllowedRegions(List.of("EU"));
        vendors.getElevenlabs().setRegion("US");
        assertThat(client.isConfigured()).isFalse();
    }

    @Test
    void aWholeRecordingIsAskedForWithItsVoicesAndReadWordByWord() {
        answer = "{\"language_code\":\"fra\",\"text\":\"Dent 16\",\"words\":["
                + "{\"text\":\"Dent\",\"start\":0.5,\"end\":0.8,\"type\":\"word\",\"speaker_id\":\"speaker_0\",\"logprob\":-3},"
                + "{\"text\":\" \",\"start\":0.8,\"end\":0.9,\"type\":\"spacing\",\"speaker_id\":\"speaker_0\"},"
                + "{\"text\":\"16\",\"start\":0.9,\"end\":1.4,\"type\":\"word\",\"speaker_id\":\"speaker_0\"}]}";

        RecordingTranscript heard = client.transcribeRecording("RIFFdata".getBytes(StandardCharsets.UTF_8),
                "consultation.webm", "audio/webm", "fr-MA", "scribe_v3", 5000);

        assertThat(heard.error()).isNull();
        assertThat(heard.words()).containsExactly(new RecordingTranscript.Word("Dent", 0.5, 0.8, "speaker_0"),
                new RecordingTranscript.Word("16", 0.9, 1.4, "speaker_0"));
        assertThat(sentBody.get()).contains(field("diarize", "true"), field("model_id", "scribe_v3"), field("language_code", "fr"));
        send("fr");
        assertThat(sentBody.get()).as("a clip has one voice").doesNotContain("diarize");
    }

    @Test
    void aLiveStreamGetsASingleUseTokenAndNeverTheKey() {
        answer = "{\"token\":\"sutkn_1\"}";
        RealtimeTokenResponse open = new ElevenLabsRealtimeTokens(properties, vendors, client, new ObjectMapper()).open("fr");

        assertThat(open.available()).isTrue();
        assertThat(open.token()).isEqualTo("sutkn_1");
        assertThat(open.url()).startsWith("ws://127.0.0.1").endsWith("/v1/speech-to-text/realtime");
        assertThat(open.model()).isEqualTo("scribe_v3_live");
        assertThat(open.keyterms()).contains("mésio-occlusale");
        assertThat(open.toString()).doesNotContain("el-key");
        assertThat(sentPath.get()).isEqualTo("/v1/single-use-token/realtime_scribe?max_session_duration_seconds=1800");

        status = 401;
        answer = "{\"detail\":{\"status\":\"quota_exceeded\"}}";
        RealtimeTokenResponse refused = new ElevenLabsRealtimeTokens(properties, vendors, client, new ObjectMapper()).open("fr");
        assertThat(refused.available()).isFalse();
        assertThat(refused.error()).isEqualTo("live-text-http-401");
    }

    @Test
    void theSharedKeyTermsRespectTheVendorsLimits() {
        assertThat(ClinicalKeyTerms.FRENCH).hasSizeLessThanOrEqualTo(100);
        assertThat(ClinicalKeyTerms.ENGLISH).hasSizeLessThanOrEqualTo(100);
        assertThat(Stream.of(ClinicalKeyTerms.FRENCH, ClinicalKeyTerms.ENGLISH, ClinicalKeyTerms.REQUESTS).flatMap(java.util.List::stream))
                .allSatisfy(term -> {
                    assertThat(term).hasSizeLessThanOrEqualTo(50).doesNotContainPattern("[<>{}\\[\\]\\\\]");
                    assertThat(term.split("[\\s-]+")).hasSizeLessThanOrEqualTo(5);
                });
    }
}
