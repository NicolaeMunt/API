package md.utm.demo.config;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;


@ConfigurationProperties("app.dynamodb")
public record DynamoDbProperties(
        @DefaultValue("gamevault-games") String table,
        @DefaultValue("eu-north-1") String region,
        URI endpoint,
        @DefaultValue("false") boolean createTable) {
}
