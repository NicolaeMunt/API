package md.utm.demo;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * DynamoDB Local for tests, started once per test context. The app is
 * pointed at it and creates the table on startup, likeye deploy/local does.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    private static final int PORT = 8000;

    @Bean
    GenericContainer<?> dynamoDbLocal() {
        return new GenericContainer<>(DockerImageName.parse("amazon/dynamodb-local:3.3.2"))
                .withCommand("-jar", "DynamoDBLocal.jar", "-inMemory", "-sharedDb")
                .withExposedPorts(PORT);
    }

    @Bean
    DynamicPropertyRegistrar dynamoDbProperties(GenericContainer<?> dynamoDbLocal) {
        return registry -> {
            registry.add("app.dynamodb.endpoint",
                    () -> "http://" + dynamoDbLocal.getHost() + ":" + dynamoDbLocal.getMappedPort(PORT));
            registry.add("app.dynamodb.create-table", () -> "true");
        };
    }
}
