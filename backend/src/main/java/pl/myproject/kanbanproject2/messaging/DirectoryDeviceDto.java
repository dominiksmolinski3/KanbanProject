package pl.myproject.kanbanproject2.messaging;

import java.util.List;

public record DirectoryDeviceDto(Long id, byte[] signatureKey, byte[] credential, byte[] identitySignature,
                                 boolean revoked, byte[] identitySignatureMlDsa, List<Integer> suites) {

    public DirectoryDeviceDto(Long id, byte[] signatureKey, byte[] credential, byte[] identitySignature,
                              boolean revoked) {
        this(id, signatureKey, credential, identitySignature, revoked, null, List.of());
    }
}
