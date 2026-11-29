package md.utm.demo.game;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import md.utm.demo.game.dto.CreateGameRequest;
import md.utm.demo.game.dto.CursorPage;
import md.utm.demo.game.dto.GameResponse;


@RestController
@RequestMapping("/api/games")
public class GameController {

    private final GameService service;

    public GameController(GameService service) {
        this.service = service;
    }

    /**
     * Cursor pagination: pass the previous page's {@code nextCursor} as
     * {@code ?cursor=} to get the next page. See docs/dynamodb-design.md.
     */
    @GetMapping
    public CursorPage<GameResponse> list(@RequestParam(required = false) Genre genre,
                                         @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
                                         @RequestParam(required = false) String cursor) {
        return service.findAll(genre, size, cursor);
    }

    @GetMapping("/{id}")
    public GameResponse get(@PathVariable String id) {
        return service.findById(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public GameResponse create(@Valid @RequestBody CreateGameRequest request) {
        return service.create(request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        service.delete(id);
    }

    @PutMapping("/{id}")
    public GameResponse update(@PathVariable String id, @Valid @RequestBody CreateGameRequest request) {
        return service.update(id, request);

    }
}