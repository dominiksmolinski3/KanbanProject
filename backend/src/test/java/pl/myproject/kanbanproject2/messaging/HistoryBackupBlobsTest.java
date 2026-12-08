package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HistoryBackupBlobsTest {

    @Test
    @DisplayName("history backup blobs live under their own prefix and are kept while a backup points at them")
    void ownsItsPrefix() {
        var backups = mock(HistoryBackupRepository.class);
        when(backups.findBlobNamesIn(List.of("history-backups/1/a", "history-backups/1/b")))
                .thenReturn(List.of("history-backups/1/a"));
        var owner = new HistoryBackupBlobs(backups);

        assertThat(owner.prefix()).isEqualTo("history-backups/");
        assertThat(owner.referenced(List.of("history-backups/1/a", "history-backups/1/b")))
                .containsExactly("history-backups/1/a");
    }
}
