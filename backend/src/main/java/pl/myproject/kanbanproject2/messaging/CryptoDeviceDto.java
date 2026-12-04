package pl.myproject.kanbanproject2.messaging;

import java.time.Instant;

public record CryptoDeviceDto(Long id, Long sessionId, byte[] signatureKey, String label, Instant createdAt,
                              Instant lastSeenAt, long keyPackages, byte[] credential) {

    public CryptoDeviceDto(Long id, Long sessionId, byte[] signatureKey, String label, Instant createdAt,
                           Instant lastSeenAt, long keyPackages) {
        this(id, sessionId, signatureKey, label, createdAt, lastSeenAt, keyPackages, null);
    }
}
