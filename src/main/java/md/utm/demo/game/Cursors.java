package md.utm.demo.game;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.stream.Collectors.joining;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import md.utm.demo.common.InvalidCursorException;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Turns DynamoDB's LastEvaluatedKey into an opaque, URL-safe cursor and back.
 * All key attributes of the indexes are strings, so the key is written as
 * {@code name=value&name=value}, then base64url-encoded.
 */
final class Cursors {

    private Cursors() {
    }

    static String encode(Map<String, AttributeValue> lastEvaluatedKey) {
        String raw = lastEvaluatedKey.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue().s()))
                .collect(joining("&"));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(UTF_8));
    }

    /**
     * @param expectedKeys   the key attributes of the index being queried
     * @param partitionAttr  the index's partition key attribute
     * @param partitionValue the partition being queried; a cursor from another
     *                       genre is rejected instead of silently misbehaving
     */
    static Map<String, AttributeValue> decode(String cursor, Set<String> expectedKeys,
                                              String partitionAttr, String partitionValue) {
        Map<String, AttributeValue> key = new HashMap<>();
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), UTF_8);
            for (String pair : raw.split("&")) {
                String[] kv = pair.split("=", 2);
                if (kv.length != 2) {
                    throw new InvalidCursorException();
                }
                key.put(URLDecoder.decode(kv[0], UTF_8), AttributeValue.fromS(URLDecoder.decode(kv[1], UTF_8)));
            }
        } catch (IllegalArgumentException e) {
            throw new InvalidCursorException();
        }
        if (!key.keySet().equals(expectedKeys)
                || !partitionValue.equals(key.get(partitionAttr).s())) {
            throw new InvalidCursorException();
        }
        return key;
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, UTF_8);
    }
}
