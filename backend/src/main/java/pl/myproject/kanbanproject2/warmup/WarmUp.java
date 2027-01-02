package pl.myproject.kanbanproject2.warmup;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import pl.myproject.kanbanproject2.board.BoardRepository;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.layout.column.ColumnService;
import pl.myproject.kanbanproject2.layout.row.RowService;
import pl.myproject.kanbanproject2.task.TaskService;
import pl.myproject.kanbanproject2.user.User;

import java.time.Duration;
import java.util.List;

@Slf4j
@Component
@EnableConfigurationProperties(WarmUpProperties.class)
@RequiredArgsConstructor
class WarmUp implements ApplicationRunner {

    private final WarmUpProperties properties;
    private final BoardRepository boardRepository;
    private final BoardService boardService;
    private final ColumnService columnService;
    private final RowService rowService;
    private final TaskService taskService;
    private final ObjectMapper objectMapper;

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.enabled()) {
            return;
        }
        long started = System.nanoTime();
        int rounds = 0;
        try {
            var board = boardRepository.findFullest().orElse(null);
            if (board == null) {
                log.info("No board to warm up on");
                return;
            }
            while (System.nanoTime() - started < properties.duration().toNanos()) {
                read(board.getOwner(), board.getId());
                rounds++;
            }
            log.info("Warmed up with {} board reads in {} ms", rounds, Duration.ofNanos(System.nanoTime() - started).toMillis());
        } catch (RuntimeException | JsonProcessingException e) {
            log.warn("Warm-up stopped after {} board reads; taking traffic cold", rounds, e);
        }
    }

    private void read(User owner, Integer boardId) throws JsonProcessingException {
        for (Object answer : List.of(
                boardService.myBoards(owner),
                columnService.getAllColumns(owner, boardId),
                rowService.getAllRows(owner, boardId),
                taskService.getAllTasks(owner, boardId))) {
            objectMapper.writeValueAsBytes(answer);
        }
    }
}
