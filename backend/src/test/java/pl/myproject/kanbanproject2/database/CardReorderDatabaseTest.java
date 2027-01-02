package pl.myproject.kanbanproject2.database;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import pl.myproject.kanbanproject2.layout.column.ColumnRepository;
import pl.myproject.kanbanproject2.task.DeadlineNotifier;
import pl.myproject.kanbanproject2.task.Task;
import pl.myproject.kanbanproject2.task.TaskDto;
import pl.myproject.kanbanproject2.task.TaskMapper;
import pl.myproject.kanbanproject2.task.TaskRepository;
import pl.myproject.kanbanproject2.task.TaskService;
import pl.myproject.kanbanproject2.task.activity.TaskActivityRecorder;
import pl.myproject.kanbanproject2.task.attachment.TaskAttachmentService;
import pl.myproject.kanbanproject2.task.comment.TaskCommentService;
import pl.myproject.kanbanproject2.task.history.TaskColumnHistoryMapper;
import pl.myproject.kanbanproject2.task.subtask.SubTask;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.UserMapper;
import pl.myproject.kanbanproject2.user.UserRepository;
import pl.myproject.kanbanproject2.user.UserService;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringJUnitConfig(DatabaseTestConfiguration.class)
@Import({TaskService.class, TaskMapper.class, TaskColumnHistoryMapper.class, TaskActivityRecorder.class,
        BoardService.class, BoardMapper.class, UserService.class, UserMapper.class})
class CardReorderDatabaseTest {

    @MockitoBean
    private DeadlineNotifier deadlineNotifier;

    @MockitoBean
    private TaskAttachmentService attachmentService;

    @MockitoBean
    private TaskCommentService commentService;

    @MockitoBean
    private BoardEventPublisher boardEvents;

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
    private UserRepository users;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private User account(String name) {
        return transactions.execute(status -> {
            var user = new User(name, name + "-" + UUID.randomUUID() + "@example.test", "hashed");
            user.setEnabled(true);
            return users.save(user);
        });
    }

    private List<Integer> cellOf(User owner, int cards) {
        return transactions.execute(status -> {
            var board = boards.findWithMembersById(boardService.createBoard(owner, new CreateBoardRequest("Work")).id())
                    .orElseThrow();
            var column = columns.findByBoardOrderByPositionAsc(board).getFirst();
            var ids = new ArrayList<Integer>();
            for (int i = 0; i < cards; i++) {
                var card = new Task();
                card.setTitle("card " + i);
                card.setBoard(board);
                card.setColumn(column);
                card.setPosition(i);
                card.setLabels(Set.of("label " + i));
                card.setUsers(Set.of(users.findById(owner.getId()).orElseThrow()));
                var step = new SubTask();
                step.setTitle("step");
                step.setTask(card);
                card.getSubTasks().add(step);
                ids.add(tasks.save(card).getId());
            }
            return ids;
        });
    }

    private User member(Integer card) {
        var member = account("member");
        transactions.executeWithoutResult(status -> boardService.addAcceptedMember(
                tasks.findById(card).orElseThrow().getBoard(), member));
        return member;
    }

    private long statementsToReverse(int cards, boolean asMember) {
        var owner = account("owner");
        var reversed = cellOf(owner, cards).reversed();
        var caller = asMember ? member(reversed.getFirst()) : owner;
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        taskService.reorderTasks(caller, reversed);

        return statistics.getPrepareStatementCount();
    }

    @Test
    @DisplayName("the new order is stored, and the answer carries each card whole and in that order")
    void theNewOrderIsStored() {
        var owner = account("owner");
        var ids = cellOf(owner, 3);
        var wanted = List.of(ids.get(2), ids.get(0), ids.get(1));

        var answer = taskService.reorderTasks(owner, wanted);

        assertThat(answer).extracting(TaskDto::id).containsExactlyElementsOf(wanted);
        assertThat(answer).extracting(TaskDto::position).containsExactly(0, 1, 2);
        assertThat(answer).allSatisfy(card -> {
            assertThat(card.labels()).hasSize(1);
            assertThat(card.userIds()).containsExactly(owner.getId());
            assertThat(card.openSubtasks()).isEqualTo(1);
        });
        for (int position = 0; position < wanted.size(); position++) {
            assertThat(tasks.findById(wanted.get(position)).orElseThrow().getPosition()).isEqualTo(position);
        }
    }

    @ParameterizedTest(name = "as a member: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("a full cell costs no more statements than a short one, for the owner and for a member")
    void theCostDoesNotGrowWithTheCell(boolean asMember) {
        long shortCell = statementsToReverse(4, asMember);

        assertThat(statementsToReverse(40, asMember)).isEqualTo(shortCell);
        assertThat(shortCell).isLessThan(12);
    }
}
