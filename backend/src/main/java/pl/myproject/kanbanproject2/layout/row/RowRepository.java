package pl.myproject.kanbanproject2.layout.row;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import pl.myproject.kanbanproject2.board.Board;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface RowRepository extends JpaRepository<Row, Integer> {

    List<Row> findByBoardOrderByPositionAsc(Board board);

    boolean existsByBoard(Board board);

    Optional<Row> findFirstByBoardOrderByPositionAscIdAsc(Board board);

    Optional<Row> findFirstByBoardAndIdNotOrderByPositionAscIdAsc(Board board, Integer id);

    @Query("SELECT MAX(row.position) FROM Row row WHERE row.board = :board")
    Optional<Integer> findMaxPosition(Board board);

    // Ordered, so two swimlanes deleted into each other queue instead of deadlocking.
    @Query(value = "SELECT id FROM rows WHERE id IN (:ids) ORDER BY id FOR UPDATE", nativeQuery = true)
    List<Integer> lockAllForDelete(Collection<Integer> ids);
}
