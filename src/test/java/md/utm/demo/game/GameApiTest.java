package md.utm.demo.game;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

import md.utm.demo.TestcontainersConfiguration;
import md.utm.demo.common.DuplicateGameException;
import md.utm.demo.config.DynamoDbProperties;
import md.utm.demo.game.dto.CreateGameRequest;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * End-to-end tests of the /api/games HTTP API against DynamoDB Local
 * (see {@link TestcontainersConfiguration}).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class GameApiTest {

    @Autowired MockMvc mvc;
    @Autowired GameService service;
    @Autowired DynamoDbClient dynamo;
    @Autowired DynamoDbProperties dynamoDbProperties;

    @BeforeEach
    void emptyTable() {
        String table = dynamoDbProperties.table();
        dynamo.scanPaginator(b -> b.tableName(table).projectionExpression("pk")).items()
                .forEach(item -> dynamo.deleteItem(b -> b.tableName(table).key(Map.of("pk", item.get("pk")))));
    }

    // ---------------------------------------------------------------- create

    @Test
    @DisplayName("POST /api/games creates a game and returns 201 with a UUID")
    void createGame() throws Exception {
        create("Hollow Path", "Moss Studio", "ADVENTURE", 2024)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id", matchesPattern("[0-9a-f-]{36}")))
                .andExpect(jsonPath("$.title").value("Hollow Path"))
                .andExpect(jsonPath("$.developer").value("Moss Studio"))
                .andExpect(jsonPath("$.genre").value("ADVENTURE"))
                .andExpect(jsonPath("$.releaseYear").value(2024));
    }

    @Test
    @DisplayName("POST with invalid fields returns 400 and writes nothing")
    void createRejectsInvalidFields() throws Exception {
        mvc.perform(post("/api/games").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title": "", "developer": "Moss Studio", "genre": null, "releaseYear": 1900}
                                """))
                .andExpect(status().isBadRequest());

        assertThat(itemCount()).isZero();
    }

    @Test
    @DisplayName("POST with an unknown genre or malformed JSON returns 400 'Invalid request body'")
    void createRejectsUnreadableBody() throws Exception {
        mvc.perform(post("/api/games").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title": "X", "developer": "Y", "genre": "PUZZLE", "releaseYear": 2020}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Invalid request body"));

        mvc.perform(post("/api/games").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON).content("{ not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Invalid request body"));
    }

    @Test
    @DisplayName("POST of an existing title+developer (any case) returns 409")
    void createRejectsDuplicate() throws Exception {
        create("Hollow Path", "Moss Studio", "ADVENTURE", 2024).andExpect(status().isCreated());

        create("HOLLOW PATH", "moss studio", "RPG", 2025)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Game already exists: HOLLOW PATH"));
    }

    @Test
    @DisplayName("Parallel creates of the same game: exactly one succeeds (transaction, no race)")
    void parallelDuplicateCreates() throws Exception {
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<Boolean> attempt = () -> {
                    start.await();
                    try {
                        service.create(new CreateGameRequest("Race Day", "Pit Crew", Genre.SPORTS, 2026));
                        return true;
                    } catch (DuplicateGameException e) {
                        return false;
                    }
                };
                results.add(pool.submit(attempt));
            }
            start.countDown();
            long created = 0;
            for (Future<Boolean> r : results) {
                if (r.get()) created++;
            }
            assertThat(created).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        mvc.perform(get("/api/games").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    // ------------------------------------------------------------------ read

    @Test
    @DisplayName("GET /api/games/{id} returns the game")
    void getById() throws Exception {
        String id = createAndGetId("Star Forge", "Orbit Labs", "STRATEGY", 2023);

        mvc.perform(get("/api/games/{id}", id).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.title").value("Star Forge"));
    }

    @Test
    @DisplayName("GET of an unknown id returns 404 problem detail")
    void getUnknownReturns404() throws Exception {
        mvc.perform(get("/api/games/{id}", "does-not-exist").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("Game does-not-exist not found"));
    }

    @Test
    @DisplayName("GET /api/games walks all pages with nextCursor, oldest first, filtered by genre")
    void listPaginatesWithCursor() throws Exception {
        create("Rpg One", "Dev", "RPG", 2020);
        create("Racer", "Dev", "SPORTS", 2022);
        create("Rpg Two", "Dev", "RPG", 2021);
        create("Rpg Three", "Dev", "RPG", 2022);

        List<String> titles = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            var request = get("/api/games").param("genre", "RPG").param("size", "2")
                    .accept(MediaType.APPLICATION_JSON);
            if (cursor != null) request.param("cursor", cursor);
            String body = mvc.perform(request)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[*].genre", everyItem(is("RPG"))))
                    .andReturn().getResponse().getContentAsString();
            titles.addAll(JsonPath.read(body, "$.items[*].title"));
            cursor = JsonPath.read(body, "$.nextCursor");
            pages++;
        } while (cursor != null && pages < 10);

        assertThat(titles).containsExactly("Rpg One", "Rpg Two", "Rpg Three");
        assertThat(pages).isGreaterThanOrEqualTo(2);

        mvc.perform(get("/api/games").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.items", hasSize(4)))
                .andExpect(jsonPath("$.nextCursor", nullValue()));
    }

    @Test
    @DisplayName("A garbage cursor, a cursor from another genre, or size=0 returns 400")
    void invalidListParameters() throws Exception {
        create("Rpg One", "Dev", "RPG", 2020);
        create("Rpg Two", "Dev", "RPG", 2021);
        String body = mvc.perform(get("/api/games").param("genre", "RPG").param("size", "1")
                        .accept(MediaType.APPLICATION_JSON))
                .andReturn().getResponse().getContentAsString();
        String rpgCursor = JsonPath.read(body, "$.nextCursor");

        mvc.perform(get("/api/games").param("cursor", "%%%not-a-cursor")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Invalid or expired cursor"));
        mvc.perform(get("/api/games").param("genre", "SPORTS").param("cursor", rpgCursor)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/games").param("size", "0").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("GET with Accept: application/xml returns XML")
    void getByIdAsXml() throws Exception {
        String id = createAndGetId("Star Forge", "Orbit Labs", "STRATEGY", 2023);

        mvc.perform(get("/api/games/{id}", id).accept(MediaType.APPLICATION_XML))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_XML))
                .andExpect(content().string(containsString("<title>Star Forge</title>")));
    }

    @Test
    @DisplayName("A browser's Accept header gets JSON, for data and for errors")
    void browsersGetJson() throws Exception {
        String browserAccept = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";
        String id = createAndGetId("Star Forge", "Orbit Labs", "STRATEGY", 2023);

        mvc.perform(get("/api/games/{id}", id).header("Accept", browserAccept))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.title").value("Star Forge"));
        mvc.perform(get("/api/games").header("Accept", browserAccept))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.items", hasSize(1)));
        mvc.perform(get("/api/games/{id}", "does-not-exist").header("Accept", browserAccept))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    // ---------------------------------------------------------------- update

    @Test
    @DisplayName("PUT updates the game and a following GET sees the new values")
    void updateGame() throws Exception {
        String id = createAndGetId("Star Forge", "Orbit Labs", "STRATEGY", 2023);

        update(id, "Star Forge II", "Orbit Labs", "SIMULATION", 2025)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Star Forge II"))
                .andExpect(jsonPath("$.releaseYear").value(2025));

        mvc.perform(get("/api/games/{id}", id).accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.title").value("Star Forge II"))
                .andExpect(jsonPath("$.genre").value("SIMULATION"));
        // the genre index follows the change
        mvc.perform(get("/api/games").param("genre", "SIMULATION").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.items", hasSize(1)));
        mvc.perform(get("/api/games").param("genre", "STRATEGY").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    @DisplayName("Renaming onto a taken name returns 409; a rename frees the old name")
    void renameRules() throws Exception {
        String first = createAndGetId("Alpha", "Dev", "ACTION", 2020);
        createAndGetId("Beta", "Dev", "ACTION", 2021);

        update(first, "BETA", "dev", "ACTION", 2020)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Game already exists: BETA"));

        update(first, "Gamma", "Dev", "ACTION", 2020).andExpect(status().isOk());
        create("Alpha", "Dev", "ACTION", 2022).andExpect(status().isCreated());
        // changing only the case keeps the game's own name
        update(first, "GAMMA", "Dev", "ACTION", 2020).andExpect(status().isOk());
    }

    @Test
    @DisplayName("PUT of an unknown id returns 404")
    void updateUnknownReturns404() throws Exception {
        update("does-not-exist", "Ghost", "Nobody", "ACTION", 2020)
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- delete

    @Test
    @DisplayName("DELETE soft-deletes: 204, then 404, gone from lists, item kept, name reusable")
    void deleteGame() throws Exception {
        String id = createAndGetId("Hollow Path", "Moss Studio", "ADVENTURE", 2024);

        mvc.perform(delete("/api/games/{id}", id)).andExpect(status().isNoContent());

        mvc.perform(get("/api/games/{id}", id).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/games").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get("/api/games").param("genre", "ADVENTURE").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(delete("/api/games/{id}", id)).andExpect(status().isNotFound());
        update(id, "Hollow Path", "Moss Studio", "ADVENTURE", 2024).andExpect(status().isNotFound());

        // the item is still there, marked deleted and out of the indexes
        Map<String, AttributeValue> raw = dynamo.getItem(b -> b.tableName(dynamoDbProperties.table())
                .key(Map.of("pk", AttributeValue.fromS("GAME#" + id)))).item();
        assertThat(raw).containsKey("deletedAt").doesNotContainKeys("gsi_all", "gsi_genre", "gsi_sk");

        create("Hollow Path", "Moss Studio", "ADVENTURE", 2024).andExpect(status().isCreated());
    }

    // -------------------------------------------------------------------- ui

    @Test
    @DisplayName("GET / serves the web UI to browsers")
    void webUi() throws Exception {
        mvc.perform(get("/").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("index.html"));
        mvc.perform(get("/index.html").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("<title>GameVault PAD</title>")));
    }

    // ----------------------------------------------------------------- infra

    @Test
    @DisplayName("Responses carry X-Instance-Id; /whoami and health report the DynamoDB table")
    void instanceIdentityAndHealth() throws Exception {
        mvc.perform(get("/whoami").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Instance-Id"))
                .andExpect(jsonPath("$.instanceId").isNotEmpty())
                .andExpect(jsonPath("$.table").value(dynamoDbProperties.table()));

        mvc.perform(get("/actuator/health").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.dynamodb.status").value("UP"))
                .andExpect(jsonPath("$.components.dynamodb.details.status").value("ACTIVE"));
    }

    // --------------------------------------------------------------- helpers

    private ResultActions create(String title, String developer, String genre, int year)
            throws Exception {
        return mvc.perform(post("/api/games").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON).content(json(title, developer, genre, year)));
    }

    private ResultActions update(String id, String title, String developer, String genre, int year)
            throws Exception {
        return mvc.perform(put("/api/games/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON).content(json(title, developer, genre, year)));
    }

    private String createAndGetId(String title, String developer, String genre, int year)
            throws Exception {
        String body = create(title, developer, genre, year)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    private long itemCount() {
        return dynamo.scan(b -> b.tableName(dynamoDbProperties.table())).count();
    }

    private static String json(String title, String developer, String genre, int year) {
        return """
                {"title": "%s", "developer": "%s", "genre": "%s", "releaseYear": %d}
                """.formatted(title, developer, genre, year);
    }
}
