package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.exception.GlobalExceptionHandler;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class KeyLogControllerHttpTest {

    private static final Instant AT = Instant.parse("2026-12-09T10:00:00Z");

    private LogService log;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        log = mock(LogService.class);
        mvc = MockMvcBuilders.standaloneSetup(new KeyLogController(log))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("the head carries its size, root and both signatures as base64")
    void head() throws Exception {
        when(log.head()).thenReturn(new LogHeadDto(9, new byte[]{1, 2, 3}, AT, "0011223344556677", new byte[]{4}, new byte[]{5}));

        mvc.perform(get("/crypto/log/head"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.treeSize").value(9))
                .andExpect(jsonPath("$.rootHash").value("AQID"))
                .andExpect(jsonPath("$.keyId").value("0011223344556677"))
                .andExpect(jsonPath("$.signature").value("BA=="))
                .andExpect(jsonPath("$.signatureMlDsa").value("BQ=="));
    }

    @Test
    @DisplayName("a log with no signed head answers 404 with its code")
    void noHead() throws Exception {
        when(log.head()).thenThrow(new GlobalException(ExceptionIdentifier.LOG_HEAD_NOT_FOUND));

        mvc.perform(get("/crypto/log/head"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("LOG_HEAD_NOT_FOUND"));
    }

    @Test
    @DisplayName("a consistency proof is a list of base64 hashes between two sizes")
    void consistency() throws Exception {
        when(log.consistency(3, 9)).thenReturn(new LogConsistencyDto(3, 9, List.of(new byte[]{1}, new byte[]{2})));

        mvc.perform(get("/crypto/log/consistency").param("from", "3").param("to", "9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value(3))
                .andExpect(jsonPath("$.to").value(9))
                .andExpect(jsonPath("$.proof[1]").value("Ag=="));
    }

    @Test
    @DisplayName("an impossible range answers 400 with its code, and a missing parameter is refused")
    void badRange() throws Exception {
        when(log.consistency(9, 3)).thenThrow(new GlobalException(ExceptionIdentifier.INVALID_LOG_RANGE));

        mvc.perform(get("/crypto/log/consistency").param("from", "9").param("to", "3"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_LOG_RANGE"));
        mvc.perform(get("/crypto/log/consistency").param("from", "9")).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("the log keys are listed with both public keys")
    void keys() throws Exception {
        when(log.keys()).thenReturn(List.of(new LogKeyDto("0011223344556677", new byte[]{3}, new byte[]{4}, AT)));

        mvc.perform(get("/crypto/log/keys"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].keyId").value("0011223344556677"))
                .andExpect(jsonPath("$[0].publicKey").value("Aw=="))
                .andExpect(jsonPath("$[0].publicKeyMlDsa").value("BA=="));
    }
}
