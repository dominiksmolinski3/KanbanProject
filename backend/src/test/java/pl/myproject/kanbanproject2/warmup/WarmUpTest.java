package pl.myproject.kanbanproject2.warmup;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pl.myproject.kanbanproject2.board.Board;
import pl.myproject.kanbanproject2.board.BoardRepository;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.board.TenancyFixtures;
import pl.myproject.kanbanproject2.layout.column.ColumnService;
import pl.myproject.kanbanproject2.layout.row.RowService;
import pl.myproject.kanbanproject2.task.TaskService;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WarmUpTest {

    private final BoardRepository boards = mock(BoardRepository.class);
    private final BoardService boardService = mock(BoardService.class);
    private final ColumnService columnService = mock(ColumnService.class);
    private final RowService rowService = mock(RowService.class);
    private final TaskService taskService = mock(TaskService.class);

    private final Board board = TenancyFixtures.board(7, TenancyFixtures.user(1));

    private WarmUp warmUp(Duration duration) {
        return new WarmUp(new WarmUpProperties(duration), boards, boardService, columnService, rowService,
                taskService, new ObjectMapper());
    }

    @Test
    @DisplayName("with no duration set, nothing is read at all")
    void offByDefault() {
        warmUp(Duration.ZERO).run(null);

        verifyNoInteractions(boards, boardService, columnService, rowService, taskService);
    }

    @Test
    @DisplayName("the board is read the way its owner's browser reads it")
    void readsTheBoard() {
        when(boards.findFullest()).thenReturn(Optional.of(board));

        warmUp(Duration.ofMillis(20)).run(null);

        verify(boardService, atLeastOnce()).myBoards(board.getOwner());
        verify(columnService, atLeastOnce()).getAllColumns(board.getOwner(), 7);
        verify(rowService, atLeastOnce()).getAllRows(board.getOwner(), 7);
        verify(taskService, atLeastOnce()).getAllTasks(board.getOwner(), 7);
    }

    @Test
    @DisplayName("a database with no board starts straight away")
    void nothingToRead() {
        when(boards.findFullest()).thenReturn(Optional.empty());

        warmUp(Duration.ofMinutes(5)).run(null);

        verifyNoInteractions(taskService);
    }

    @Test
    @DisplayName("a read that fails ends the warm-up and not the start")
    void aFailureDoesNotStopTheStart() {
        when(boards.findFullest()).thenReturn(Optional.of(board));
        when(taskService.getAllTasks(any(), any())).thenThrow(new IllegalStateException("board deleted meanwhile"));

        assertThatCode(() -> warmUp(Duration.ofMinutes(5)).run(null)).doesNotThrowAnyException();
    }
}
