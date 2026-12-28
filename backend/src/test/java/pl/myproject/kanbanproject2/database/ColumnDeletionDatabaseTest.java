package pl.myproject.kanbanproject2.database;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;
import pl.myproject.kanbanproject2.board.Board;
import pl.myproject.kanbanproject2.board.BoardMapper;
import pl.myproject.kanbanproject2.board.BoardRepository;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.board.CreateBoardRequest;
import pl.myproject.kanbanproject2.board.event.BoardEventPublisher;
import pl.myproject.kanbanproject2.config.BlobStorageProperties;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.layout.column.BoardColumn;
import pl.myproject.kanbanproject2.layout.column.ColumnMapper;
import pl.myproject.kanbanproject2.layout.column.ColumnRepository;
import pl.myproject.kanbanproject2.layout.column.ColumnService;
import pl.myproject.kanbanproject2.storage.BlobRemoval;
import pl.myproject.kanbanproject2.storage.BlobStore;
import pl.myproject.kanbanproject2.task.DeadlineNotifier;
import pl.myproject.kanbanproject2.task.Task;
import pl.myproject.kanbanproject2.task.TaskMapper;
import pl.myproject.kanbanproject2.task.TaskRepository;
import pl.myproject.kanbanproject2.task.TaskService;
import pl.myproject.kanbanproject2.task.activity.TaskActivity;
import pl.myproject.kanbanproject2.task.activity.TaskActivityRecorder;
import pl.myproject.kanbanproject2.task.activity.TaskActivityRepository;
import pl.myproject.kanbanproject2.task.activity.TaskActivityType;
import pl.myproject.kanbanproject2.task.attachment.TaskAttachment;
import pl.myproject.kanbanproject2.task.attachment.TaskAttachmentMapper;
import pl.myproject.kanbanproject2.task.attachment.TaskAttachmentRepository;
import pl.myproject.kanbanproject2.task.attachment.TaskAttachmentService;
import pl.myproject.kanbanproject2.task.comment.TaskComment;
import pl.myproject.kanbanproject2.task.comment.TaskCommentMapper;
import pl.myproject.kanbanproject2.task.comment.TaskCommentRepository;
import pl.myproject.kanbanproject2.task.comment.TaskCommentService;
import pl.myproject.kanbanproject2.task.history.TaskColumnHistory;
import pl.myproject.kanbanproject2.task.history.TaskColumnHistoryMapper;
import pl.myproject.kanbanproject2.task.history.TaskColumnHistoryRepository;
import pl.myproject.kanbanproject2.task.subtask.SubTask;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.UserMapper;
import pl.myproject.kanbanproject2.user.UserRepository;
import pl.myproject.kanbanproject2.user.UserService;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@SpringJUnitConfig({DatabaseTestConfiguration.class, ColumnDeletionDatabaseTest.Beans.class})
@Import({ColumnService.class, ColumnMapper.class, TaskService.class, TaskMapper.class, TaskColumnHistoryMapper.class,
        TaskActivityRecorder.class, TaskAttachmentService.class, TaskAttachmentMapper.class, TaskCommentService.class,
        TaskCommentMapper.class, BoardService.class, BoardMapper.class, UserService.class, UserMapper.class})
class ColumnDeletionDatabaseTest {

    @Configuration
    static class Beans {
        @Bean
        BlobStorageProperties blobStorageProperties() {
            return new BlobStorageProperties("https://example.blob.core.windows.net", "", "task-attachments", "",
                    8, 1, 500, 1_073_741_824L);
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }

        @Bean
        BlobRemoval blobRemoval(BlobStore blobStore) {
            return new BlobRemoval(blobStore, Runnable::run);
        }
    }

    @MockitoBean
    private BlobStore blobStore;

    @MockitoBean
    private DeadlineNotifier deadlineNotifier;

    @MockitoBean
    private BoardEventPublisher boardEvents;

    @Autowired
    private ColumnService columnService;

    @Autowired
    private TaskService taskService;

    @Autowired
    private BoardService boardService;

    @Autowired
    private BoardRepository boards;

    @Autowired
    private ColumnRepository columns;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private TaskColumnHistoryRepository histories;

    @Autowired
    private TaskActivityRepository activities;

