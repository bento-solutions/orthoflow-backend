package com.orthoflow.voice.infrastructure.stt;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Writes the {@code multipart/form-data} bodies the recognisers take. */
final class Multipart {

    private Multipart() {}

    /** One part; {@code filename} and {@code contentType} may be null. */
    static void part(ByteArrayOutputStream out, String boundary, String name, String filename,
                     String contentType, byte[] content) {
        StringBuilder header = new StringBuilder("--").append(boundary).append("\r\n")
                .append("Content-Disposition: form-data; name=\"").append(name).append('"');
        if (filename != null) {
            header.append("; filename=\"").append(filename).append('"');
        }
        if (contentType != null) {
            header.append("\r\nContent-Type: ").append(contentType);
        }
        header.append("\r\n\r\n");
        out.writeBytes(header.toString().getBytes(StandardCharsets.UTF_8));
        out.writeBytes(content);
        out.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    /** A plain text field. */
    static void field(ByteArrayOutputStream out, String boundary, String name, String value) {
        part(out, boundary, name, null, null, value.getBytes(StandardCharsets.UTF_8));
    }

    static void end(ByteArrayOutputStream out, String boundary) {
        out.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
    }
}
