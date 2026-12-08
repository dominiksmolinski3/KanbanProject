package pl.myproject.kanbanproject2.database;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;
import pl.myproject.kanbanproject2.board.BoardMapper;
import pl.myproject.kanbanproject2.board.BoardRepository;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.board.CreateBoardRequest;
import pl.myproject.kanbanproject2.layout.column.BoardColumn;
import pl.myproject.kanbanproject2.layout.column.ColumnRepository;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.UserRepository;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringJUnitConfig(DatabaseTestConfiguration.class)
@Import({BoardService.class, BoardMapper.class})
class ColumnDeleteRaceDatabaseTest {

    private static final long HOLD_MILLIS = 400;

    @Autowired
    private BoardService boardService;

    @Autowired
    private BoardRepository boards;

    @Autowired
    private UserRepository users;

    @Autowired
    private ColumnRepository columns;

    @Autowired
    private TransactionTemplate transactions;

    private Integer freshColumn() {
        return transactions.execute(status -> {
            var owner = new User("owner", "owner-" + UUID.randomUUID() + "@example.test", "hashed");
            owner.setEnabled(true);
            users.save(owner);
            var board = boards.findWithMembersById(boardService.createBoard(owner, new CreateBoardRequest("Work")).id())
                    .orElseThrow();
            var column = new BoardColumn();
            column.setName("Doomed");
            column.setPosition(99);
            column.setBoard(board);
            return columns.save(column).getId();
        });
    }

    @Test
    @DisplayName("a move that arrives while the column is being deleted waits, then finds it gone")
    void aMoveWaitsForTheDeleteAndFindsNothing() throws Exception {
        var id = freshColumn();
        var events = new CopyOnWriteArrayList<String>();
        var deleteHoldsTheLock = new CountDownLatch(1);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var delete = pool.submit(() -> transactions.executeWithoutResult(status -> {
                columns.lockForDelete(id);
                deleteHoldsTheLock.countDown();
                pause();
                columns.deleteById(id);
                columns.flush();
                events.add("delete committing");
            }));
            assertThat(deleteHoldsTheLock.await(10, TimeUnit.SECONDS)).isTrue();
            var move = pool.submit(() -> transactions.execute(status -> {
                Optional<Integer> locked = columns.lockAgainstDelete(id);
                events.add("move locked");
                return locked;
            }));

            delete.get(10, TimeUnit.SECONDS);
            assertThat(move.get(10, TimeUnit.SECONDS)).isEmpty();
        }
        assertThat(events).containsExactly("delete committing", "move locked");
    }

    @Test
    @DisplayName("a delete that arrives while a card is moving in waits for the move to commit")
    void aDeleteWaitsForTheMove() throws Exception {
        var id = freshColumn();
        var events = new CopyOnWriteArrayList<String>();
        var moveHoldsTheLock = new CountDownLatch(1);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var move = pool.submit(() -> transactions.executeWithoutResult(status -> {
                assertThat(columns.lockAgainstDelete(id)).contains(id);
                moveHoldsTheLock.countDown();
                pause();
                events.add("move committing");
            }));
            assertThat(moveHoldsTheLock.await(10, TimeUnit.SECONDS)).isTrue();
            var delete = pool.submit(() -> transactions.execute(status -> {
                Optional<Integer> locked = columns.lockForDelete(id);
                events.add("delete locked");
                return locked;
            }));

            move.get(10, TimeUnit.SECONDS);
            assertThat(delete.get(10, TimeUnit.SECONDS)).contains(id);
        }
        assertThat(events).containsExactly("move committing", "delete locked");
    }

    private static void pause() {
        try {
            Thread.sleep(HOLD_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
