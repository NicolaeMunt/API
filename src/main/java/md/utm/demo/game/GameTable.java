package md.utm.demo.game;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * The table layout from docs/dynamodb-design.md: attribute names, index
 * names, and the mapping between {@link Game} and DynamoDB items.
 */
public final class GameTable {

    public static final String PK = "pk";
    public static final String GSI_ALL = "gsi_all";
    public static final String GSI_GENRE = "gsi_genre";
    public static final String GSI_SK = "gsi_sk";
    public static final String INDEX_ALL = "all-live";
    public static final String INDEX_GENRE = "by-genre";

    /** Partition value of the all-live index: every live game shares it. */
    static final String ALL = "GAME";

    private static final String GAME_PREFIX = "GAME#";
    private static final String NAME_PREFIX = "NAME#";

    /** Fixed width, so the strings sort chronologically: 2026-11-29T10:15:30.123456Z */
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

    private GameTable() {
    }

    // ---- keys ---------------------------------------------------------------

    static Map<String, AttributeValue> gameKey(String id) {
        return Map.of(PK, s(GAME_PREFIX + id));
    }

    static Map<String, AttributeValue> markerKey(Game game) {
        return Map.of(PK, s(markerPk(game)));
    }

    /** NAME#hollow+path#moss+studio: lower-cased, URL-encoded so '#' can't collide. */
    static String markerPk(Game game) {
        return NAME_PREFIX + normalize(game.title()) + "#" + normalize(game.developer());
    }

    private static String normalize(String value) {
        return URLEncoder.encode(value.toLowerCase(Locale.ROOT), StandardCharsets.UTF_8);
    }

    // ---- items --------------------------------------------------------------

    static Map<String, AttributeValue> toItem(Game g) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(GAME_PREFIX + g.id()));
        item.put("type", s("GAME"));
        item.put("id", s(g.id()));
        item.put("title", s(g.title()));
        item.put("developer", s(g.developer()));
        item.put("genre", s(g.genre().name()));
        item.put("releaseYear", n(g.releaseYear()));
        item.put("createdAt", s(format(g.createdAt())));
        item.put("updatedAt", s(format(g.updatedAt())));
        item.put("version", n(g.version()));
        if (g.isDeleted()) {
            // no gsi_* attributes: the game drops out of both indexes
            item.put("deletedAt", s(format(g.deletedAt())));
        } else {
            item.put(GSI_ALL, s(ALL));
            item.put(GSI_GENRE, s(g.genre().name()));
            item.put(GSI_SK, s(format(g.createdAt()) + "#" + g.id()));
        }
        return item;
    }

    static Game fromItem(Map<String, AttributeValue> item) {
        return new Game(
                item.get("id").s(),
                item.get("title").s(),
                item.get("developer").s(),
                Genre.valueOf(item.get("genre").s()),
                Integer.parseInt(item.get("releaseYear").n()),
                Instant.parse(item.get("createdAt").s()),
                Instant.parse(item.get("updatedAt").s()),
                item.containsKey("deletedAt") ? Instant.parse(item.get("deletedAt").s()) : null,
                Long.parseLong(item.get("version").n()));
    }

    static Map<String, AttributeValue> markerItem(Game game) {
        return Map.of(
                PK, s(markerPk(game)),
                "type", s("NAME"),
                "gameId", s(game.id()));
    }

    // ---- helpers ------------------------------------------------------------

    static AttributeValue s(String value) {
        return AttributeValue.fromS(value);
    }

    static AttributeValue n(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }

    private static String format(Instant instant) {
        return TIMESTAMP.format(instant);
    }
}
