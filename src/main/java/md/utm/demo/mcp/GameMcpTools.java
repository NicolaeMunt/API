package md.utm.demo.mcp;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import md.utm.demo.game.GameService;
import md.utm.demo.game.Genre;
import md.utm.demo.game.dto.CursorPage;
import md.utm.demo.game.dto.GameResponse;

/**
 * The game catalog as MCP tools, served at /mcp (stateless Streamable HTTP,
 * see application.properties) behind {@link McpAuthFilter}. Read-only for now:
 * every call goes through {@link GameService}, the same as /api/games.
 */
@Component
public class GameMcpTools {

    static final int DEFAULT_PAGE_SIZE = 20;
    static final int MAX_PAGE_SIZE = 100;

    private final GameService service;

    public GameMcpTools(GameService service) {
        this.service = service;
    }

    @McpTool(name = "list_games", title = "List games",
            description = "List games in the catalog, optionally filtered by genre. Results are paged: "
                    + "when nextCursor is not null, call again with that cursor to get the next page.",
            annotations = @McpAnnotations(title = "List games", readOnlyHint = true,
                    destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public CursorPage<GameResponse> listGames(
            @McpToolParam(required = false,
                    description = "Only games of this genre: ACTION, ADVENTURE, RPG, STRATEGY, SPORTS or SIMULATION")
            Genre genre,
            @McpToolParam(required = false, description = "Page size, 1-100 (default 20)")
            Integer size,
            @McpToolParam(required = false, description = "nextCursor from the previous page")
            String cursor) {
        int pageSize = size == null ? DEFAULT_PAGE_SIZE : Math.clamp(size, 1, MAX_PAGE_SIZE);
        return service.findAll(genre, pageSize, cursor == null || cursor.isBlank() ? null : cursor);
    }

    @McpTool(name = "get_game", title = "Get game",
            description = "Get one game by its id",
            annotations = @McpAnnotations(title = "Get game", readOnlyHint = true,
                    destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public GameResponse getGame(
            @McpToolParam(description = "The game's id (a UUID)") String id) {
        return service.findById(id);
    }
}