    @Autowired
    private TaskAttachmentRepository attachments;

    @Autowired
    private TaskCommentRepository comments;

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
    private Integer doomed;
    private Integer kept;

    @BeforeEach
    void aBoardWithTwoColumns() {
        owner = transactions.execute(status -> {
            var user = new User("owner", "owner-" + UUID.randomUUID() + "@example.test", "hashed");
            user.setEnabled(true);
            return users.save(user);
        });
        boardId = transactions.execute(status ->
                boardService.createBoard(owner, new CreateBoardRequest("Work")).id());
        doomed = column("Doomed");
        kept = column("Kept");
    }

    private Integer column(String name) {
        return transactions.execute(status -> {
            var column = new BoardColumn();
            column.setName(name);
            column.setPosition(90);
            column.setBoard(boards.findWithMembersById(boardId).orElseThrow());
            return columns.save(column).getId();
        });
    }

    private Integer card(String title, Integer columnId, Integer parentId) {
        return transactions.execute(status -> {
            Board board = boards.findWithMembersById(boardId).orElseThrow();
            var column = columns.findById(columnId).orElseThrow();
            var assignee = users.findById(owner.getId()).orElseThrow();
            var card = new Task();
            card.setTitle(title);
            card.setBoard(board);
            card.setColumn(column);
            card.setPosition(1);
            card.setLabels(Set.of("one", "two"));
            card.setUsers(Set.of(assignee));
            card.setParentTask(parentId == null ? null : tasks.findById(parentId).orElseThrow());
            for (int i = 0; i < 2; i++) {
                var step = new SubTask();
                step.setTitle("step " + i);
                step.setTask(card);
                card.getSubTasks().add(step);
            }
            var saved = tasks.save(card);
            histories.save(new TaskColumnHistory(saved, column));
            activities.save(new TaskActivity(board, saved, assignee, TaskActivityType.CREATED, null));
            activities.save(new TaskActivity(board, saved, assignee, TaskActivityType.MOVED, "Doomed"));
            var comment = new TaskComment();
            comment.setTask(saved);
            comment.setAuthor(assignee);
            comment.setBody("noted");
            comment.setCreatedAt(Instant.now());
            comments.save(comment);
            var file = new TaskAttachment();
            file.setTask(saved);
            file.setBlobName("tasks/" + saved.getId() + "/file");
            file.setFileName("file.txt");
            file.setContentType("text/plain");
            file.setSizeBytes(1);
            file.setUploadedBy(assignee);
            file.setUploadedAt(Instant.now());
            attachments.save(file);
            return saved.getId();
        });
    }

    private int count(String sql, Object... arguments) {
        return jdbc.queryForObject(sql, Integer.class, arguments);
    }

    private long statementsToDeleteAColumnOf(int cards) {
        return statementsToRemove(cards, column -> columnService.deleteColumn(owner, column));
    }

    private long statementsToHandOverAColumnOf(int cards) {
        return statementsToRemove(cards, column -> columnService.deleteColumnInto(owner, column, kept));
    }

    private long statementsToRemove(int cards, Consumer<Integer> removal) {
        Integer column = column("Full");
        for (int i = 0; i < cards; i++) {
            card("card " + i, column, null);
        }
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        removal.accept(column);

        assertThat(count("select count(*) from columns where id = ?", column)).isZero();
        return statistics.getPrepareStatementCount();
    }

    @Test
    @DisplayName("a column takes its cards and everything on them with it, and leaves the next column alone")
    void aColumnTakesItsCardsWithIt() {
        Integer first = card("first", doomed, null);
        Integer second = card("second", doomed, null);
        Integer survivor = card("survivor", kept, null);

        columnService.deleteColumn(owner, doomed);

        assertThat(count("select count(*) from columns where id = ?", doomed)).isZero();
        assertThat(count("select count(*) from task where id in (?, ?)", first, second)).isZero();
        for (String table : new String[] {"task_labels", "user_task", "subtasks", "task_comments", "task_attachments",
                "task_column_history", "task_activity"}) {
            assertThat(count("select count(*) from " + table + " where task_id in (?, ?)", first, second)).as(table).isZero();
            assertThat(count("select count(*) from " + table + " where task_id = ?", survivor)).as(table).isPositive();
        }
        verify(blobStore).remove("tasks/" + first + "/file");
        verify(blobStore).remove("tasks/" + second + "/file");
        verify(blobStore, never()).remove("tasks/" + survivor + "/file");
    }

