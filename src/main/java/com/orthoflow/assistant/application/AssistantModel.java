package com.orthoflow.assistant.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;

/**
 * One call to the model behind the assistant, in the chat-completions format: the conversation so
 * far and the tools it may call go in, the completion (with {@code choices} and {@code usage})
 * comes out. An interface so tests can script the model.
 */
public interface AssistantModel {

    /** A key is configured and its vendor may receive patient data. */
    boolean configured();

    String modelName();

    /** @throws AssistantException with {@code MODEL_FAILED} when the vendor cannot be reached or refuses the request */
    JsonNode complete(ArrayNode messages, ArrayNode tools);

    /** Whether pictures and scans can be read. */
    boolean readsPictures();

    /**
     * Transcribes the pages of a picture or a scan.
     *
     * @param pages each page as a {@code data:image/...;base64,} URI
     */
    JsonNode transcribe(String instructions, java.util.List<String> pages);
}
