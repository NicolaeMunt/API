package md.utm.demo.game;

import static md.utm.demo.game.GameTable.ALL;
import static md.utm.demo.game.GameTable.GSI_ALL;
import static md.utm.demo.game.GameTable.GSI_GENRE;
import static md.utm.demo.game.GameTable.GSI_SK;
import static md.utm.demo.game.GameTable.INDEX_ALL;
import static md.utm.demo.game.GameTable.INDEX_GENRE;
import static md.utm.demo.game.GameTable.PK;
import static md.utm.demo.game.GameTable.n;
import static md.utm.demo.game.GameTable.s;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import org.springframework.stereotype.Repository;

import md.utm.demo.common.DuplicateGameException;
import md.utm.demo.common.GameConflictException;
import md.utm.demo.config.DynamoDbProperties;
import md.utm.demo.game.dto.CursorPage;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/**
 * DynamoDB access for games, following docs/dynamodb-design.md.
 * Every write is a transaction with condition expressions, so uniqueness and
 * "don't overwrite a newer version" are enforced by DynamoDB itself.
 */
@Repository
public class GameRepository {

    private static final String LIVE_AND_UNCHANGED =
            "attribute_exists(pk) AND attribute_not_exists(deletedAt) AND #version = :version";
    private static final int MAX_ATTEMPTS = 3;

    private final DynamoDbClient dynamo;
    private final String table;

    public GameRepository(DynamoDbClient dynamo, DynamoDbProperties properties) {
        this.dynamo = dynamo;
        this.table = properties.table();
    }

    // ---- reads --------------------------------------------------------------

    /** Strongly consistent: a client always sees its own writes. */
    public Optional<Game> findLiveById(String id) {
        GetItemResponse response = dynamo.getItem(b -> b
                .tableName(table).key(GameTable.gameKey(id)).consistentRead(true));
        if (!response.hasItem() || response.item().isEmpty()) {
            return Optional.empty();
        }
        Game game = GameTable.fromItem(response.item());
        return game.isDeleted() ? Optional.empty() : Optional.of(game);
    }

    /** One page of live games, oldest first; genre == null means all genres. */
    public CursorPage<Game> findLive(Genre genre, int size, String cursor) {
        String index = genre == null ? INDEX_ALL : INDEX_GENRE;
        String partitionAttr = genre == null ? GSI_ALL : GSI_GENRE;
        String partitionValue = genre == null ? ALL : genre.name();

        QueryRequest.Builder query = QueryRequest.builder()
                .tableName(table)
                .indexName(index)
                .keyConditionExpression("#p = :p")
                .expressionAttributeNames(Map.of("#p", partitionAttr))
                .expressionAttributeValues(Map.of(":p", s(partitionValue)))
                .limit(size);
        if (cursor != null && !cursor.isBlank()) {
            query.exclusiveStartKey(Cursors.decode(
                    cursor, Set.of(PK, partitionAttr, GSI_SK), partitionAttr, partitionValue));
        }

        QueryResponse response = dynamo.query(query.build());
        List<Game> games = response.items().stream().map(GameTable::fromItem).toList();
        String next = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                ? Cursors.encode(response.lastEvaluatedKey())
                : null;
        return new CursorPage<>(games, next);
    }

    // ---- writes -------------------------------------------------------------

    /** Game + name marker in one transaction: fails if the name is taken. */
    public Game create(Game game) {
        transact(List.of(
                        putIfAbsent(GameTable.toItem(game)),
                        putIfAbsent(GameTable.markerItem(game))),
                reasons -> {
                    if (conditionFailed(reasons, 1)) {
                        throw new DuplicateGameException(game.title());
                    }
                    throw new GameConflictException(game.id());
                });
        return game;
    }

    /** {@code updated} must be {@code current.withDetails(...)}. */
    public Game update(Game current, Game updated) {
        boolean renamed = !GameTable.markerPk(current).equals(GameTable.markerPk(updated));
        List<TransactWriteItem> items = new ArrayList<>();
        items.add(putIfUnchanged(GameTable.toItem(updated), current.version()));
        if (renamed) {
            items.add(deleteMarker(current));
            items.add(putIfAbsent(GameTable.markerItem(updated)));
        }
        transact(items, reasons -> {
            if (renamed && conditionFailed(reasons, 2)) {
                throw new DuplicateGameException(updated.title());
            }
            throw new GameConflictException(current.id());
        });
        return updated;
    }

    /** Marks the game deleted (it leaves both indexes) and frees its name. */
    public void softDelete(Game current) {
        transact(List.of(
                        putIfUnchanged(GameTable.toItem(current.softDeleted()), current.version()),
                        deleteMarker(current)),
                reasons -> {
                    throw new GameConflictException(current.id());
                });
    }

    // ---- transaction helpers ----------------------------------------------

    private TransactWriteItem putIfAbsent(Map<String, AttributeValue> item) {
        return TransactWriteItem.builder().put(p -> p
                .tableName(table)
                .item(item)
                .conditionExpression("attribute_not_exists(pk)")).build();
    }

    private TransactWriteItem putIfUnchanged(Map<String, AttributeValue> item, long expectedVersion) {
        return TransactWriteItem.builder().put(p -> p
                .tableName(table)
                .item(item)
                .conditionExpression(LIVE_AND_UNCHANGED)
                .expressionAttributeNames(Map.of("#version", "version"))
                .expressionAttributeValues(Map.of(":version", n(expectedVersion)))).build();
    }

    private TransactWriteItem deleteMarker(Game owner) {
        return TransactWriteItem.builder().delete(d -> d
                .tableName(table)
                .key(GameTable.markerKey(owner))
                .conditionExpression("gameId = :id")
                .expressionAttributeValues(Map.of(":id", s(owner.id())))).build();
    }

    /**
     * Runs the transaction. A cancellation caused only by TransactionConflict
     * (another transaction touching the same items at that moment) is retried;
     * anything else is passed to {@code onCancelled}, which throws.
     */
    private void transact(List<TransactWriteItem> items,
                          Consumer<List<CancellationReason>> onCancelled) {
        for (int attempt = 1; ; attempt++) {
            try {
                dynamo.transactWriteItems(b -> b.transactItems(items));
                return;
            } catch (TransactionCanceledException e) {
                List<CancellationReason> reasons = e.cancellationReasons();
                boolean onlyConflicts = reasons.stream().noneMatch(r -> "ConditionalCheckFailed".equals(r.code()))
                        && reasons.stream().anyMatch(r -> "TransactionConflict".equals(r.code()));
                if (onlyConflicts && attempt < MAX_ATTEMPTS) {
                    backOff(attempt);
                    continue;
                }
                onCancelled.accept(reasons);
                throw e; // onCancelled always throws; this keeps the compiler happy
            }
        }
    }

    private static boolean conditionFailed(List<CancellationReason> reasons, int index) {
        return index < reasons.size() && "ConditionalCheckFailed".equals(reasons.get(index).code());
    }

    private static void backOff(int attempt) {
        try {
            Thread.sleep(20L * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
