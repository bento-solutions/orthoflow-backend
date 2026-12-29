package com.orthoflow.assistant.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.orthoflow.assistant.application.AssistantApi;
import com.orthoflow.assistant.application.AssistantException;
import com.orthoflow.assistant.application.AssistantException.Code;
import org.springframework.boot.web.servlet.context.ServletWebServerInitializedEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.ContentDisposition;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** {@link AssistantApi} over the loopback interface: the request never leaves this machine. */
@Component
public class LoopbackAssistantApi implements AssistantApi {

    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    private final ObjectMapper json;
    private final String contextPath;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private volatile int port;

    public LoopbackAssistantApi(ObjectMapper json, @Value("${server.servlet.context-path:}") String contextPath) {
        this.json = json;
        this.contextPath = contextPath.replaceAll("/+$", "");
    }

    @EventListener
    void started(ServletWebServerInitializedEvent event) {
        // A separate management server, if one is ever configured, has a namespace of its own.
        if (event.getApplicationContext().getServerNamespace() == null) {
            port = event.getWebServer().getPort();
        }
    }

    @Override
    public Reply send(String token, String method, String path, Map<String, String> query, JsonNode body) {
        HttpRequest.Builder request = request(token, path, query);
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body.toString()));
        }
        return reply(exchange(request.header("Accept", "application/json").build(), HttpResponse.BodyHandlers.ofByteArray()));
    }

    @Override
    public Reply upload(String token, String path, Map<String, String> fields, Download file) {
        String boundary = "vocaldent-" + UUID.randomUUID();
        ByteArrayOutputStream body = new ByteArrayOutputStream(file.bytes().length + 1024);
        fields.forEach((name, value) -> body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name
                + "\"\r\n\r\n" + value + "\r\n").getBytes(StandardCharsets.UTF_8)));
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + file.name().replaceAll("[\"\\r\\n\\\\]", "_") + "\"\r\nContent-Type: " + file.contentType() + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        body.writeBytes(file.bytes());
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return reply(exchange(request(token, path, Map.of()).header("Accept", "application/json")
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(), HttpResponse.BodyHandlers.ofByteArray()));
    }

    @Override
    public Download download(String token, String path, long maxBytes) {
        HttpResponse<InputStream> response = exchange(request(token, path, Map.of()).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = response.body()) {
            if (response.statusCode() / 100 != 2) {
                throw new AssistantException(Code.UNKNOWN_FILE, response.statusCode() == 403
                        ? "This person may not read that file" : "File not found");
            }
            byte[] bytes = in.readNBytes((int) maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new AssistantException(Code.BAD_REQUEST, "The file is too large to read (limit " + maxBytes / (1024 * 1024) + " MB)");
            }
            String name = response.headers().firstValue("Content-Disposition").map(ContentDisposition::parse)
                    .map(ContentDisposition::getFilename).orElse("document");
            return new Download(name, response.headers().firstValue("Content-Type").orElse("application/octet-stream"), bytes);
        } catch (IOException e) {
            throw new AssistantException(Code.FAILED, "The file could not be read", e);
        }
    }

    private HttpRequest.Builder request(String token, String path, Map<String, String> query) {
        if (port == 0) {
            throw new AssistantException(Code.FAILED, "The server is still starting");
        }
        String q = query.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).collect(Collectors.joining("&"));
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + contextPath + path + (q.isEmpty() ? "" : "?" + q)))
                .timeout(TIMEOUT).header("Authorization", "Bearer " + token);
    }

    private <T> HttpResponse<T> exchange(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return http.send(request, handler);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssistantException(Code.STOPPED, "Stopped", e);
        } catch (IOException e) {
            throw new AssistantException(Code.FAILED, "The app did not answer in time", e);
        }
    }

    private Reply reply(HttpResponse<byte[]> response) {
        JsonNode body = NullNode.getInstance();
        try {
            if (response.body().length > 0) {
                body = json.readTree(response.body());
            }
        } catch (IOException e) {
            // Not JSON: the status alone says how it went.
        }
        int status = response.statusCode();
        if (status / 100 == 2) {
            return new Reply(status, body, null);
        }
        String detail = body.path("detail").asText("");
        return new Reply(status, body, detail.isBlank() ? "the app answered " + status : detail);
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
