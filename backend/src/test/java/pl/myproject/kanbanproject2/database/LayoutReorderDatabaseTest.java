package pl.myproject.kanbanproject2.database;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;
import pl.myproject.kanbanproject2.board.BoardMapper;
import pl.myproject.kanbanproject2.board.BoardRepository;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.board.CreateBoardRequest;
import pl.myproject.kanbanproject2.board.event.BoardEventPublisher;
import pl.myproject.kanbanproject2.layout.column.ColumnDto;
import pl.myproject.kanbanproject2.layout.column.ColumnMapper;
import pl.myproject.kanbanproject2.layout.column.ColumnService;
import pl.myproject.kanbanproject2.layout.column.CreateColumnRequest;
import pl.myproject.kanbanproject2.layout.row.CreateRowRequest;
import pl.myproject.kanbanproject2.layout.row.RowDto;
import pl.myproject.kanbanproject2.layout.row.RowMapper;
import pl.myproject.kanbanproject2.layout.row.RowService;
import pl.myproject.kanbanproject2.task.TaskService;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.UserMapper;
import pl.myproject.kanbanproject2.user.UserRepository;
import pl.myproject.kanbanproject2.user.UserService;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringJUnitConfig(DatabaseTestConfiguration.class)
@Import({ColumnService.class, ColumnMapper.class, RowService.class, RowMapper.class,
        BoardService.class, BoardMapper.class, UserService.class, UserMapper.class})
class LayoutReorderDatabaseTest {

    @MockitoBean
    private TaskService taskService;

    @MockitoBean
    private BoardEventPublisher boardEvents;

    @Autowired
    private ColumnService columnService;

    @Autowired
    private RowService rowService;

    @Autowired
    private BoardService boardService;

    @Autowired
    private BoardRepository boards;

    @Autowired
    private UserRepository users;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private User owner;
    private User member;

    @BeforeEach
    void people() {
        owner = account("owner");
        member = account("member");
    }

    private User account(String name) {
        return transactions.execute(status -> {
            var user = new User(name, name + "-" + UUID.randomUUID() + "@example.test", "hashed");
            user.setEnabled(true);
            return users.save(user);
        });
    }

    private Integer board() {
        Integer id = boardService.createBoard(owner, new CreateBoardRequest("Work")).id();
        transactions.executeWithoutResult(status ->
                boardService.addAcceptedMember(boards.findWithMembersById(id).orElseThrow(), member));
        return id;
    }

    private List<Integer> columnsOf(Integer board, int extra) {
        IntStream.range(0, extra).forEach(i ->
                columnService.addNewColumn(owner, board, new CreateColumnRequest("Stage " + i, null, null)));
        return columnService.getAllColumns(owner, board).stream().map(ColumnDto::id).toList();
    }

    private List<Integer> rowsOf(Integer board, int extra) {
        IntStream.range(0, extra).forEach(i ->
                rowService.createRow(owner, board, new CreateRowRequest("Lane " + i, null, null)));
        return rowService.getAllRows(owner, board).stream().map(RowDto::id).toList();
    }

    private long statementsFor(Runnable reorder) {
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        reorder.run();
        return statistics.getPrepareStatementCount();
    }

    private long statementsToReverseColumns(int extra) {
        Integer board = board();
        var wanted = columnsOf(board, extra).reversed();

        long statements = statementsFor(() -> columnService.reorderColumns(member, wanted));

        assertThat(columnService.getAllColumns(owner, board)).extracting(ColumnDto::id).containsExactlyElementsOf(wanted);
        return statements;
    }

    private long statementsToReverseRows(int extra) {
        Integer board = board();
        var wanted = rowsOf(board, extra).reversed();

        long statements = statementsFor(() -> rowService.reorderRows(member, wanted));

        assertThat(rowService.getAllRows(owner, board)).extracting(RowDto::id).containsExactlyElementsOf(wanted);
        return statements;
    }

    @Test
    @DisplayName("reordering many stages costs no more statements than a few")
    void theCostDoesNotGrowWithTheStages() {
        assertThat(statementsToReverseColumns(30)).isEqualTo(statementsToReverseColumns(3));
    }

    @Test
    @DisplayName("reordering many swimlanes costs no more statements than a few")
    void theCostDoesNotGrowWithTheSwimlanes() {
        assertThat(statementsToReverseRows(30)).isEqualTo(statementsToReverseRows(3));
    }
}
