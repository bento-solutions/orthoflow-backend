package com.orthoflow.assistant.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.orthoflow.assistant.application.AssistantException;
import com.orthoflow.assistant.application.AssistantException.Code;
import com.orthoflow.assistant.application.AssistantModel;
import com.orthoflow.assistant.application.AssistantProperties;
import com.orthoflow.voice.infrastructure.provider.VoiceProviderProperties;
import com.orthoflow.voice.infrastructure.provider.VoiceProviderProperties.Vendor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * The assistant's model over the OpenAI chat-completions format, with tools. Raw {@link HttpClient}
 * like the voice pipeline's clients: changing vendor stays a matter of configuration. The key never
 * leaves the server.
 */
@Slf4j
@Component
public class ChatCompletionsAssistantModel implements AssistantModel {

    private static final long[] RETRY_AFTER_MS = {800, 2500};

    private final AssistantProperties props;
    private final VoiceProviderProperties vendors;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    public ChatCompletionsAssistantModel(AssistantProperties props, VoiceProviderProperties vendors, ObjectMapper json) {
        this.props = props;
        this.vendors = vendors;
        this.json = json;
    }

    @Override
    public boolean configured() {
        return usable(vendors.vendor(props.getProvider()));
    }

    @Override
    public String modelName() {
        return props.getModel();
    }

    @Override
    public JsonNode complete(ArrayNode messages, ArrayNode tools) {
        ObjectNode body = json.createObjectNode();
        body.put("model", props.getModel());
        body.set("messages", messages);
        if (tools != null && !tools.isEmpty()) {
            body.set("tools", tools);
        }
        String effort = props.getReasoningEffort() == null ? "" : props.getReasoningEffort().trim().toLowerCase(Locale.ROOT);
        if (effort.equals("off")) {
            body.putObject("thinking").put("type", "disabled");
        } else if (!effort.isEmpty()) {
            body.put("reasoning_effort", effort);
        }
        body.put("max_tokens", props.getMaxTokens());
        return post(vendors.vendor(props.getProvider()), body);
    }

    @Override
    public boolean readsPictures() {
        return usable(vendors.vendor(props.getVisionProvider()));
    }

    @Override
    public JsonNode transcribe(String instructions, List<String> pages) {
        ObjectNode body = json.createObjectNode();
        body.put("model", props.getVisionModel());
        body.put("max_tokens", 16_000);
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", instructions);
        ArrayNode content = messages.addObject().put("role", "user").putArray("content");
        content.addObject().put("type", "text").put("text", "Transcribe this document.");
        for (String page : pages) {
            content.addObject().put("type", "image_url").putObject("image_url").put("url", page);
        }
        return post(vendors.vendor(props.getVisionProvider()), body);
    }

    private static boolean usable(Vendor vendor) {
        return vendor != null && vendor.hasKey();
    }

    private JsonNode post(Vendor vendor, ObjectNode body) {
        if (!usable(vendor)) {
            throw new AssistantException(Code.NOT_SET_UP, "The assistant is not set up on this server");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(vendor.chatBase() + "/chat/completions"))
                    .timeout(Duration.ofSeconds(props.getTimeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + vendor.getApiKey().trim())
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            // A vendor that is overloaded for a moment; the call changes nothing, so it is safe to repeat.
            for (long wait : RETRY_AFTER_MS) {
                if (response.statusCode() != 429 && response.statusCode() < 500) {
                    break;
                }
                Thread.sleep(wait);
                response = http.send(request, HttpResponse.BodyHandlers.ofString());
            }
            if (response.statusCode() / 100 != 2) {
                // The body can echo the request, so it stays in the log at debug and out of the answer.
                log.warn("Assistant model {} answered HTTP {}", body.path("model").asText(), response.statusCode());
                log.debug("Assistant model error: {}", response.body());
                throw new AssistantException(Code.MODEL_FAILED, "The AI service answered " + response.statusCode());
            }
            return json.readTree(response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssistantException(Code.STOPPED, "Stopped", e);
        } catch (IOException e) {
            throw new AssistantException(Code.MODEL_FAILED, "The AI service could not be reached", e);
        }
    }
}
