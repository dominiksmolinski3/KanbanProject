package pl.myproject.kanbanproject2.task.history;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import pl.myproject.kanbanproject2.board.Board;
import pl.myproject.kanbanproject2.layout.column.BoardColumn;
import pl.myproject.kanbanproject2.task.Task;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

@Repository
public interface TaskColumnHistoryRepository extends JpaRepository<TaskColumnHistory, Integer> {
    List<TaskColumnHistory> findByTaskOrderByChangedAtDesc(Task task);

    @Query("SELECT COALESCE(MAX(h.historyOrder) + 1, 0) FROM TaskColumnHistory h WHERE h.task = :task")
    int nextHistoryOrder(@Param("task") Task task);

    @Query("SELECT h.task.id AS taskId, MAX(h.historyOrder) + 1 AS historyOrder FROM TaskColumnHistory h "
            + "WHERE h.task IN :tasks GROUP BY h.task.id")
    List<NextHistoryOrder> nextHistoryOrders(@Param("tasks") Collection<Task> tasks);

    interface NextHistoryOrder {
        Integer getTaskId();

        Integer getHistoryOrder();
    }

    @Modifying
    @Query("DELETE FROM TaskColumnHistory h WHERE h.task IN (SELECT task FROM Task task WHERE task.board = :board)")
    int deleteAllOn(@Param("board") Board board);

    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM TaskColumnHistory h WHERE h.task IN :tasks")
    int deleteAllOf(@Param("tasks") Collection<Task> tasks);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE TaskColumnHistory h SET h.column = null WHERE h.column = :column")
    int detachFromColumn(@Param("column") BoardColumn column);

    @EntityGraph(attributePaths = {"task", "task.column", "column"})
    @Query("SELECT h FROM TaskColumnHistory h WHERE h.task.board = :board AND h.changedAt < :before "
            + "ORDER BY h.task.id, h.changedAt, h.historyOrder, h.id")
    List<TaskColumnHistory> findBoardHistoryBefore(@Param("board") Board board,
                                                   @Param("before") Instant before);

}