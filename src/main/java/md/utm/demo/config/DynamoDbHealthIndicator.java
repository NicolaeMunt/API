package md.utm.demo.config;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TableDescription;

/**
 * Shows up as "dynamodb" in /actuator/health. Not part of the liveness group,
 * so a DynamoDB outage doesn't make ECS restart healthy containers.
 */
@Component("dynamodb")
class DynamoDbHealthIndicator implements HealthIndicator {

    private final DynamoDbClient dynamo;
    private final String table;

    DynamoDbHealthIndicator(DynamoDbClient dynamo, DynamoDbProperties properties) {
        this.dynamo = dynamo;
        this.table = properties.table();
    }

    @Override
    public Health health() {
        try {
            TableDescription t = dynamo.describeTable(b -> b.tableName(table)).table();
            return Health.up()
                    .withDetail("table", t.tableName())
                    .withDetail("status", t.tableStatusAsString())
                    .build();
        } catch (RuntimeException e) {
            return Health.down(e).withDetail("table", table).build();
        }
    }
}
