package com.example.demo.common;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Encodes and decodes opaque keyset pagination cursors representing a {@code (createdAt, id)}
 * boundary as URL-safe unpadded Base64.
 */
public final class CursorCodec {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private CursorCodec() {
    }

    public record Cursor(Instant createdAt, UUID id) {
    }

    public static String encode(Instant createdAt, UUID id) {
        if (createdAt == null || id == null) {
            return null;
        }
        String raw = createdAt + "|" + id;
        return ENCODER.encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static Cursor decode(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            String decoded = new String(DECODER.decode(token.trim()), StandardCharsets.UTF_8);
            int sep = decoded.indexOf('|');
            if (sep <= 0 || sep >= decoded.length() - 1) {
                throw new IllegalArgumentException("Invalid pagination cursor");
            }
            Instant createdAt = Instant.parse(decoded.substring(0, sep));
            UUID id = UUID.fromString(decoded.substring(sep + 1));
            return new Cursor(createdAt, id);
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException ex) {
            throw new IllegalArgumentException("Invalid pagination cursor", ex);
        }
    }
}
