package pl.myproject.kanbanproject2.messaging;

import java.time.Instant;

public record IdentityKeyDto(byte[] publicKey, Instant createdAt, boolean recoveryKey, String keyType,
                             byte[] publicKeyMlDsa) {

    public IdentityKeyDto(byte[] publicKey, Instant createdAt, boolean recoveryKey) {
        this(publicKey, createdAt, recoveryKey, IdentityKey.ED25519, null);
    }
}
