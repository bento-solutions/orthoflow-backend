package com.orthoflow.assistant.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orthoflow.assistant.application.AssistantException;
import com.orthoflow.assistant.application.AssistantProperties;
import com.orthoflow.voice.infrastructure.provider.VoiceProviderProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What the assistant does when its model's vendor is overloaded, or refuses it. */
class ChatCompletionsAssistantModelTest {

    private final ObjectMapper json = new ObjectMapper();
    private final Deque<Integer> statuses = new ArrayDeque<>();
    private final AtomicInteger asked = new AtomicInteger();
    private HttpServer vendor;
    private ChatCompletionsAssistantModel model;

    @BeforeEach
    void setUp() throws Exception {
        vendor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        vendor.createContext("/chat/completions", exchange -> {
            asked.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"Bonjour\"}}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(statuses.isEmpty() ? 200 : statuses.poll(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        vendor.start();
        VoiceProviderProperties vendors = new VoiceProviderProperties();
        vendors.setRequireDataProtection(false);
        vendors.getDeepseek().setApiKey("test");
        vendors.getDeepseek().setBaseUrl("http://127.0.0.1:" + vendor.getAddress().getPort());
        model = new ChatCompletionsAssistantModel(new AssistantProperties(), vendors, json);
    }

    @AfterEach
    void tearDown() {
        vendor.stop(0);
    }

    @Test
    void aMomentaryOverloadIsWaitedOut() {
        statuses.add(503);
        assertThat(model.complete(json.createArrayNode(), json.createArrayNode())
                .at("/choices/0/message/content").asText()).isEqualTo("Bonjour");
        assertThat(asked).hasValue(2);
    }

    @Test
    void itGivesUpAfterThreeTries() {
        statuses.addAll(List.of(429, 503, 500, 200));
        assertThatThrownBy(() -> model.complete(json.createArrayNode(), json.createArrayNode()))
                .isInstanceOf(AssistantException.class).hasMessageContaining("500");
        assertThat(asked).hasValue(3);
    }

    @Test
    void aRefusedKeyIsNotTriedAgain() {
        statuses.add(401);
        assertThatThrownBy(() -> model.complete(json.createArrayNode(), json.createArrayNode()))
                .isInstanceOf(AssistantException.class).hasMessageContaining("401");
        assertThat(asked).hasValue(1);
    }
}
