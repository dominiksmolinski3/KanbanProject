package pl.myproject.kanbanproject2.database;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;
import pl.myproject.kanbanproject2.board.BoardDto;
import pl.myproject.kanbanproject2.board.BoardMapper;
import pl.myproject.kanbanproject2.board.BoardMemberDto;
import pl.myproject.kanbanproject2.board.BoardRepository;
import pl.myproject.kanbanproject2.board.BoardRole;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.board.CreateBoardRequest;
import pl.myproject.kanbanproject2.task.Task;
import pl.myproject.kanbanproject2.task.TaskRepository;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.UserRepository;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringJUnitConfig(DatabaseTestConfiguration.class)
@Import({BoardService.class, BoardMapper.class})
class BoardListDatabaseTest {

    @Autowired
    private BoardService boardService;

    @Autowired
    private BoardRepository boards;

    @Autowired
    private UserRepository users;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private TransactionTemplate transactions;

    private User account(String name) {
        return transactions.execute(status -> {
            var user = new User(name, name + "-" + UUID.randomUUID() + "@example.test", "hashed");
            user.setEnabled(true);
            return users.save(user);
        });
    }

    private Integer board(User owner, String name, User guest, BoardRole role) {
        return transactions.execute(status -> {
            var board = boards.findWithMembersById(boardService.createBoard(owner, new CreateBoardRequest(name)).id())
                    .orElseThrow();
            boardService.addAcceptedMember(board, guest, role);
            return board.getId();
        });
    }

    @Test
    @DisplayName("a board's viewers are its owner and its members, each once, and a board that is gone has none")
    void theViewersOfABoard() {
        var owner = account("owner");
        var guest = account("guest");
        Integer shared = board(owner, "Shared", guest, BoardRole.VIEWER);
        board(guest, "Elsewhere", account("stranger"), BoardRole.MEMBER);

        assertThat(boardService.viewerIds(shared)).containsExactlyInAnyOrder(owner.getId(), guest.getId());

        transactions.executeWithoutResult(status -> boardService.removeMember(owner, shared, guest.getId()));
        assertThat(boardService.viewerIds(shared)).containsExactly(owner.getId());
        assertThat(boardService.viewerIds(Integer.MAX_VALUE)).isEmpty();
    }

    @Test
    @DisplayName("the board list gives each board its own roles, the same ones the single-board read gives")
    void theListCarriesEachBoardsRoles() {
        var owner = account("owner");
        var guest = account("guest");
        Integer readOnly = board(owner, "Read only", guest, BoardRole.VIEWER);
        Integer shared = board(owner, "Shared", guest, BoardRole.MEMBER);

        List<BoardDto> listed = transactions.execute(status -> boardService.myBoards(guest));

        assertThat(listed).extracting(BoardDto::id).containsExactly(readOnly, shared);
        assertThat(listed).extracting(BoardDto::role).containsExactly(BoardRole.VIEWER, BoardRole.MEMBER);
        assertThat(listed.get(0).members())
                .filteredOn(member -> member.id().equals(guest.getId()))
                .extracting(BoardMemberDto::role)
                .containsExactly(BoardRole.VIEWER);
        for (BoardDto board : listed) {
            BoardDto alone = transactions.execute(status -> boardService.getBoard(guest, board.id()));
            assertThat(board).isEqualTo(alone);
        }
    }

    @Test
    @DisplayName("an account on no board yet lists nothing")
    void nobodysBoardsIsAnEmptyList() {
        var newcomer = account("newcomer");

        List<BoardDto> listed = transactions.execute(status -> boardService.myBoards(newcomer));

        assertThat(listed).isEmpty();
    }

    @Test
    @DisplayName("the people you share a board with are its owner and its members, whichever of them you are, and nobody else")
    void peersShareABoard() {
        var me = account("me");
        var myGuest = account("my-guest");
        var myHost = account("my-host");
        var fellowGuest = account("fellow-guest");
        var stranger = account("stranger");
        var strangersGuest = account("strangers-guest");
        board(me, "Mine", myGuest, BoardRole.VIEWER);
        Integer hosted = board(myHost, "Theirs", me, BoardRole.MEMBER);
        transactions.executeWithoutResult(status -> boardService.addAcceptedMember(
                boards.findWithMembersById(hosted).orElseThrow(), fellowGuest, BoardRole.MEMBER));
        board(stranger, "Elsewhere", strangersGuest, BoardRole.MEMBER);
        List<Integer> everyone = Stream.of(myGuest, myHost, fellowGuest, stranger, strangersGuest)
                .map(User::getId).toList();

        assertThat(boardService.peersAmong(me, everyone))
                .containsExactlyInAnyOrder(myGuest.getId(), myHost.getId(), fellowGuest.getId());
        assertThat(boardService.peersAmong(me, List.of(myHost.getId(), stranger.getId())))
                .containsExactly(myHost.getId());
        assertThat(boardService.peersAmong(stranger, List.of(me.getId(), myGuest.getId()))).isEmpty();
        assertThat(boardService.shareABoard(me, fellowGuest.getId())).isTrue();
        assertThat(boardService.shareABoard(me, stranger.getId())).isFalse();
    }

    @Test
    @DisplayName("the board with the most cards is found with its owner, and an empty one is not preferred to it")
    void theFullestBoard() {
        var owner = account("owner");
        board(owner, "Empty", account("guest"), BoardRole.MEMBER);
        Integer full = board(owner, "Full", account("guest"), BoardRole.MEMBER);
        transactions.executeWithoutResult(status -> {
            var board = boards.findWithMembersById(full).orElseThrow();
            for (int i = 0; i < 200; i++) {
                var card = new Task();
                card.setTitle("card " + i);
                card.setBoard(board);
                tasks.save(card);
            }
        });

        var fullest = boards.findFullest().orElseThrow();

        assertThat(fullest.getId()).isEqualTo(full);
        assertThat(fullest.getOwner().getUsername()).isEqualTo(owner.getUsername());
    }
}
