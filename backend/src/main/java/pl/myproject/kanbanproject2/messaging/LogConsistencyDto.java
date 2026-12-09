package pl.myproject.kanbanproject2.messaging;

import java.util.List;

public record LogConsistencyDto(long from, long to, List<byte[]> proof) {
}
