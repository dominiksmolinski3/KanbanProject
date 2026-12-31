package pl.myproject.kanbanproject2.messaging;

import java.time.Instant;
import java.util.List;

public record CryptoDeviceDto(Long id, Long sessionId, byte[] signatureKey, String label, Instant createdAt,
                              Instant lastSeenAt, long keyPackages, byte[] credential,
                              List<SuiteKeyPackagesDto> suites) {

    public CryptoDeviceDto(Long id, Long sessionId, byte[] signatureKey, String label, Instant createdAt,
                           Instant lastSeenAt, long keyPackages) {
        this(id, sessionId, signatureKey, label, createdAt, lastSeenAt, keyPackages, null, List.of());
    }
}
