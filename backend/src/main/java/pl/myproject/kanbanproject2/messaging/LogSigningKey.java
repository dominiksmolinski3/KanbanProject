package pl.myproject.kanbanproject2.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "log_signing_keys")
public class LogSigningKey {

    @Id
    @Column(name = "key_id")
    private String keyId;

    @Column(name = "public_key", nullable = false)
    private byte[] publicKey;

    @Column(name = "public_key_ml_dsa", nullable = false)
    private byte[] publicKeyMlDsa;

    @Column(name = "added_at", nullable = false)
    private Instant addedAt;

    protected LogSigningKey() {
    }

    public String getKeyId() {
        return keyId;
    }

    public byte[] getPublicKey() {
        return publicKey.clone();
    }

    public byte[] getPublicKeyMlDsa() {
        return publicKeyMlDsa.clone();
    }

    public Instant getAddedAt() {
        return addedAt;
    }
}
