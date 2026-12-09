package pl.myproject.kanbanproject2.messaging;

import java.time.Instant;

public record LogKeyDto(String keyId, byte[] publicKey, byte[] publicKeyMlDsa, Instant addedAt) {

    static LogKeyDto of(LogSigningKey key) {
        return new LogKeyDto(key.getKeyId(), key.getPublicKey(), key.getPublicKeyMlDsa(), key.getAddedAt());
    }
}
