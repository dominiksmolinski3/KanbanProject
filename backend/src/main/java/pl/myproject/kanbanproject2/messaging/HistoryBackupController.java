package pl.myproject.kanbanproject2.messaging;

import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import pl.myproject.kanbanproject2.user.User;

@RestController
@RequestMapping("/crypto/history-backup")
@RequiredArgsConstructor
public class HistoryBackupController {

    static final String VERSION_HEADER = "X-Backup-Version";

    private final HistoryBackupService backups;

    @GetMapping
    public ResponseEntity<InputStreamResource> content(@AuthenticationPrincipal User currentUser) {
        HistoryBackupContent content = backups.content(currentUser);
        return ResponseEntity.ok()
                .header(VERSION_HEADER, Integer.toString(content.version()))
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(content.size())
                .body(new InputStreamResource(content.stream()));
    }

    @PutMapping
    public ResponseEntity<HistoryBackupDto> store(@RequestParam("expectedVersion") int expectedVersion,
                                                  @RequestParam("file") MultipartFile file,
                                                  @AuthenticationPrincipal User currentUser) {
        return ResponseEntity.ok(backups.store(currentUser, expectedVersion, file));
    }

    @DeleteMapping
    public ResponseEntity<Void> delete(@AuthenticationPrincipal User currentUser) {
        backups.delete(currentUser);
        return ResponseEntity.noContent().build();
    }
}
