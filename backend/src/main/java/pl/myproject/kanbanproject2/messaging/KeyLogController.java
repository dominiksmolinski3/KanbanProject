package pl.myproject.kanbanproject2.messaging;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import pl.myproject.kanbanproject2.user.User;

import java.util.List;

@RestController
@RequestMapping("/crypto/log")
@RequiredArgsConstructor
public class KeyLogController {

    private final LogService log;

    @GetMapping("/head")
    public ResponseEntity<LogHeadDto> head(@AuthenticationPrincipal User caller) {
        return ResponseEntity.ok(log.head());
    }

    @GetMapping("/consistency")
    public ResponseEntity<LogConsistencyDto> consistency(@AuthenticationPrincipal User caller, @RequestParam long from,
                                                         @RequestParam long to) {
        return ResponseEntity.ok(log.consistency(from, to));
    }

    @GetMapping("/keys")
    public ResponseEntity<List<LogKeyDto>> keys(@AuthenticationPrincipal User caller) {
        return ResponseEntity.ok(log.keys());
    }
}