    @Test
    @DisplayName("the feed keeps what happened to the cards, and says who deleted each one")
    void theFeedOutlivesTheCards() {
        card("first", doomed, null);
        card("second", doomed, null);

        columnService.deleteColumn(owner, doomed);

        assertThat(jdbc.queryForList("select task_title from task_activity where board_id = ? and type = 'DELETED' "
                + "and task_id is null and actor_id = ? order by task_title", String.class, boardId, owner.getId()))
                .containsExactly("first", "second");
        assertThat(count("select count(*) from task_activity where board_id = ? and type in ('CREATED', 'MOVED') "
                + "and task_id is null", boardId)).isEqualTo(4);
    }

    @Test
    @DisplayName("a parent and its child can go together, whichever was created first")
    void aParentAndItsChildGoTogether() {
        Integer elder = card("elder", doomed, null);
        card("child of elder", doomed, elder);
        Integer child = card("child of a younger parent", doomed, null);
        Integer younger = card("younger parent", doomed, null);
        jdbc.update("update task set parent_task_id = ? where id = ?", younger, child);

        columnService.deleteColumn(owner, doomed);

        assertThat(count("select count(*) from task where board_id = ?", boardId)).isZero();
        assertThat(count("select count(*) from columns where id = ?", doomed)).isZero();
    }

    @Test
    @DisplayName("a child in another column outlives its parent, and a child leaves its parent in place")
    void childrenElsewhereSurvive() {
        Integer parent = card("parent", doomed, null);
        Integer child = card("child", kept, parent);
        Integer keptParent = card("kept parent", kept, null);
        Integer doomedChild = card("doomed child", doomed, keptParent);
        int before = count("select version from task where id = ?", child);

        columnService.deleteColumn(owner, doomed);

        assertThat(count("select count(*) from task where id in (?, ?)", parent, doomedChild)).isZero();
        assertThat(count("select count(*) from task where id = ? and parent_task_id is null", child)).isEqualTo(1);
        assertThat(count("select count(*) from task where id = ?", keptParent)).isEqualTo(1);
        assertThat(count("select version from task where id = ?", child))
                .as("an edit that still believes in the parent has to be refused, not written back")
                .isGreaterThan(before);
    }

    @Test
    @DisplayName("a card that has moved on keeps its history of the column, by name")
    void strandedHistoryKeepsTheName() {
        Integer moved = card("moved on", doomed, null);
        jdbc.update("update task set column_id = ? where id = ?", kept, moved);

        columnService.deleteColumn(owner, doomed);

        assertThat(count("select count(*) from task_column_history where task_id = ? and column_id is null "
                + "and column_name = 'Doomed'", moved)).isEqualTo(1);
    }

    @Test
    @DisplayName("deleting one card takes the same things with it")
    void oneCardGoesTheSameWay() {
        Integer card = card("alone", doomed, null);
        Integer child = card("child", doomed, card);

        taskService.deleteTask(owner, card);

        assertThat(count("select count(*) from task where id = ?", card)).isZero();
        assertThat(count("select count(*) from task where id = ? and parent_task_id is null", child)).isEqualTo(1);
        assertThat(count("select count(*) from task_activity where board_id = ? and type = 'DELETED' and task_title = 'alone'",
                boardId)).isEqualTo(1);
        verify(blobStore).remove("tasks/" + card + "/file");
    }

