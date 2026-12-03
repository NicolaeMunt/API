package md.utm.demo.mcp;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import md.utm.demo.TestcontainersConfiguration;
import md.utm.demo.game.GameService;
import md.utm.demo.game.Genre;
import md.utm.demo.game.dto.CreateGameRequest;

/**
 * The MCP endpoint (protocol 2026-07-28) end to end: token check, tool list,
 * and a tool call that reads DynamoDB Local.
 */
@SpringBootTest(properties = "app.mcp.token=" + McpEndpointTest.TOKEN)
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class McpEndpointTest {

    static final String TOKEN = "test-token";
    private static final String VERSION = "2026-07-28";
    private static final String META = """
            "_meta":{"io.modelcontextprotocol/protocolVersion":"%s",
                     "io.modelcontextprotocol/clientInfo":{"name":"test","version":"1"},
                     "io.modelcontextprotocol/clientCapabilities":{}}""".formatted(VERSION);

    @Autowired MockMvc mvc;
    @Autowired GameService service;

    @Test
    @DisplayName("/mcp without a token is 401")
    void noToken() throws Exception {
        mvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"));
    }

    @Test
    @DisplayName("/mcp with a wrong token is 401")
    void wrongToken() throws Exception {
        rpc("tools/list", null, "{}", "Bearer not-the-token")
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("tools/list offers the read-only game tools")
    void listsTools() throws Exception {
        rpc("tools/list", null, "{" + META + "}", "Bearer " + TOKEN)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.tools[*].name", containsInAnyOrder("list_games", "get_game")))
                .andExpect(jsonPath("$.result.tools[0].annotations.readOnlyHint").value(true));
    }

    @Test
    @DisplayName("tools/call get_game reads the game from DynamoDB")
    void getGame() throws Exception {
        String id = service.create(new CreateGameRequest("Mcp Quest", "Tool Studio", Genre.RPG, 2026)).id();

        rpc("tools/call", "get_game",
                "{\"name\":\"get_game\",\"arguments\":{\"id\":\"" + id + "\"}," + META + "}",
                "Bearer " + TOKEN)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(false))
                .andExpect(jsonPath("$.result.content[0].text", containsString("Mcp Quest")));
    }

    @Test
    @DisplayName("tools/call get_game with an unknown id is a tool error, not an HTTP error")
    void unknownGame() throws Exception {
        rpc("tools/call", "get_game",
                "{\"name\":\"get_game\",\"arguments\":{\"id\":\"no-such-game\"}," + META + "}",
                "Bearer " + TOKEN)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(true))
                .andExpect(jsonPath("$.result.content[0].text", containsString("not found")));
    }

    private ResultActions rpc(String method, String name, String params, String authorization) throws Exception {
        var request = post("/mcp")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .header("Authorization", authorization)
                .header("MCP-Protocol-Version", VERSION)
                .header("Mcp-Method", method)
                .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + params + "}");
        if (name != null) {
            request.header("Mcp-Name", name);
        }
        return mvc.perform(request);
    }
}
