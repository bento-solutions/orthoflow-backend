package com.orthoflow.assistant.application;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

/**
 * The application's own HTTP API, called as the person who asked. Every tool goes through it, so
 * the URL matrix, the permission checks, validation, the clinic scoping and the audit trail apply
 * exactly as they do to the same person clicking in the app: the assistant can never do more.
 */
public interface AssistantApi {

    /**
     * @param token the caller's own bearer token, held for the length of the request and never stored
     */
    Reply send(String token, String method, String path, Map<String, String> query, JsonNode body);

    /** Sends a file to an upload endpoint. */
    Reply upload(String token, String path, Map<String, String> fields, Download file);

    /** @throws AssistantException when the file cannot be read by this person */
    Download download(String token, String path, long maxBytes);

    /**
     * @param body  the JSON answer, or a null node
     * @param error why it was refused, in the API's own words; null when it succeeded
     */
    record Reply(int status, JsonNode body, String error) {
        public boolean ok() {
            return error == null;
        }
    }

    record Download(String name, String contentType, byte[] bytes) {
    }
}
