package md.utm.demo.game;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

import md.utm.demo.TestcontainersConfiguration;

/**
 * End-to-end tests of the /api/games HTTP API against a real MongoDB and
 * Redis (see {@link TestcontainersConfiguration}).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class GameApiTest {

    @Autowired MockMvc mvc;
    @Autowired GameRepository repository;
    @Autowired CacheManager cacheManager;

    @BeforeEach
    void cleanState() {
        repository.deleteAll();
        cacheManager.getCacheNames().forEach(name -> cacheManager.getCache(name).clear());
    }

    // ---------------------------------------------------------------- create

    @Test
    @DisplayName("POST /api/games creates a game and returns 201 with its id")
    void createGame() throws Exception {
        create("Hollow Path", "Moss Studio", "ADVENTURE", 2024)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.title").value("Hollow Path"))
                .andExpect(jsonPath("$.developer").value("Moss Studio"))
                .andExpect(jsonPath("$.genre").value("ADVENTURE"))
                .andExpect(jsonPath("$.releaseYear").value(2024));
    }

    @Test
    @DisplayName("POST with invalid fields returns 400 and saves nothing")
    void createRejectsInvalidFields() throws Exception {
        String body = """
                {"title": "", "developer": "Moss Studio", "genre": null, "releaseYear": 1900}
                """;
        mvc.perform(post("/api/games").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());

        assertThat(repository.count()).isZero();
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
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Game already exists: HOLLOW PATH"));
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
        mvc.perform(get("/api/games/{id}", "000000000000000000000000")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("Game 000000000000000000000000 not found"));
    }

    @Test
    @DisplayName("GET /api/games filters by genre and paginates")
    void listFiltersByGenreAndPaginates() throws Exception {
        create("Rpg One", "Dev", "RPG", 2020);
        create("Rpg Two", "Dev", "RPG", 2021);
        create("Rpg Three", "Dev", "RPG", 2022);
        create("Racer", "Dev", "SPORTS", 2022);

        mvc.perform(get("/api/games").param("genre", "RPG").param("size", "2")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[*].genre", everyItem(is("RPG"))))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2));

        mvc.perform(get("/api/games").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.totalElements").value(4));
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

    // ---------------------------------------------------------------- update

    @Test
    @DisplayName("PUT updates the game and a following GET (cached) sees the new values")
    void updateGame() throws Exception {
        String id = createAndGetId("Star Forge", "Orbit Labs", "STRATEGY", 2023);
        // warm the Redis cache with the old version
        mvc.perform(get("/api/games/{id}", id).accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.genre").value("STRATEGY"));

        mvc.perform(put("/api/games/{id}", id).contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(json("Star Forge II", "Orbit Labs", "SIMULATION", 2025)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Star Forge II"))
                .andExpect(jsonPath("$.releaseYear").value(2025));

        mvc.perform(get("/api/games/{id}", id).accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.title").value("Star Forge II"))
                .andExpect(jsonPath("$.genre").value("SIMULATION"));
    }

    @Test
    @DisplayName("PUT of an unknown id returns 404")
    void updateUnknownReturns404() throws Exception {
        mvc.perform(put("/api/games/{id}", "000000000000000000000000")
                        .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                        .content(json("Ghost", "Nobody", "ACTION", 2020)))
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- delete

    @Test
    @DisplayName("DELETE soft-deletes: 204, then 404 on GET, hidden from list, title reusable")
    void deleteGame() throws Exception {
        String id = createAndGetId("Hollow Path", "Moss Studio", "ADVENTURE", 2024);
        mvc.perform(get("/api/games/{id}", id).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk()); // cached now

        mvc.perform(delete("/api/games/{id}", id)).andExpect(status().isNoContent());

        mvc.perform(get("/api/games/{id}", id).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/games").accept(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(delete("/api/games/{id}", id)).andExpect(status().isNotFound());

        // soft-deleted rows stay in Mongo but don't block re-creating the game
        assertThat(repository.count()).isEqualTo(1);
        create("Hollow Path", "Moss Studio", "ADVENTURE", 2024).andExpect(status().isCreated());
    }

    // ----------------------------------------------------------------- infra

    @Test
    @DisplayName("Every response carries X-Instance-Id, and /whoami reports instance and database")
    void instanceIdentity() throws Exception {
        mvc.perform(get("/whoami").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Instance-Id"))
                .andExpect(jsonPath("$.instanceId").isNotEmpty())
                .andExpect(jsonPath("$.database").isNotEmpty());

        mvc.perform(get("/api/games").accept(MediaType.APPLICATION_JSON))
                .andExpect(header().exists("X-Instance-Id"));
    }

    // --------------------------------------------------------------- helpers

    private ResultActions create(String title, String developer, String genre, int year)
            throws Exception {
        return mvc.perform(post("/api/games").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON).content(json(title, developer, genre, year)));
    }

    private String createAndGetId(String title, String developer, String genre, int year)
            throws Exception {
        String body = create(title, developer, genre, year)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    private static String json(String title, String developer, String genre, int year) {
        return """
                {"title": "%s", "developer": "%s", "genre": "%s", "releaseYear": %d}
                """.formatted(title, developer, genre, year);
    }
}
