package pl.myproject.kanbanproject2.messaging;

import java.time.Instant;
import java.util.List;

public record KeyLogEntryDto(Long id, KeyChange change, byte[] subject, byte[] prevHash, byte[] entryHash,
                             Instant at, Long leafIndex, List<byte[]> inclusion, Long treeSize) {

    KeyLogEntryDto withProof(List<byte[]> proof, long size) {
        return new KeyLogEntryDto(id, change, subject, prevHash, entryHash, at, leafIndex, proof, size);
    }
}
