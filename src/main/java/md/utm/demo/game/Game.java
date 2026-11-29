package md.utm.demo.game;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * A game as stored in DynamoDB. Immutable: every change returns a new copy
 * with {@code version} incremented, which the repository uses for optimistic
 * locking.
 */
public record Game(
        String id,
        String title,
        String developer,
        Genre genre,
        int releaseYear,
        Instant createdAt,
        Instant updatedAt,
        Instant deletedAt,
        long version) {

    public static Game newGame(String title, String developer, Genre genre, int releaseYear) {
        Instant now = now();
        return new Game(UUID.randomUUID().toString(), title, developer, genre, releaseYear,
                now, now, null, 1);
    }

    public Game withDetails(String title, String developer, Genre genre, int releaseYear) {
        return new Game(id, title, developer, genre, releaseYear,
                createdAt, now(), null, version + 1);
    }

    public Game softDeleted() {
        Instant now = now();
        return new Game(id, title, developer, genre, releaseYear,
                createdAt, now, now, version + 1);
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    /** Microsecond precision, so the value survives the round trip through DynamoDB exactly. */
    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
