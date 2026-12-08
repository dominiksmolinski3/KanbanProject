package pl.myproject.kanbanproject2.messaging;

import java.io.InputStream;

public record HistoryBackupContent(InputStream stream, long size, int version) {
}
