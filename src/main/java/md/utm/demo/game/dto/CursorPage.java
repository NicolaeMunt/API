package md.utm.demo.game.dto;

import java.util.List;
import java.util.function.Function;

/**
 * One page of a list. {@code nextCursor} goes into {@code ?cursor=} to fetch
 * the next page; it is null on the last page.
 */
public record CursorPage<T>(List<T> items, String nextCursor) {

    public <R> CursorPage<R> map(Function<T, R> mapper) {
        return new CursorPage<>(items.stream().map(mapper).toList(), nextCursor);
    }
}
