package pl.myproject.kanbanproject2.database;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;
import pl.myproject.kanbanproject2.board.BoardMapper;
import pl.myproject.kanbanproject2.board.BoardRepository;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.board.CreateBoardRequest;
import pl.myproject.kanbanproject2.task.Task;
import pl.myproject.kanbanproject2.task.TaskRepository;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.UserMapper;
import pl.myproject.kanbanproject2.user.UserRepository;
import pl.myproject.kanbanproject2.user.UserService;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringJUnitConfig(DatabaseTestConfiguration.class)
@Import({BoardService.class, BoardMapper.class, UserService.class, UserMapper.class})
class MemberRemovalDatabaseTest {

    @Autowired
    private BoardService boardService;

    @Autowired
    private BoardRepository boards;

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
    private User leaver;
    private User colleague;

    @BeforeEach
    void people() {
        owner = account("owner");
        leaver = account("leaver");
        colleague = account("colleague");
    }

    private User account(String name) {
        return transactions.execute(status -> {
            var user = new User(name, name + "-" + UUID.randomUUID() + "@example.test", "hashed");
            user.setEnabled(true);
            return users.save(user);
        });
    }

    private Integer board() {
        Integer id = transactions.execute(status -> boardService.createBoard(owner, new CreateBoardRequest("Work")).id());
        for (User member : List.of(leaver, colleague)) {
            transactions.executeWithoutResult(status ->
                    boardService.addAcceptedMember(boards.findWithMembersById(id).orElseThrow(), member));
        }
        return id;
    }

    private Integer card(Integer board, User... assignees) {
        return transactions.execute(status -> {
            var card = new Task();
            card.setTitle("card");
            card.setBoard(boards.findWithMembersById(board).orElseThrow());
            card.getUsers().addAll(List.of(assignees));
            return tasks.save(card).getId();
        });
    }

    private List<Integer> assignees(Integer card) {
        return jdbc.queryForList("select user_id from user_task where task_id = ? order by user_id", Integer.class, card);
    }

    private int version(Integer card) {
        return jdbc.queryForObject("select version from task where id = ?", Integer.class, card);
    }

    @Test
    @DisplayName("a removed member comes off their cards on that board, and an edit that still saw them there is refused")
    void theirCardsAreFreed() {
        Integer board = board();
        Integer alone = card(board, leaver);
        Integer shared = card(board, leaver, colleague);
        int aloneBefore = version(alone);
        int sharedBefore = version(shared);

        boardService.removeMember(owner, board, leaver.getId());

        assertThat(assignees(alone)).isEmpty();
        assertThat(assignees(shared)).containsExactly(colleague.getId());
        assertThat(version(alone)).isGreaterThan(aloneBefore);
        assertThat(version(shared)).isGreaterThan(sharedBefore);
    }

    @Test
    @DisplayName("cards the member was not on, and their cards on another board, stay as they were")
    void otherCardsStay() {
        Integer board = board();
        Integer colleagues = card(board, colleague);
        Integer elsewhere = card(board(), leaver);
        int colleaguesBefore = version(colleagues);
        int elsewhereBefore = version(elsewhere);

        boardService.removeMember(owner, board, leaver.getId());

        assertThat(assignees(colleagues)).containsExactly(colleague.getId());
        assertThat(assignees(elsewhere)).containsExactly(leaver.getId());
        assertThat(version(colleagues)).isEqualTo(colleaguesBefore);
        assertThat(version(elsewhere)).isEqualTo(elsewhereBefore);
    }

    @Test
    @DisplayName("only the member's own cards are read, however full the board is")
    void onlyTheirCardsAreRead() {
        Integer board = board();
        card(board, leaver);
        card(board, leaver, colleague);
        for (int i = 0; i < 10; i++) {
            card(board, colleague);
        }
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        boardService.removeMember(owner, board, leaver.getId());

        assertThat(statistics.getEntityStatistics(Task.class.getName()).getLoadCount()).isEqualTo(2);
    }
}
