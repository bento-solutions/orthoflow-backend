package com.orthoflow.voice.application.dto;

import java.util.List;

/**
 * What the browser needs to stream the microphone to the recogniser itself. The vendor key stays
 * here: {@code token} opens one connection and is void after it.
 *
 * @param available false when live text is off or the vendor refused; {@code error} says which
 * @param url       the WebSocket address, without its query
 */
public record RealtimeTokenResponse(boolean available, String error, String token, String url, String model,
                                    String language, List<String> keyterms) {

    public static RealtimeTokenResponse unavailable(String error) {
        return new RealtimeTokenResponse(false, error, null, null, null, null, List.of());
    }
}
