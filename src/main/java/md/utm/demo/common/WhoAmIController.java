package md.utm.demo.common;

import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import md.utm.demo.config.DynamoDbProperties;

@RestController
public class WhoAmIController {

    private final String instanceId;
    private final String warehouse;
    private final String table;

    public WhoAmIController(@Value("${app.instance-id:unknown}") String instanceId,
                            @Value("${app.warehouse:unknown}") String warehouse,
                            DynamoDbProperties dynamoDb) {
        this.instanceId = instanceId;
        this.warehouse = warehouse;
        this.table = dynamoDb.table();
    }

    @GetMapping("/whoami")
    public Map<String, String> whoAmI() {
        return Map.of(
                "instanceId", instanceId,
                "warehouse", warehouse,
                "table", table);
    }
}