    @Test
    @DisplayName("deleting a column into another moves its cards whole, and records each move")
    void aColumnHandsItsCardsOver() {
        Integer first = card("first", doomed, null);
        Integer second = card("second", doomed, first);
        int before = count("select version from task where id = ?", first);

        columnService.deleteColumnInto(owner, doomed, kept);

        assertThat(count("select count(*) from columns where id = ?", doomed)).isZero();
        assertThat(count("select count(*) from task where column_id = ? and id in (?, ?)", kept, first, second)).isEqualTo(2);
        assertThat(count("select version from task where id = ?", first)).isGreaterThan(before);
        assertThat(count("select count(*) from task where id = ? and parent_task_id = ?", second, first)).isEqualTo(1);
        for (String table : new String[] {"task_labels", "subtasks"}) {
            assertThat(count("select count(*) from " + table + " where task_id = ?", first)).as(table).isEqualTo(2);
        }
        for (String table : new String[] {"user_task", "task_comments", "task_attachments"}) {
            assertThat(count("select count(*) from " + table + " where task_id = ?", first)).as(table).isEqualTo(1);
        }
        assertThat(jdbc.queryForList("select column_name from task_column_history where task_id = ? order by history_order",
                String.class, first)).containsExactly("Doomed", "Kept");
        assertThat(count("select count(*) from task_activity where task_id = ? and type = 'MOVED' and detail = 'Kept' "
                + "and actor_id = ?", first, owner.getId())).isEqualTo(1);
        assertThat(count("select count(*) from task_activity where board_id = ? and type = 'DELETED'", boardId)).isZero();
        verify(blobStore, never()).remove(any());
    }

    @Test
    @DisplayName("a refused hand-over leaves the column and its cards alone")
    void aRefusedHandOverChangesNothing() {
        Integer card = card("stays", doomed, null);
        Integer elsewhere = transactions.execute(status -> {
            var other = boards.findWithMembersById(boardService.createBoard(owner, new CreateBoardRequest("Home")).id())
                    .orElseThrow();
            return columns.findByBoardOrderByPositionAsc(other).getFirst().getId();
        });

        assertThatThrownBy(() -> columnService.deleteColumnInto(owner, doomed, elsewhere))
                .isInstanceOf(GlobalException.class)
                .extracting(e -> ((GlobalException) e).getIdentifier()).isEqualTo(ExceptionIdentifier.BOARD_MISMATCH);
        assertThatThrownBy(() -> columnService.deleteColumnInto(owner, doomed, Integer.MAX_VALUE))
                .isInstanceOf(GlobalException.class)
                .extracting(e -> ((GlobalException) e).getIdentifier()).isEqualTo(ExceptionIdentifier.COLUMN_NOT_FOUND);
        assertThatThrownBy(() -> columnService.deleteColumnInto(owner, doomed, doomed))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(count("select count(*) from task where id = ? and column_id = ?", card, doomed)).isEqualTo(1);
    }

    @Test
    @DisplayName("two columns deleted into each other at once: one goes, the other keeps every card")
    void crossedHandOversDoNotDeadlock() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 10; round++) {
                Integer left = column("Left");
                Integer right = column("Right");
                Integer[] cards = {card("left card", left, null), card("right card", right, null)};
                var start = new CyclicBarrier(2);

                var outcomes = new ArrayList<Future<ExceptionIdentifier>>();
                for (Integer[] pair : new Integer[][] {{left, right}, {right, left}}) {
                    outcomes.add(pool.submit(() -> {
                        start.await(10, TimeUnit.SECONDS);
                        try {
                            columnService.deleteColumnInto(owner, pair[0], pair[1]);
                            return null;
                        } catch (GlobalException refused) {
                            return refused.getIdentifier();
                        }
                    }));
                }

                assertThat(Arrays.asList(outcomes.get(0).get(20, TimeUnit.SECONDS), outcomes.get(1).get(20, TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder(null, ExceptionIdentifier.COLUMN_NOT_FOUND);
                assertThat(count("select count(*) from task t join columns c on c.id = t.column_id where t.id in (?, ?)",
                        cards[0], cards[1])).isEqualTo(2);
            }
        }
    }

    @Test
    @DisplayName("each further card handed over costs its history entry and its feed entry")
    void theCostPerMovedCardIsTwoStatements() {
        long few = statementsToHandOverAColumnOf(3);
        long many = statementsToHandOverAColumnOf(13);

        assertThat(many - few).isEqualTo(20);
    }

    @Test
    @DisplayName("each further card costs its feed entry and nothing else")
    void theCostPerCardIsOneStatement() {
        long few = statementsToDeleteAColumnOf(3);
        long many = statementsToDeleteAColumnOf(13);

        assertThat(many - few).isEqualTo(10);
    }
}
