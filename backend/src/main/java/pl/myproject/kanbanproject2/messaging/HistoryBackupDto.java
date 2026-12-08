package pl.myproject.kanbanproject2.messaging;

import java.time.Instant;

public record HistoryBackupDto(int version, long sizeBytes, Instant updatedAt) {

    static HistoryBackupDto of(HistoryBackup backup) {
        return new HistoryBackupDto(backup.getVersion(), backup.getSizeBytes(), backup.getUpdatedAt());
    }
}
