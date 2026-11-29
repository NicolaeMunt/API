package md.utm.demo.common;

/** The game changed (or was deleted) between reading and writing it. */
public class GameConflictException extends RuntimeException {
    public GameConflictException(String id) {
        super("Game " + id + " was modified concurrently, retry");
    }
}
