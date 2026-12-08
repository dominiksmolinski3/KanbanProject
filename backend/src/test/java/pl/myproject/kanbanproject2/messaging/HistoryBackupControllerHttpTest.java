package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import pl.myproject.kanbanproject2.board.FixedPrincipalResolver;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.exception.GlobalExceptionHandler;
import pl.myproject.kanbanproject2.user.User;

import java.io.ByteArrayInputStream;
import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class HistoryBackupControllerHttpTest {

    private static final Instant AT = Instant.parse("2026-12-08T10:00:00Z");

    private HistoryBackupService backups;
    private MockMvc mvc;
    private User caller;

    @BeforeEach
    void setUp() {
        backups = mock(HistoryBackupService.class);
        caller = new User();
        caller.setId(1);
        mvc = MockMvcBuilders.standaloneSetup(new HistoryBackupController(backups))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new FixedPrincipalResolver(caller))
                .build();
    }

    @Test
    @DisplayName("a PUT stores the file against the version the device last saw")
    void store() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "backup", "application/octet-stream", new byte[]{1, 2});
        when(backups.store(any(), anyInt(), any())).thenReturn(new HistoryBackupDto(3, 2, AT));

        mvc.perform(multipart(HttpMethod.PUT, "/crypto/history-backup").file(file).param("expectedVersion", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.sizeBytes").value(2));

        verify(backups).store(caller, 2, file);
    }

    @Test
    @DisplayName("a conflicting PUT answers 409 with its code")
    void conflict() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "backup", "application/octet-stream", new byte[]{1});
        when(backups.store(any(), anyInt(), any()))
                .thenThrow(new GlobalException(ExceptionIdentifier.HISTORY_BACKUP_CONFLICT));

        mvc.perform(multipart(HttpMethod.PUT, "/crypto/history-backup").file(file).param("expectedVersion", "0"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HISTORY_BACKUP_CONFLICT"));
    }

    @Test
    @DisplayName("a GET is opaque bytes with the version they belong to")
    void download() throws Exception {
        when(backups.content(caller))
                .thenReturn(new HistoryBackupContent(new ByteArrayInputStream(new byte[]{7, 8, 9}), 3, 4));

        mvc.perform(get("/crypto/history-backup"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Backup-Version", "4"))
                .andExpect(header().string("Content-Type", "application/octet-stream"))
                .andExpect(header().longValue("Content-Length", 3))
                .andExpect(content().bytes(new byte[]{7, 8, 9}));
    }

    @Test
    @DisplayName("a DELETE answers 204")
    void deletes() throws Exception {
        mvc.perform(delete("/crypto/history-backup")).andExpect(status().isNoContent());

        verify(backups).delete(caller);
    }
}
