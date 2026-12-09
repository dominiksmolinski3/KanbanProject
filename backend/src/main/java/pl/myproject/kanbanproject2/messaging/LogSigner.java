package pl.myproject.kanbanproject2.messaging;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.NamedParameterSpec;
import java.time.Instant;
import java.util.HexFormat;

@Component
public class LogSigner {

    static final byte[] HEAD_ED25519 = label("KanbanProject key log head v1 Ed25519");
    static final byte[] HEAD_ML_DSA = label("KanbanProject key log head v1 ML-DSA-65");

    private static final byte[] ED25519_SEED = label("KanbanProject key log signing key v1 Ed25519");
    private static final byte[] ML_DSA_SEED = label("KanbanProject key log signing key v1 ML-DSA-65");
    private static final int SPKI_ED25519_PREFIX = 12;
    private static final int SPKI_ML_DSA_PREFIX = 22;

    public record HeadSignatures(byte[] signature, byte[] signatureMlDsa) {
    }

    private final PrivateKey edKey;
    private final PrivateKey mlDsaKey;
    private final byte[] publicKey;
    private final byte[] publicKeyMlDsa;
    private final String keyId;

    public LogSigner(MessagingProperties properties) {
        if (StringUtils.hasText(properties.logKey())) {
            KeyPair ed = derive("Ed25519", ED25519_SEED, properties.logKey());
            KeyPair mlDsa = derive("ML-DSA-65", ML_DSA_SEED, properties.logKey());
            this.edKey = ed.getPrivate();
            this.mlDsaKey = mlDsa.getPrivate();
            this.publicKey = raw(ed.getPublic().getEncoded(), SPKI_ED25519_PREFIX);
            this.publicKeyMlDsa = raw(mlDsa.getPublic().getEncoded(), SPKI_ML_DSA_PREFIX);
            this.keyId = HexFormat.of().formatHex(sha256(publicKey, publicKeyMlDsa), 0, 8);
        } else {
            this.edKey = null;
            this.mlDsaKey = null;
            this.publicKey = null;
            this.publicKeyMlDsa = null;
            this.keyId = null;
        }
    }

    public boolean isConfigured() {
        return edKey != null;
    }

    String keyId() {
        return keyId;
    }

    byte[] publicKey() {
        return publicKey.clone();
    }

    byte[] publicKeyMlDsa() {
        return publicKeyMlDsa.clone();
    }

    HeadSignatures sign(long treeSize, byte[] rootHash, Instant signedAt) {
        byte[] message = headBytes(treeSize, rootHash, signedAt);
        return new HeadSignatures(sign("Ed25519", edKey, HEAD_ED25519, message),
                sign("ML-DSA-65", mlDsaKey, HEAD_ML_DSA, message));
    }

    static byte[] headBytes(long treeSize, byte[] rootHash, Instant signedAt) {
        return ByteBuffer.allocate(Long.BYTES + rootHash.length + Long.BYTES)
                .putLong(treeSize)
                .put(rootHash)
                .putLong(signedAt.toEpochMilli())
                .array();
    }

    private static byte[] sign(String algorithm, PrivateKey key, byte[] label, byte[] message) {
        try {
            Signature signer = Signature.getInstance(algorithm);
            signer.initSign(key);
            signer.update(label);
            signer.update(message);
            return signer.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not sign a key log head with " + algorithm, e);
        }
    }

    private static KeyPair derive(String algorithm, byte[] domain, String secret) {
        byte[] seed = sha256(domain, secret.getBytes(StandardCharsets.UTF_8));
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
            generator.initialize(new NamedParameterSpec(algorithm), new SeededRandom(seed));
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not derive the key log " + algorithm + " key", e);
        }
    }

    private static byte[] raw(byte[] spki, int prefix) {
        byte[] key = new byte[spki.length - prefix];
        System.arraycopy(spki, prefix, key, 0, key.length);
        return key;
    }

    private static byte[] sha256(byte[]... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (byte[] part : parts) {
                digest.update(part);
            }
            return digest.digest();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static byte[] label(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static final class SeededRandom extends SecureRandom {
        private final byte[] seed;

        SeededRandom(byte[] seed) {
            this.seed = seed;
        }

        @Override
        public void nextBytes(byte[] bytes) {
            System.arraycopy(seed, 0, bytes, 0, Math.min(bytes.length, seed.length));
        }
    }
}
