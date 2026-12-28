package pl.myproject.kanbanproject2.task;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.openapitools.jackson.nullable.JsonNullable;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import pl.myproject.kanbanproject2.board.event.BoardEventPublisher;
import pl.myproject.kanbanproject2.board.Board;
import pl.myproject.kanbanproject2.board.TenancyFixtures;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.layout.column.BoardColumn;
import pl.myproject.kanbanproject2.layout.column.ColumnRepository;
import pl.myproject.kanbanproject2.layout.row.Row;
import pl.myproject.kanbanproject2.layout.row.RowRepository;
import pl.myproject.kanbanproject2.task.activity.TaskActivityRecorder;
import pl.myproject.kanbanproject2.task.attachment.TaskAttachmentService;
import pl.myproject.kanbanproject2.task.history.TaskColumnHistoryMapper;
import pl.myproject.kanbanproject2.task.history.TaskColumnHistoryRepository;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.UserRepository;
import pl.myproject.kanbanproject2.user.UserService;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class TaskServiceRequestBindingTest {
    private TaskRepository taskRepository;
    private ColumnRepository columnRepository;
    private RowRepository rowRepository;
    private TaskColumnHistoryRepository historyRepository;
    private TaskService taskService;
    private User caller;
    private Board board;

    @BeforeEach
    void setUp() {
        var tenant = TenancyFixtures.tenant();
        caller = tenant.caller();
        board = tenant.board();
        taskRepository = Mockito.mock(TaskRepository.class);
        columnRepository = Mockito.mock(ColumnRepository.class);
        when(columnRepository.lockAgainstDelete(any())).thenAnswer(call -> Optional.of(call.getArgument(0)));
        rowRepository = Mockito.mock(RowRepository.class);
        historyRepository = Mockito.mock(TaskColumnHistoryRepository.class);

        when(taskRepository.save(any(Task.class))).thenAnswer(call -> call.getArgument(0));
        when(historyRepository.findByTaskOrderByChangedAtDesc(any())).thenReturn(List.of());

        taskService = new TaskService(
                taskRepository,
                Mockito.mock(UserRepository.class),
                new TaskMapper(),
                Mockito.mock(UserService.class),
                historyRepository,
                Mockito.mock(TaskColumnHistoryMapper.class),
                columnRepository,
                rowRepository,
                tenant.boardService(),
                Mockito.mock(DeadlineNotifier.class),
                Mockito.mock(TaskAttachmentService.class),
                Mockito.mock(TaskActivityRecorder.class), mock(BoardEventPublisher.class),
                mock(pl.myproject.kanbanproject2.task.comment.TaskCommentService.class));
    }

    @Test
    @DisplayName("an explicitly null row leaves the task without a swimlane on a board that has none")
    void clearsTheRowWhenItIsSentAsNull() {
        Task task = existingTask(1);
        task.setRow(row(9));

        TaskDto patched = taskService.patchTask(caller, 1, patch(b -> b.row = JsonNullable.of(null)));

        assertThat(patched.rowId()).isNull();
    }

    @Test
    @DisplayName("a row left out of the body leaves the swimlane alone")
    void leavesTheRowAloneWhenItIsAbsent() {
        Task task = existingTask(1);
        task.setRow(row(9));

        TaskDto patched = taskService.patchTask(caller, 1, patch(b -> b.title = JsonNullable.of("renamed")));

        assertThat(patched.rowId()).isEqualTo(9);
        assertThat(patched.title()).isEqualTo("renamed");
    }

    @Test
    @DisplayName("clearing the deadline clears the expired flag the scheduler can no longer reach")
    void clearingTheDeadlineClearsExpired() {
        Task task = existingTask(1);
        task.setDeadline(Instant.now().minus(Duration.ofDays(2)));
        task.setExpired(true);

        TaskDto patched = taskService.patchTask(caller, 1, patch(b -> b.deadline = JsonNullable.of(null)));

        assertThat(patched.deadline()).isNull();
        assertThat(patched.expired()).isFalse();
    }

    @Test
    @DisplayName("an unknown column id is a 404, not a foreign-key violation at flush time")
    void unknownColumnIsNotFound() {
        existingTask(1);
        when(columnRepository.findById(404)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.patchTask(caller, 1, patch(b -> b.column = JsonNullable.of(new IdRef(404)))))
                .isInstanceOf(GlobalException.class)
                .extracting(e -> ((GlobalException) e).getIdentifier())
                .isEqualTo(ExceptionIdentifier.COLUMN_NOT_FOUND);
    }

    @Test
    @DisplayName("a blank title is rejected rather than written over the existing one")
    void rejectsABlankTitle() {
        existingTask(1);

        assertThatThrownBy(() -> taskService.patchTask(caller, 1, patch(b -> b.title = JsonNullable.of("   "))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a created task starts uncompleted with a generated id, whatever the caller sends")
    void createIgnoresFieldsTheRequestCannotCarry() {
        when(columnRepository.findById(2)).thenReturn(Optional.of(column(2)));

        TaskDto created = taskService.addTask(caller, null, new CreateTaskRequest(
                "new task", null, null, null, Set.of("bug"), new IdRef(2), null));

        assertThat(created.id()).isNull();
        assertThat(created.completed()).isFalse();
        assertThat(created.position()).isEqualTo(1);
        assertThat(created.columnId()).isEqualTo(2);
        assertThat(created.labels()).containsExactly("bug");
    }

    @Test
    @DisplayName("a patch carrying the version it was based on is applied")
    void appliesWhenTheVersionStillMatches() {
        Task task = existingTask(1);
        task.setVersion(4);

        TaskDto patched = taskService.patchTask(caller, 1,
                patch(b -> { b.title = JsonNullable.of("renamed"); b.version = 4; }));

        assertThat(patched.title()).isEqualTo("renamed");
    }

    @Test
    @DisplayName("a patch whose version is behind the task is refused as a conflict, not applied")
    void refusesAStaleVersion() {
        Task task = existingTask(1);
        task.setVersion(5);

        assertThatThrownBy(() -> taskService.patchTask(caller, 1,
                patch(b -> { b.title = JsonNullable.of("renamed"); b.version = 3; })))
                .isInstanceOf(ObjectOptimisticLockingFailureException.class);
        assertThat(task.getTitle()).isEqualTo("original");
    }

    @Test
    @DisplayName("a patch with no version skips the check, so a drag is unaffected")
    void skipsTheCheckWhenNoVersionIsSent() {
        Task task = existingTask(1);
        task.setVersion(7);

        TaskDto patched = taskService.patchTask(caller, 1, patch(b -> b.position = JsonNullable.of(2)));

        assertThat(patched.position()).isEqualTo(2);
        assertThat(patched.version()).isEqualTo(7);
    }

    @Test
    @DisplayName("every label route refuses an over-long label, and nothing is saved")
    void everyLabelRouteChecksTheLabels() {
        Task task = existingTask(1);
        task.setLabels(new java.util.HashSet<>(Set.of("kept")));
        String overlong = "x".repeat(TaskLabels.MAX_LENGTH + 1);

        List<Runnable> routes = List.of(
                () -> taskService.updateTaskLabels(caller, 1, Set.of(overlong)),
                () -> taskService.patchTask(caller, 1, patch(p -> p.labels = JsonNullable.of(Set.of(overlong)))),
                () -> taskService.addTask(caller, null, new CreateTaskRequest(
                        "t", null, null, null, Set.of(overlong), null, null)));
        for (Runnable route : routes) {
            assertThatThrownBy(route::run)
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.INVALID_LABELS);
        }

        assertThat(task.getLabels()).containsExactly("kept");
        Mockito.verify(taskRepository, Mockito.never()).save(any());
    }

    @Test
    @DisplayName("adding one label past the limit is refused and leaves the task's labels as they were")
    void addingPastTheLimitIsRefused() {
        Task task = existingTask(1);
        var full = new java.util.HashSet<String>();
        for (int i = 0; i < TaskLabels.MAX_COUNT; i++) {
            full.add("l" + i);
        }
        task.setLabels(full);

        var oneTooMany = new java.util.HashSet<>(full);
        oneTooMany.add("one-too-many");
        assertThatThrownBy(() -> taskService.updateTaskLabels(caller, 1, oneTooMany))
                .isInstanceOf(GlobalException.class);
        assertThat(task.getLabels()).hasSize(TaskLabels.MAX_COUNT).doesNotContain("one-too-many");
    }

    private Task existingTask(int id) {
        Task task = new Task();
        task.setId(id);
        task.setTitle("original");
        task.setPosition(1);
        task.setBoard(board);
        when(taskRepository.findById(id)).thenReturn(Optional.of(task));
        return task;
    }

    private BoardColumn column(int id) {
        BoardColumn column = new BoardColumn();
        column.setId(id);
        column.setName("Doing");
        column.setBoard(board);
        return column;
    }

    private Row row(int id) {
        Row row = new Row();
        row.setId(id);
        row.setName("Team A");
        row.setBoard(board);
        return row;
    }

    private static PatchTaskRequest patch(java.util.function.Consumer<PatchBuilder> customiser) {
        PatchBuilder builder = new PatchBuilder();
        customiser.accept(builder);
        return new PatchTaskRequest(builder.title, builder.description, builder.position,
                builder.deadline, builder.labels, builder.column, builder.row, builder.version);
    }

    private static final class PatchBuilder {
        JsonNullable<String> title = JsonNullable.undefined();
        JsonNullable<String> description = JsonNullable.undefined();
        JsonNullable<Integer> position = JsonNullable.undefined();
        JsonNullable<Instant> deadline = JsonNullable.undefined();
        JsonNullable<Set<String>> labels = JsonNullable.undefined();
        JsonNullable<IdRef> column = JsonNullable.undefined();
        JsonNullable<IdRef> row = JsonNullable.undefined();
        Integer version = null;
    }
}
