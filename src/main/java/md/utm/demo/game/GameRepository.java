package md.utm.demo.game;

import java.util.List;  
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.mongodb.repository.ReadPreference;

public interface GameRepository extends MongoRepository<Game, String> {

    // derived from the method name — no implementation needed
    Page<Game> findByGenre(Genre genre, Pageable pageable);

    Optional<Game> findByTitleIgnoreCase(String title);

    boolean existsByTitleIgnoreCaseAndDeveloperIgnoreCase(String title, String developer);

    Optional<Game> findByIdAndDeletedAtIsNull(String id);

    Page<Game> findByDeletedAtIsNull(Pageable pageable);

    Page<Game> findByGenreAndDeletedAtIsNull(Genre genre, Pageable pageable);

    boolean existsByTitleIgnoreCaseAndDeveloperIgnoreCaseAndDeletedAtIsNull(
            String title, String developer);
    @Query("{ 'releaseYear': { $gte: ?0 }, 'genre': { $in: ?1 } }")
    Page<Game> findModernByGenres(int fromYear, List<Genre> genres, Pageable pageable);

    // ---- reads that feed a write -------------------------------------------
    // The connection string routes reads to this instance's own replica-set
    // member (readPreference=nearest + member tag). That member can lag behind
    // the primary, so any read used to decide or build a write must go to the
    // primary instead, otherwise we could resurrect soft-deleted games or let
    // duplicates through. ("ForWrite" is ignored by the query derivation.)

    @ReadPreference("primary")
    Optional<Game> findForWriteByIdAndDeletedAtIsNull(String id);

    @ReadPreference("primary")
    boolean existsForWriteByTitleIgnoreCaseAndDeveloperIgnoreCaseAndDeletedAtIsNull(
            String title, String developer);
}