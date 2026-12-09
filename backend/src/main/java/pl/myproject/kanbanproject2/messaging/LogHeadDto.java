package pl.myproject.kanbanproject2.messaging;

import java.time.Instant;

public record LogHeadDto(long treeSize, byte[] rootHash, Instant signedAt, String keyId, byte[] signature,
                         byte[] signatureMlDsa) {

    static LogHeadDto of(LogHead head) {
        return new LogHeadDto(head.getTreeSize(), head.getRootHash(), head.getSignedAt(), head.getKeyId(),
                head.getSignature(), head.getSignatureMlDsa());
    }
}
