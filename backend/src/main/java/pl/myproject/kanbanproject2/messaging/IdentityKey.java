package pl.myproject.kanbanproject2.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import pl.myproject.kanbanproject2.user.User;

import java.time.Instant;

@Entity
@Table(name = "identity_keys")
public class IdentityKey {

    @Id
    @Column(name = "user_id")
    private Integer userId;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private User user;

    @Column(name = "public_key", nullable = false)
    private byte[] publicKey;

    @Column(name = "wrapped_private")
    private byte[] wrappedPrivate;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "key_type", nullable = false, length = 16)
    private String keyType = ED25519;

    @Column(name = "public_key_ml_dsa")
    private byte[] publicKeyMlDsa;

    @Column(name = "binding_signature")
    private byte[] bindingSignature;

    @Column(name = "binding_signature_ml_dsa")
    private byte[] bindingSignatureMlDsa;

    static final String ED25519 = "ed25519";
    static final String HYBRID = "hybrid";

    protected IdentityKey() {
    }

    public IdentityKey(User user, byte[] publicKey, byte[] wrappedPrivate, Instant createdAt) {
        this.user = user;
        replace(publicKey, wrappedPrivate, createdAt);
    }

    public void replace(byte[] publicKey, byte[] wrappedPrivate, Instant createdAt) {
        this.publicKey = publicKey.clone();
        this.wrappedPrivate = copy(wrappedPrivate);
        this.createdAt = createdAt;
        this.keyType = ED25519;
        this.publicKeyMlDsa = null;
        this.bindingSignature = null;
        this.bindingSignatureMlDsa = null;
    }

    public void addMlDsa(byte[] publicKeyMlDsa, byte[] bindingSignature, byte[] bindingSignatureMlDsa) {
        this.keyType = HYBRID;
        this.publicKeyMlDsa = publicKeyMlDsa.clone();
        this.bindingSignature = bindingSignature.clone();
        this.bindingSignatureMlDsa = bindingSignatureMlDsa.clone();
    }

    public boolean isHybrid() {
        return HYBRID.equals(keyType);
    }

    public byte[] subject() {
        if (!isHybrid()) {
            return getPublicKey();
        }
        byte[] subject = new byte[publicKey.length + publicKeyMlDsa.length];
        System.arraycopy(publicKey, 0, subject, 0, publicKey.length);
        System.arraycopy(publicKeyMlDsa, 0, subject, publicKey.length, publicKeyMlDsa.length);
        return subject;
    }

    public void wrapForRecovery(byte[] wrappedPrivate) {
        this.wrappedPrivate = wrappedPrivate.clone();
    }

    public boolean hasRecoveryKey() {
        return wrappedPrivate != null;
    }

    private static byte[] copy(byte[] bytes) {
        return bytes == null ? null : bytes.clone();
    }

    public Integer getUserId() {
        return userId;
    }

    public byte[] getPublicKey() {
        return publicKey.clone();
    }

    public byte[] getWrappedPrivate() {
        return copy(wrappedPrivate);
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getKeyType() {
        return keyType;
    }

    public byte[] getPublicKeyMlDsa() {
        return copy(publicKeyMlDsa);
    }

    public byte[] getBindingSignature() {
        return copy(bindingSignature);
    }

    public byte[] getBindingSignatureMlDsa() {
        return copy(bindingSignatureMlDsa);
    }
}
