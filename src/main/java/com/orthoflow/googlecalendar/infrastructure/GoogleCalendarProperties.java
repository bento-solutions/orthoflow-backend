package com.orthoflow.googlecalendar.infrastructure;

import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The Google Cloud OAuth client calendars are linked with, and the key the refresh tokens are encrypted with. All from
 * the environment; with the client id, the client secret or the key missing, the feature is off and hidden.
 */
@Component
@Getter
public class GoogleCalendarProperties {

    @Value("${orthoflow.google-calendar.client-id:}")
    private String clientId;

    @Value("${orthoflow.google-calendar.client-secret:}")
    private String clientSecret;

    /** Where Google sends the person back: the account page. Must be listed on the OAuth client, character for character. */
    @Value("${orthoflow.google-calendar.redirect-uri:}")
    private String redirectUri;

    /** Any secret of 32 characters or more; changing it means everyone links their calendar again. */
    @Value("${orthoflow.google-calendar.token-key:}")
    private String tokenKey;

    @Value("${orthoflow.google-calendar.auth-url:https://accounts.google.com/o/oauth2/v2/auth}")
    private String authUrl;

    @Value("${orthoflow.google-calendar.token-url:https://oauth2.googleapis.com/token}")
    private String tokenUrl;

    @Value("${orthoflow.google-calendar.revoke-url:https://oauth2.googleapis.com/revoke}")
    private String revokeUrl;

    @Value("${orthoflow.google-calendar.api-url:https://www.googleapis.com/calendar/v3}")
    private String apiUrl;

    @Value("${app.frontend-url:http://localhost:4200}")
    private String frontendUrl;

    public boolean isConfigured() {
        return notBlank(clientId) && notBlank(clientSecret) && notBlank(redirectUri) && tokenKey != null && tokenKey.length() >= 32;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
