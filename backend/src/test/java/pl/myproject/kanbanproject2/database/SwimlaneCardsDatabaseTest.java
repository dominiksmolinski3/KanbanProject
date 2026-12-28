package pl.myproject.kanbanproject2.database;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openapitools.jackson.nullable.JsonNullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;
import pl.myproject.kanbanproject2.board.BoardMapper;
import pl.myproject.kanbanproject2.board.BoardRepository;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.board.CreateBoardRequest;
import pl.myproject.kanbanproject2.board.event.BoardEventPublisher;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.layout.column.ColumnRepository;
import pl.myproject.kanbanproject2.layout.row.CreateRowRequest;
import pl.myproject.kanbanproject2.layout.row.Row;
import pl.myproject.kanbanproject2.layout.row.RowMapper;
import pl.myproject.kanbanproject2.layout.row.RowRepository;
import pl.myproject.kanbanproject2.layout.row.RowService;
import pl.myproject.kanbanproject2.task.CreateTaskRequest;
import pl.myproject.kanbanproject2.task.DeadlineNotifier;
import pl.myproject.kanbanproject2.task.IdRef;
import pl.myproject.kanbanproject2.task.PatchTaskRequest;
import pl.myproject.kanbanproject2.task.Task;
import pl.myproject.kanbanproject2.task.TaskDto;
import pl.myproject.kanbanproject2.task.TaskMapper;
import pl.myproject.kanbanproject2.task.TaskRepository;
import pl.myproject.kanbanproject2.task.TaskService;
import pl.myproject.kanbanproject2.task.activity.TaskActivityRecorder;
import pl.myproject.kanbanproject2.task.attachment.TaskAttachmentService;
import pl.myproject.kanbanproject2.task.comment.TaskCommentService;
import pl.myproject.kanbanproject2.task.history.TaskColumnHistoryMapper;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.UserMapper;
import pl.myproject.kanbanproject2.user.UserRepository;
import pl.myproject.kanbanproject2.user.UserService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringJUnitConfig(DatabaseTestConfiguration.class)
@Import({RowService.class, RowMapper.class, BoardService.class, BoardMapper.class, UserService.class, UserMapper.class,
        TaskService.class, TaskMapper.class, TaskColumnHistoryMapper.class, TaskActivityRecorder.class})
class SwimlaneCardsDatabaseTest {

    @MockitoBean
    private DeadlineNotifier deadlineNotifier;

    @MockitoBean
    private TaskAttachmentService attachmentService;

    @MockitoBean
    private TaskCommentService commentService;

    @MockitoBean
    private BoardEventPublisher boardEvents;

    @Autowired
    private RowService rowService;

    @Autowired
    private TaskService taskService;

    @Autowired
    private BoardService boardService;

    @Autowired
    private BoardRepository boards;

    @Autowired
    private ColumnRepository columns;

    @Autowired
    private RowRepository rows;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private UserRepository users;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private User owner;
    private Integer boardId;

    @BeforeEach
    void aBoard() {
        owner = transactions.execute(status -> {
            var user = new User("owner", "owner-" + UUID.randomUUID() + "@example.test", "hashed");
            user.setEnabled(true);
            return users.save(user);
        });
        boardId = board();
    }

    private Integer board() {
        return transactions.execute(status -> boardService.createBoard(owner, new CreateBoardRequest("Work")).id());
    }

    private Integer lane(Integer board, String name) {
        return transactions.execute(status -> {
            var lane = new Row();
            lane.setName(name);
            lane.setPosition(90);
            lane.setBoard(boards.findWithMembersById(board).orElseThrow());
            return rows.save(lane).getId();
        });
    }

    private Integer card(Integer lane) {
        return transactions.execute(status -> {
            var board = boards.findWithMembersById(boardId).orElseThrow();
            var card = new Task();
            card.setTitle("card");
            card.setBoard(board);
            card.setColumn(columns.findByBoardOrderByPositionAsc(board).getFirst());
            card.setRow(lane == null ? null : rows.findById(lane).orElseThrow());
            card.setPosition(7);
            return tasks.save(card).getId();
        });
    }

    private int count(String sql, Object... arguments) {
        return jdbc.queryForObject(sql, Integer.class, arguments);
    }

