package md.utm.demo.config;

import static md.utm.demo.game.GameTable.GSI_ALL;
import static md.utm.demo.game.GameTable.GSI_GENRE;
import static md.utm.demo.game.GameTable.GSI_SK;
import static md.utm.demo.game.GameTable.INDEX_ALL;
import static md.utm.demo.game.GameTable.INDEX_GENRE;
import static md.utm.demo.game.GameTable.PK;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndex;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.Projection;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ResourceNotFoundException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

/**
 * Creates the games table on startup when {@code app.dynamodb.create-table=true}
 * (DynamoDB Local and tests). Runs before the web server accepts requests.
 * On AWS the table is owned by Terraform and this does nothing.
 * The schema must match docs/dynamodb-design.md and the Terraform definition.
 */
@Component
class DynamoDbTableInitializer implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(DynamoDbTableInitializer.class);

    private final DynamoDbClient dynamo;
    private final DynamoDbProperties properties;

    DynamoDbTableInitializer(DynamoDbClient dynamo, DynamoDbProperties properties) {
        this.dynamo = dynamo;
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        if (!properties.createTable()) {
            return;
        }
        String table = properties.table();
        try {
            dynamo.describeTable(b -> b.tableName(table));
            log.info("DynamoDB table {} already exists", table);
            return;
        } catch (ResourceNotFoundException e) {
            // fall through and create it
        }

        log.info("creating DynamoDB table {}", table);
        try {
            dynamo.createTable(b -> b
                    .tableName(table)
                    .billingMode(BillingMode.PAY_PER_REQUEST)
                    .attributeDefinitions(
                            attr(PK), attr(GSI_ALL), attr(GSI_GENRE), attr(GSI_SK))
                    .keySchema(key(PK, KeyType.HASH))
                    .globalSecondaryIndexes(
                            index(INDEX_ALL, GSI_ALL),
                            index(INDEX_GENRE, GSI_GENRE)));
        } catch (ResourceInUseException e) {
            // another instance created it at the same moment
        }
        dynamo.waiter().waitUntilTableExists(b -> b.tableName(table));
    }

    private static AttributeDefinition attr(String name) {
        return AttributeDefinition.builder()
                .attributeName(name).attributeType(ScalarAttributeType.S).build();
    }

    private static KeySchemaElement key(String name, KeyType type) {
        return KeySchemaElement.builder().attributeName(name).keyType(type).build();
    }

    private static GlobalSecondaryIndex index(String name, String partitionKey) {
        return GlobalSecondaryIndex.builder()
                .indexName(name)
                .keySchema(key(partitionKey, KeyType.HASH), key(GSI_SK, KeyType.RANGE))
                .projection(Projection.builder().projectionType(ProjectionType.ALL).build())
                .build();
    }
}
