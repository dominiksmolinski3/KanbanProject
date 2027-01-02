package pl.myproject.kanbanproject2.layout.column;

import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import pl.myproject.kanbanproject2.board.Board;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.board.event.BoardEventPublisher;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.task.TaskService;
import pl.myproject.kanbanproject2.task.history.TaskColumnHistoryRepository;
import pl.myproject.kanbanproject2.user.User;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@RequiredArgsConstructor
@Transactional
@Service
public class ColumnService {

    private final ColumnRepository columnRepository;
    private final ColumnMapper columnMapper;
    private final TaskService taskService;
    private final BoardService boardService;
    private final BoardEventPublisher boardEvents;
    private final TaskColumnHistoryRepository taskColumnHistoryRepository;

    public List<ColumnDto> getAllColumns(User caller, Integer boardId) {
        var board = boardService.resolve(caller, boardId);
        return columnRepository.findByBoardOrderByPositionAsc(board).stream()
                .map(columnMapper).toList();
    }

    public ColumnDto addNewColumn(User caller, Integer boardId, CreateColumnRequest request) {
        var board = boardService.resolve(caller, boardId);
        boardService.requireWritable(caller, board);

        var column = new BoardColumn();
        column.setName(request.name());
        column.setWipLimit(request.wipLimit());
        column.setBoard(board);
        column.setPosition(request.position() != null
                ? request.position()
                : nextPosition(board));
        var created = columnRepository.save(column);
        boardEvents.columnsChanged(created.getBoard());
        return columnMapper.apply(created);
    }

    private ColumnDto saveAndAnnounce(BoardColumn column) {
        var saved = columnRepository.save(column);
        boardEvents.columnsChanged(saved.getBoard());
        return columnMapper.apply(saved);
    }

    private int nextPosition(Board board) {
        return columnRepository.findMaxPosition(board).orElse(0) + 1;
    }

    public ColumnDto patchColumn(User caller, PatchColumnRequest columnDto, Integer id) {
        var existingColumn = findColumn(caller, id);
        boardService.requireWritable(caller, existingColumn.getBoard());

        if (columnDto.name() != null) {
            existingColumn.setName(columnDto.name());
        }
        if (columnDto.wipLimit() != null) {
            existingColumn.setWipLimit(columnDto.wipLimit());
        }
        if (columnDto.position() != null) {
            existingColumn.setPosition(columnDto.position());
        }
        return saveAndAnnounce(existingColumn);
    }

    public void deleteColumn(User caller, Integer id) {
        var column = findColumn(caller, id);
        boardService.requireWritable(caller, column.getBoard());
        // Locked before tasks is first read: a card moved or created in it concurrently then waits and finds the column gone.
        columnRepository.lockForDelete(id);

        // Cleared before the deletes: BoardColumn.tasks cascades ALL, so a flush would re-persist tasks already deleted.
        if (column.getTasks() != null) {
            var tasks = List.copyOf(column.getTasks());
            column.getTasks().clear();
            taskService.deleteTasks(caller, column.getBoard(), tasks);
        }

        remove(column);
    }

    public void deleteColumnInto(User caller, Integer id, Integer targetId) {
        if (id.equals(targetId)) {
            throw new IllegalArgumentException("A column cannot hand its cards to itself");
        }
        var column = findColumn(caller, id);
        var target = findColumn(caller, targetId);
        boardService.requireWritable(caller, column.getBoard());
        boardService.requireSameBoard(column.getBoard(), target.getBoard());

        var locked = columnRepository.lockAllForDelete(List.of(id, targetId));
        for (Integer wanted : List.of(id, targetId)) {
            if (!locked.contains(wanted)) {
                throw columnNotFound(wanted);
            }
        }

        var tasks = List.copyOf(column.getTasks());
        column.getTasks().clear();
        taskService.moveTasks(caller, tasks, target);

        remove(column);
    }

    private void remove(BoardColumn column) {
        taskColumnHistoryRepository.detachFromColumn(column);

        column.getBoard().forgetFlowColumn(column);

        columnRepository.delete(column);
        boardEvents.columnsChanged(column.getBoard());
    }

    public ColumnDto getColumnById(User caller, Integer id) {
        return columnMapper.apply(findColumn(caller, id));
    }

    public ColumnDto updateColumnPosition(User caller, Integer id, Integer position) {
        var column = findColumn(caller, id);
        boardService.requireWritable(caller, column.getBoard());
        column.setPosition(position);
        return saveAndAnnounce(column);
    }

    public List<ColumnDto> reorderColumns(User caller, List<Integer> orderedIds) {
        if (orderedIds.size() != Set.copyOf(orderedIds).size()) {
            throw new GlobalException(ExceptionIdentifier.INVALID_REORDER,
                    "The same column appears more than once in the requested order");
        }

        var columns = findColumns(caller, orderedIds);
        boardService.requireWritable(caller, columns.get(0).getBoard());
        columns.forEach(column -> boardService.requireSameBoard(columns.get(0).getBoard(), column.getBoard()));

        var reordered = new ArrayList<ColumnDto>(columns.size());
        for (int position = 0; position < columns.size(); position++) {
            var column = columns.get(position);
            column.setPosition(position);
            reordered.add(saveAndAnnounce(column));
        }
        return reordered;
    }

    private BoardColumn findColumn(User caller, Integer id) {
        return requireVisible(caller, id, columnRepository.findById(id).orElse(null));
    }

    private List<BoardColumn> findColumns(User caller, List<Integer> ids) {
        var byId = columnRepository.findAllById(ids).stream().collect(Collectors.toMap(BoardColumn::getId, Function.identity()));
        return ids.stream().map(id -> requireVisible(caller, id, byId.get(id))).toList();
    }

    private BoardColumn requireVisible(User caller, Integer id, BoardColumn column) {
        if (column == null || !column.getBoard().isVisibleTo(caller)) {
            throw columnNotFound(id);
        }
        return column;
    }

    private GlobalException columnNotFound(Integer id) {
        return new GlobalException(ExceptionIdentifier.COLUMN_NOT_FOUND,
                "Column not found with id: " + id);
    }
}