    @Test
    @DisplayName("deleting a swimlane into another moves its cards, and an edit that saw the old lane is refused")
    void aSwimlaneHandsItsCardsOver() {
        Integer doomed = lane(boardId, "Doomed");
        Integer kept = lane(boardId, "Kept");
        Integer bystander = lane(boardId, "Bystander");
        Integer moved = card(doomed);
        Integer untouched = card(bystander);
        int before = count("select version from task where id = ?", moved);
        int column = count("select column_id from task where id = ?", moved);

        rowService.deleteRowInto(owner, doomed, kept);

        assertThat(count("select count(*) from rows where id = ?", doomed)).isZero();
        assertThat(count("select count(*) from task where id = ? and row_id = ? and column_id = ? and position = 7",
                moved, kept, column)).isEqualTo(1);
        assertThat(count("select version from task where id = ?", moved)).isGreaterThan(before);
        assertThat(count("select row_id from task where id = ?", untouched)).isEqualTo(bystander);
    }

    @Test
    @DisplayName("the first swimlane takes the cards that have none, and only those of its own board")
    void theFirstSwimlaneTakesTheCards() {
        Integer card = card(null);
        int before = count("select version from task where id = ?", card);
        Integer here = boardId;
        boardId = board();
        Integer elsewhere = card(null);

        Integer first = rowService.createRow(owner, here, new CreateRowRequest("First", null, null)).id();

        assertThat(count("select count(*) from task where id = ? and row_id = ?", card, first)).isEqualTo(1);
        assertThat(count("select version from task where id = ?", card)).isGreaterThan(before);
        assertThat(count("select count(*) from task where id = ? and row_id is null", elsewhere)).isEqualTo(1);
    }

    @Test
    @DisplayName("a later swimlane takes nothing")
    void aLaterSwimlaneTakesNothing() {
        lane(boardId, "First");
        Integer card = card(null);

        rowService.createRow(owner, boardId, new CreateRowRequest("Second", null, null));

        assertThat(count("select count(*) from task where id = ? and row_id is null", card)).isEqualTo(1);
    }

