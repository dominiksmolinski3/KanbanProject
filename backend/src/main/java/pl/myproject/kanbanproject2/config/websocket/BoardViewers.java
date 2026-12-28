package pl.myproject.kanbanproject2.config.websocket;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pl.myproject.kanbanproject2.board.BoardService;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class BoardViewers {

    private record Viewers(Set<Integer> ids, Instant readAt) {

        boolean freshAt(Instant now) {
            return readAt.plus(StompSessionUsers.RECHECK_AFTER).isAfter(now);
        }

        Viewers with(Integer userId) {
            if (ids.contains(userId)) {
                return this;
            }
            var more = new HashSet<>(ids);
            more.add(userId);
            return new Viewers(Set.copyOf(more), readAt);
        }
    }

    private final Map<Integer, Viewers> boards = new ConcurrentHashMap<>();
    private final BoardService boardService;
    private final Clock clock;

    @Autowired
    public BoardViewers(BoardService boardService) {
        this(boardService, Clock.systemUTC());
    }

    BoardViewers(BoardService boardService, Clock clock) {
        this.boardService = boardService;
        this.clock = clock;
    }

    public boolean includes(Integer boardId, Integer userId) {
        Instant now = clock.instant();
        Viewers viewers = boards.get(boardId);
        if (viewers == null || !viewers.freshAt(now)) {
            viewers = boards.compute(boardId, (id, current) -> current != null && current.freshAt(now)
                    ? current
                    : new Viewers(Set.copyOf(boardService.viewerIds(id)), now));
            boards.values().removeIf(other -> !other.freshAt(now));
        }
        return viewers.ids().contains(userId);
    }

    // Without this a new member would get no frames until the list read before they joined expires.
    public void admit(Integer boardId, Integer userId) {
        boards.computeIfPresent(boardId, (id, viewers) -> viewers.with(userId));
    }

    int size() {
        return boards.size();
    }
}
