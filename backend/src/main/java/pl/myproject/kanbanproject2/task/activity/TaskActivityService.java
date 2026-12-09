package pl.myproject.kanbanproject2.task.activity;

import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.config.Paging;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.user.User;

@RequiredArgsConstructor
@Transactional
@Service
public class TaskActivityService {

    public static final int DEFAULT_PAGE_SIZE = Paging.DEFAULT_SIZE;
    public static final int MAX_PAGE_SIZE = Paging.MAX_SIZE;

    private final TaskActivityRepository repository;
    private final TaskActivityMapper mapper;
    private final BoardService boardService;

    public TaskActivityResults feed(User caller, Integer boardId, Integer page, Integer size) {
        var paging = Paging.of(page, size, ExceptionIdentifier.INVALID_ACTIVITY_REQUEST);

        var board = boardService.resolve(caller, boardId);
        var found = repository.findByBoardOrderByOccurredAtDescIdDesc(
                board, paging.request());

        return new TaskActivityResults(
                found.getContent().stream().map(mapper).toList(),
                paging.page(),
                paging.size(),
                found.getTotalElements(),
                found.getTotalPages());
    }
}