    @Test
    @DisplayName("two first swimlanes added at once: every card ends up in one of them, all in the same one")
    void twoFirstSwimlanesAtOnce() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 10; round++) {
                boardId = board();
                Integer board = boardId;
                for (int i = 0; i < 3; i++) {
                    card(null);
                }
                var start = new CyclicBarrier(2);

                var added = new ArrayList<Future<Integer>>();
                for (String name : new String[] {"One", "Two"}) {
                    added.add(pool.submit(() -> {
                        start.await(10, TimeUnit.SECONDS);
                        return rowService.createRow(owner, board, new CreateRowRequest(name, null, null)).id();
                    }));
                }
                for (var one : added) {
                    one.get(20, TimeUnit.SECONDS);
                }

                assertThat(count("select count(*) from task where board_id = ? and row_id is null", board)).isZero();
                assertThat(count("select count(distinct row_id) from task where board_id = ?", board)).isEqualTo(1);
            }
        }
    }

    @Test
    @DisplayName("a card added without a swimlane joins the end of the first one, where it can be reordered")
    void aCardAddedWithoutASwimlaneJoinsTheFirst() {
        rowService.createRow(owner, boardId, new CreateRowRequest("Later", 5, null));
        Integer first = rowService.createRow(owner, boardId, new CreateRowRequest("First", 1, null)).id();
        TaskDto named = taskService.addTask(owner, boardId, newCard(new IdRef(first)));

        TaskDto unnamed = taskService.addTask(owner, boardId, newCard(null));

        assertThat(unnamed.rowId()).isEqualTo(first);
        assertThat(unnamed.position()).isGreaterThan(named.position());
        assertThat(taskService.reorderTasks(owner, List.of(unnamed.id(), named.id())))
                .extracting(TaskDto::id).containsExactly(unnamed.id(), named.id());
    }

    @Test
    @DisplayName("clearing a card's swimlane moves it to the first one, and leaves it without one only on a board that has none")
    void aClearedSwimlaneIsTheFirst() {
        Integer first = lane(boardId, "First");
        Integer card = card(lane(boardId, "Second"));

        assertThat(taskService.patchTask(owner, card, withoutSwimlane()).rowId()).isEqualTo(first);

        boardId = board();
        assertThat(taskService.patchTask(owner, card(null), withoutSwimlane()).rowId()).isNull();
    }

    @Test
    @DisplayName("a swimlane deleted without naming another hands its cards to the first one left, and the last one to none")
    void aPlainDeleteHandsTheCardsOver() {
        Integer doomed = lane(boardId, "Doomed");
        Integer kept = lane(boardId, "Kept");
        lane(boardId, "Also kept");
        Integer card = card(doomed);
        int before = count("select version from task where id = ?", card);

        rowService.deleteRow(owner, doomed);

        assertThat(count("select count(*) from rows where id = ?", doomed)).isZero();
        assertThat(count("select row_id from task where id = ?", card)).isEqualTo(kept);
        assertThat(count("select version from task where id = ?", card)).isGreaterThan(before);

        boardId = board();
        Integer only = lane(boardId, "Only");
        Integer last = card(only);

        rowService.deleteRow(owner, only);

        assertThat(count("select count(*) from task where id = ? and row_id is null", last)).isEqualTo(1);
    }

    private static CreateTaskRequest newCard(IdRef lane) {
        return new CreateTaskRequest("card", null, null, null, null, null, lane);
    }

    private static PatchTaskRequest withoutSwimlane() {
        return new PatchTaskRequest(null, null, null, null, null, null, JsonNullable.of(null), null);
    }

    @Test
    @DisplayName("a refused hand-over leaves the swimlane and its cards alone")
    void aRefusedHandOverChangesNothing() {
        Integer lane = lane(boardId, "Stays");
        Integer card = card(lane);
        Integer elsewhere = lane(board(), "Elsewhere");

        assertThatThrownBy(() -> rowService.deleteRowInto(owner, lane, elsewhere))
                .isInstanceOf(GlobalException.class)
                .extracting(e -> ((GlobalException) e).getIdentifier()).isEqualTo(ExceptionIdentifier.BOARD_MISMATCH);
        assertThatThrownBy(() -> rowService.deleteRowInto(owner, lane, Integer.MAX_VALUE))
                .isInstanceOf(GlobalException.class)
                .extracting(e -> ((GlobalException) e).getIdentifier()).isEqualTo(ExceptionIdentifier.ROW_NOT_FOUND);
        assertThatThrownBy(() -> rowService.deleteRowInto(owner, lane, lane))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(count("select row_id from task where id = ?", card)).isEqualTo(lane);
    }

    @Test
    @DisplayName("two swimlanes deleted into each other at once: one goes, the other keeps every card")
    void crossedHandOversDoNotDeadlock() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 10; round++) {
                Integer upper = lane(boardId, "Upper");
                Integer lower = lane(boardId, "Lower");
                Integer[] cards = {card(upper), card(lower)};
                var start = new CyclicBarrier(2);

                var outcomes = new ArrayList<Future<ExceptionIdentifier>>();
                for (Integer[] pair : new Integer[][] {{upper, lower}, {lower, upper}}) {
                    outcomes.add(pool.submit(() -> {
                        start.await(10, TimeUnit.SECONDS);
                        try {
                            rowService.deleteRowInto(owner, pair[0], pair[1]);
                            return null;
                        } catch (GlobalException refused) {
                            return refused.getIdentifier();
                        }
                    }));
                }

                assertThat(Arrays.asList(outcomes.get(0).get(20, TimeUnit.SECONDS), outcomes.get(1).get(20, TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder(null, ExceptionIdentifier.ROW_NOT_FOUND);
                assertThat(count("select count(*) from task t join rows r on r.id = t.row_id where t.id in (?, ?)",
                        cards[0], cards[1])).isEqualTo(2);
            }
        }
    }

    @Test
    @DisplayName("a full swimlane costs no more statements than a short one")
    void theCostDoesNotGrowWithTheSwimlane() {
        assertThat(statementsToHandOver(12)).isEqualTo(statementsToHandOver(2));
    }

    private long statementsToHandOver(int cards) {
        Integer doomed = lane(boardId, "Full");
        Integer kept = lane(boardId, "Kept");
        for (int i = 0; i < cards; i++) {
            card(doomed);
        }
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        rowService.deleteRowInto(owner, doomed, kept);

        long statements = statistics.getPrepareStatementCount();
        assertThat(count("select count(*) from task where row_id = ?", kept)).isEqualTo(cards);
        return statements;
    }
}
