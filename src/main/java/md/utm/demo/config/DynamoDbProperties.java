package md.utm.demo.config;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.dynamodb.*} settings.
 *
 * @param table       table name (Terraform creates it on AWS)
 * @param region      AWS region; on ECS the AWS_REGION env var is set for you
 * @param endpoint    only for DynamoDB Local, e.g. http://localhost:8000.
 *                    When set, dummy credentials are used.
 * @param createTable create the table and its indexes on startup if missing
 *                    (local development and tests only)
 */
@ConfigurationProperties("app.dynamodb")
public record DynamoDbProperties(
        @DefaultValue("gamevault-games") String table,
        @DefaultValue("eu-central-1") String region,
        URI endpoint,
        @DefaultValue("false") boolean createTable) {
}
