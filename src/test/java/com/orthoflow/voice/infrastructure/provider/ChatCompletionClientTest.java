package com.orthoflow.voice.infrastructure.provider;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What goes on the wire for a reasoning setting, and what a cut answer becomes. */
class ChatCompletionClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicReference<JsonNode> received = new AtomicReference<>();
    private final AtomicReference<String> reply = new AtomicReference<>();
    private HttpServer server;
    private String base;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            received.set(mapper.readTree(exchange.getRequestBody()));
            byte[] body = reply.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static String answer(String content, String finish) {
        return "{\"choices\":[{\"message\":{\"content\":" + "\"" + content.replace("\"", "\\\"") + "\""
                + "},\"finish_reason\":\"" + finish + "\"}]}";
    }

    private ChatCompletionClient.Result call(String effort, boolean json) {
        return new ChatCompletionClient(mapper).complete(new ChatCompletionClient.Request(
                base, "k", "deepseek-flash", "sys", "user", 100, json, 5000, effort));
    }

    @Test
    void offTurnsDeepSeekThinkingOff() {
        reply.set(answer("{}", "stop"));

        assertThat(call("off", true).succeeded()).isTrue();
        assertThat(received.get().path("thinking").path("type").asText()).isEqualTo("disabled");
        assertThat(received.get().has("reasoning_effort")).isFalse();
    }

    @Test
    void aLevelIsSentAsReasoningEffort() {
        reply.set(answer("{}", "stop"));

        call("Low", true);

        assertThat(received.get().path("reasoning_effort").asText()).isEqualTo("low");
        assertThat(received.get().has("thinking")).isFalse();
    }

    @Test
    void noSettingSendsNeither() {
        reply.set(answer("{}", "stop"));

        call(null, true);

        assertThat(received.get().has("thinking")).isFalse();
        assertThat(received.get().has("reasoning_effort")).isFalse();
    }

    @Test
    void aJsonAnswerCutAtMaxTokensIsAFailedRouteEvenWhenItParses() {
        reply.set(answer("{\"patient\":{}}", "length"));

        ChatCompletionClient.Result result = call("off", true);

        assertThat(result.succeeded()).isFalse();
        assertThat(result.error()).isEqualTo("length");
    }

    @Test
    void aCutTextAnswerIsStillReturned() {
        reply.set(answer("Résumé partiel", "length"));

        assertThat(call(null, false).text()).isEqualTo("Résumé partiel");
    }
}
