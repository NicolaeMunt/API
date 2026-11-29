package md.utm.demo.game;

import org.springframework.stereotype.Service;

import md.utm.demo.common.NotFoundException;
import md.utm.demo.game.dto.CreateGameRequest;
import md.utm.demo.game.dto.CursorPage;
import md.utm.demo.game.dto.GameResponse;

@Service
public class GameService {

    private final GameRepository repository;

    public GameService(GameRepository repository) {
        this.repository = repository;
    }

    public CursorPage<GameResponse> findAll(Genre genre, int size, String cursor) {
        return repository.findLive(genre, size, cursor).map(GameResponse::from);
    }

    public GameResponse findById(String id) {
        return GameResponse.from(findLive(id));
    }

    /** Uniqueness is enforced by the transaction, not a check-then-save. */
    public GameResponse create(CreateGameRequest request) {
        Game game = Game.newGame(request.title(), request.developer(),
                request.genre(), request.releaseYear());
        return GameResponse.from(repository.create(game));
    }

    public GameResponse update(String id, CreateGameRequest request) {
        Game current = findLive(id);
        Game updated = current.withDetails(request.title(), request.developer(),
                request.genre(), request.releaseYear());
        return GameResponse.from(repository.update(current, updated));
    }

    public void delete(String id) {
        repository.softDelete(findLive(id));
    }

    private Game findLive(String id) {
        return repository.findLiveById(id)
                .orElseThrow(() -> new NotFoundException("Game " + id + " not found"));
    }
}
