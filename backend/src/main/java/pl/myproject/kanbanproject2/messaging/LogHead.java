package pl.myproject.kanbanproject2.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "log_heads")
public class LogHead {

    @Id
    @Column(name = "tree_size")
    private Long treeSize;

    @Column(name = "root_hash", nullable = false)
    private byte[] rootHash;

    @Column(name = "signed_at", nullable = false)
    private Instant signedAt;

    @Column(name = "key_id", nullable = false)
    private String keyId;

    @Column(name = "signature", nullable = false)
    private byte[] signature;

    @Column(name = "signature_ml_dsa", nullable = false)
    private byte[] signatureMlDsa;

    protected LogHead() {
    }

    public Long getTreeSize() {
        return treeSize;
    }

    public byte[] getRootHash() {
        return rootHash.clone();
    }

    public Instant getSignedAt() {
        return signedAt;
    }

    public String getKeyId() {
        return keyId;
    }

    public byte[] getSignature() {
        return signature.clone();
    }

    public byte[] getSignatureMlDsa() {
        return signatureMlDsa.clone();
    }
}
